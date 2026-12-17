package uk.ac.cam.cares.jps.agent.trajectoryqueryagent;

import com.cmclinnovations.stack.clients.core.RESTEndpointConfig;
import com.cmclinnovations.stack.clients.geoserver.UpdatedGSVirtualTableEncoder;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import org.jdom.Element;
import org.jdom.JDOMException;
import org.jdom.input.SAXBuilder;
import org.jdom.output.XMLOutputter;

final class GeoServerViews {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final String base;
    private final String authorization;

    GeoServerViews(RESTEndpointConfig endpoint, String workspace, String store) {
        this(endpoint.getUrl().toString(), endpoint.getUserName(), endpoint.getPassword(), workspace, store);
    }

    GeoServerViews(String url, String user, String password, String workspace, String store) {
        base = url.replaceFirst("/+$", "") + "/rest/workspaces/" + workspace
                + "/datastores/" + store + "/featuretypes/";
        authorization = "Basic " + Base64.getEncoder().encodeToString(
                (user + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    void refresh(String layer, UpdatedGSVirtualTableEncoder table, Runnable create) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + layer + ".xml"))
                .timeout(Duration.ofSeconds(30)).header("Authorization", authorization);
        try {
            HttpResponse<byte[]> current = http.send(request.GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            if (current.statusCode() == 404) {
                create.run();
                return;
            }
            if (current.statusCode() != 200) {
                throw new IOException("Feature type lookup returned HTTP " + current.statusCode());
            }
            SAXBuilder parser = new SAXBuilder();
            parser.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Element feature = parser.build(new ByteArrayInputStream(current.body())).getRootElement();
            Element metadata = feature.getChild("metadata");
            if (metadata != null) {
                for (Object item : metadata.getChildren("entry")) {
                    Element entry = (Element) item;
                    if ("JDBC_VIRTUAL_TABLE".equals(entry.getAttributeValue("key"))) {
                        // The stack client prefixes the native table name during publication.
                        String name = entry.getChild("virtualTable").getChildText("name");
                        if (name == null || name.isBlank()) {
                            throw new IOException("Missing virtual table name");
                        }
                        table.setName(name);
                        entry.setContent((Element) table.getRoot().clone());
                        Element update = new Element("featureType").addContent(metadata.detach());
                        String xml = new XMLOutputter().outputString(update);
                        int status = http.send(request.header("Content-Type", "application/xml")
                                .PUT(HttpRequest.BodyPublishers.ofString(xml)).build(),
                                HttpResponse.BodyHandlers.discarding()).statusCode();
                        if (status != 200 && status != 204) {
                            throw new IOException("Feature type update returned HTTP " + status);
                        }
                        return;
                    }
                }
            }
            throw new IOException("Expected a JDBC virtual table");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted refreshing " + layer, e);
        } catch (IOException | JDOMException e) {
            throw new IllegalStateException("Cannot refresh " + layer, e);
        }
    }
}
