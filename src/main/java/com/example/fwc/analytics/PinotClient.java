package com.example.fwc.analytics;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Pinot's REST API: SQL on the broker, schemas and tables on the controller. */
@Component
public class PinotClient {
    /** Pinot is down, still starting, or rejected the request. */
    public static class PinotException extends RuntimeException {
        PinotException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(2)).build();
    private final ObjectMapper json;
    private final String brokerUrl;
    private final String controllerUrl;

    PinotClient(ObjectMapper json, @Value("${fwc.pinot.broker-url}") String brokerUrl,
                @Value("${fwc.pinot.controller-url}") String controllerUrl) {
        this.json = json;
        this.brokerUrl = brokerUrl;
        this.controllerUrl = controllerUrl;
    }

    /**
     * Runs a query and returns its rows, each an array of column values. Pinot has no bind
     * parameters: callers must validate anything they put into {@code sql}.
     */
    public JsonNode query(String sql) {
        try {
            var response = send(brokerUrl + "/query/sql", "POST", json.writeValueAsString(Map.of("sql", sql)));
            var body = json.readTree(response.body());
            if (response.statusCode() != 200 || !body.path("exceptions").isEmpty() || !body.has("resultTable")) {
                throw new PinotException("Pinot query failed: " + body.path("exceptions"), null);
            }
            return body.path("resultTable").path("rows");
        } catch (IOException e) {
            throw new PinotException("Pinot is unreachable", e);
        }
    }

    boolean tableExists(String table) throws IOException {
        var response = send(controllerUrl + "/tables/" + table, "GET", null);
        if (response.statusCode() == 404) return false;
        if (response.statusCode() != 200) throw new IOException("Pinot controller returned " + response.statusCode());
        return !json.readTree(response.body()).isEmpty();
    }

    void createSchema(String schema) throws IOException {
        create("/schemas", schema);
    }

    void createTable(String table) throws IOException {
        create("/tables", table);
    }

    private void create(String path, String body) throws IOException {
        var response = send(controllerUrl + path, "POST", body);
        if (response.statusCode() != 200) {
            throw new IOException("Pinot controller returned " + response.statusCode() + ": " + response.body());
        }
    }

    private HttpResponse<String> send(String url, String method, String body) throws IOException {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(body)).build();
        try {
            return http.send(request, BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }
}
