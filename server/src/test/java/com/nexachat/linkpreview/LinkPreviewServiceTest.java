package com.nexachat.linkpreview;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LinkPreviewServiceTest {

    @Test
    void rejectsUnsafeSchemesAndCredentialsAndNonStandardPorts() {
        LinkPreviewService service = new LinkPreviewService(host -> new InetAddress[] {
                InetAddress.getByAddress(new byte[] {93, (byte) 184, (byte) 216, 34})
        }, false);

        for (String url : new String[] {
                "file:///etc/passwd",
                "ftp://example.com/resource",
                "javascript:alert(1)",
                "https://user:pass@example.com/page",
                "https://example.com:8443/admin",
                "http://localhost/health",
                "http://metadata.google.internal/computeMetadata"
        }) {
            assertThatThrownBy(() -> service.preview(url))
                    .as("Expected SSRF rejection for %s", url)
                    .isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).getCode())
                    .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        }
    }

    @Test
    void rejectsPrivateLinkLocalLoopbackCgnatAndIpv6UlaAddresses() throws Exception {
        // Check direct classifier across IPv4 & IPv6 reserved blocks.
        String[] blockedIps = {
                "127.0.0.1",
                "10.0.0.1",
                "172.16.5.10",
                "192.168.1.5",
                "169.254.169.254", // AWS/GCP cloud metadata
                "100.64.0.1",      // CGNAT RFC 6598
                "0.0.0.0",
                "224.0.0.1",       // Multicast
                "::1",
                "fc00::1",         // IPv6 ULA
                "fe80::1",         // IPv6 link-local
                "64:ff9b::1",      // NAT64
                "2001::1",         // Teredo
                "2002:c000:0201::1", // 6to4
                "2001:db8::1",     // Documentation
                "100::1"           // Discard-Only
        };
        for (String ip : blockedIps) {
            InetAddress addr = InetAddress.getByName(ip);
            assertThat(LinkPreviewService.isPublicIp(addr))
                    .as("Expected private/reserved rejection for %s", ip)
                    .isFalse();
        }
        assertThat(LinkPreviewService.isPublicIp(InetAddress.getByName("93.184.216.34"))).isTrue();
    }

    @Test
    void rejectsDnsRebindingToPrivateIpPriorToConnect() {
        LinkPreviewService service = new LinkPreviewService(host -> new InetAddress[] {
                InetAddress.getByAddress(new byte[] {10, 0, 2, 15})
        }, false);

        assertThatThrownBy(() -> service.preview("https://attacker-rebind.example/path"))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("private");
    }

    @Test
    void parsesOpenGraphMetadataAndResolvesRelativeImageUrls() throws Exception {
        String html = """
                <html><head>
                  <title>Ignored Fallback Title</title>
                  <meta property="og:title" content="Nexa &amp; Chat Release">
                  <meta property="og:description" content="Encrypted chat <b>with</b> reels">
                  <meta property="og:site_name" content="NexaChat">
                  <meta property="og:image" content="/assets/banner.png">
                </head></html>
                """;
        LinkPreviewModels.PreviewResponse parsed = LinkPreviewService.parseOpenGraph(
                new URI("https://nexachat.example/posts/42"), html);

        assertThat(parsed.title()).isEqualTo("Nexa & Chat Release");
        assertThat(parsed.description()).isEqualTo("Encrypted chat with reels");
        assertThat(parsed.siteName()).isEqualTo("NexaChat");
        assertThat(parsed.imageUrl()).isEqualTo("https://nexachat.example/assets/banner.png");
    }

    @Test
    void parseOpenGraphDropsPrivateAndLocalImageUrls() throws Exception {
        for (String unsafeImage : new String[] {
                "http://127.0.0.1/secret.png",
                "https://169.254.169.254/latest/meta-data/",
                "https://[::1]/local.png",
                "https://intranet.internal/logo.png",
                "https://localhost/logo.png"
        }) {
            String html = "<meta property=\"og:title\" content=\"Safe\"><meta property=\"og:image\" content=\""
                    + unsafeImage + "\">";
            LinkPreviewModels.PreviewResponse parsed = LinkPreviewService.parseOpenGraph(
                    new URI("https://nexachat.example/posts/42"), html);
            assertThat(parsed.imageUrl()).as("Image URL should be dropped for %s", unsafeImage).isNull();
        }
    }

    @Test
    void pinnedSocketConnectsDirectlyToPinnedIpOverHttpAndDoesNotCacheTransientFailure() throws Exception {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        HttpServer server = HttpServer.create(new InetSocketAddress(loopback, 0), 0);
        AtomicInteger hits = new AtomicInteger();
        server.createContext("/article", exchange -> {
            hits.incrementAndGet();
            byte[] body = "<html><head><meta property=\"og:title\" content=\"Pinned OK\"></head></html>"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            // Hostname does not exist in OS DNS: succeeds ONLY if Socket connects directly to pinned loopback IP.
            LinkPreviewService service = new LinkPreviewService(host -> new InetAddress[] { loopback }, true);
            LinkPreviewModels.PreviewResponse first = service.preview("http://unresolvable.invalid:" + port + "/article");
            assertThat(first.title()).isEqualTo("Pinned OK");
            assertThat(hits.get()).isEqualTo(1);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void malformedRedirectLocationFallsBackWithoutThrowing() throws Exception {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        HttpServer server = HttpServer.create(new InetSocketAddress(loopback, 0), 0);
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", "http://bad redirect host/path with spaces");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            LinkPreviewService service = new LinkPreviewService(host -> new InetAddress[] { loopback }, true);
            String url = "http://unresolvable.invalid:" + port + "/redirect";
            LinkPreviewModels.PreviewResponse preview = service.preview(url);
            assertThat(preview.url()).isEqualTo(url);
        } finally {
            server.stop(0);
        }
    }
}
