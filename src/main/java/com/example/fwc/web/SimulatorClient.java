package com.example.fwc.web;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Calls to the device simulator. Each call is counted in {@code fwc.outbound.requests}, tagged by
 * endpoint and status code ({@code IO_ERROR} when there was no response).
 */
@Component
class SimulatorClient {
    private record SimDevice(String deviceId, String firmwareVersion) {}

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final ObjectMapper json;
    private final MeterRegistry metrics;
    private final String baseUrl;

    SimulatorClient(FwcProperties props, ObjectMapper json, MeterRegistry metrics) {
        this.baseUrl = props.simulatorUrl();
        this.json = json;
        this.metrics = metrics;
    }

    /** Fire and forget: a lost nudge is recovered by the NOTIFIED timeout. */
    void nudge(String deviceId) {
        var request = request("/devices/" + deviceId + "/connection-request")
                .POST(HttpRequest.BodyPublishers.noBody()).build();
        http.sendAsync(request, BodyHandlers.discarding())
                .whenComplete((response, error) -> count("connection-request", response));
    }

    /**
     * IDs of the devices currently on {@code version}.
     *
     * @throws UncheckedIOException if the simulator is unreachable or does not answer 200 (the API returns 502)
     */
    List<String> deviceIds(String version) {
        var query = "/devices?version=" + URLEncoder.encode(version, StandardCharsets.UTF_8);
        try {
            var response = http.send(request(query).GET().build(), BodyHandlers.ofString());
            count("list-devices", response);
            if (response.statusCode() != 200) {
                throw new UncheckedIOException(new IOException("Simulator returned " + response.statusCode()));
            }
            return json.readValue(response.body(), new TypeReference<List<SimDevice>>() {})
                    .stream().map(SimDevice::deviceId).toList();
        } catch (IOException e) {
            count("list-devices", null);
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(Duration.ofSeconds(10));
    }

    private void count(String endpoint, HttpResponse<?> response) {
        String status = response == null ? "IO_ERROR" : String.valueOf(response.statusCode());
        String outcome = response != null && response.statusCode() < 300 ? "success" : "error";
        metrics.counter("fwc.outbound.requests", "endpoint", endpoint, "status", status, "outcome", outcome)
                .increment();
    }
}
