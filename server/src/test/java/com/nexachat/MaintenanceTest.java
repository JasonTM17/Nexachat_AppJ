package com.nexachat;

import org.junit.jupiter.api.Test;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

class MaintenanceTest {
    @Test
    void onlyLivenessSucceedsWithoutOpeningADatabase() throws Exception {
        var server = NexaChatApplication.startMaintenance(0);
        try (var client = HttpClient.newHttpClient()) {
            var base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            for (String path : new String[] {"/actuator/health/liveness", "/actuator/health", "/api/v1/users/me"}) {
                var request = HttpRequest.newBuilder(base.resolve(path)).GET().build();
                var response = client.send(request, HttpResponse.BodyHandlers.discarding());
                assertThat(response.statusCode()).isEqualTo(path.endsWith("/liveness") ? 200 : 503);
                var post = HttpRequest.newBuilder(base.resolve(path)).POST(HttpRequest.BodyPublishers.noBody()).build();
                assertThat(client.send(post, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(503);
            }
        } finally {
            server.stop(0);
        }
    }
}
