package com.nexachat;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class NexaChatApplication {

    public static void main(String[] args) throws java.io.IOException {
        // In a rolling deployment the old instance must drain before a writer-incompatible
        // migration. This process deliberately never starts Spring, Flyway or scheduled jobs.
        if ("true".equals(System.getenv("NEXACHAT_MAINTENANCE_ONLY"))) {
            startMaintenance(Integer.parseInt(System.getenv().getOrDefault("PORT", "8080")));
            return;
        }
        SpringApplication.run(NexaChatApplication.class, args);
    }

    static com.sun.net.httpserver.HttpServer startMaintenance(int port) throws java.io.IOException {
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress(port), 16);
        server.createContext("/", exchange -> {
            try (exchange) {
                boolean live = "/actuator/health/liveness".equals(exchange.getRequestURI().getRawPath())
                        && "GET".equals(exchange.getRequestMethod());
                exchange.getResponseHeaders().set("Cache-Control", "no-store");
                exchange.getResponseHeaders().set("X-NexaChat-Maintenance", "true");
                if (!live) exchange.getResponseHeaders().set("Retry-After", "60");
                exchange.sendResponseHeaders(live ? 200 : 503, -1);
            }
        });
        server.start();
        return server;
    }
}
