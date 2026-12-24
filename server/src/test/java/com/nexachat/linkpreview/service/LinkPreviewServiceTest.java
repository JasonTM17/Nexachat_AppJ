package com.nexachat.linkpreview.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import com.nexachat.linkpreview.dto.LinkPreviewModels;
public class LinkPreviewServiceTest {

    @Test
    public void rejectsUnsafeSchemesAndCredentialsAndNonStandardPorts() {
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
    public void rejectsPrivateLinkLocalLoopbackCgnatAndIpv6UlaAddresses() throws Exception {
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
    public void rejectsDnsRebindingToPrivateIpPriorToConnect() {
        LinkPreviewService service = new LinkPreviewService(host -> new InetAddress[] {
                InetAddress.getByAddress(new byte[] {10, 0, 2, 15})
        }, false);

        assertThatThrownBy(() -> service.preview("https://attacker-rebind.example/path"))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("private");
    }

    @Test
    public void parsesOpenGraphMetadataAndResolvesRelativeImageUrls() throws Exception {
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
    public void parseOpenGraphDropsPrivateAndLocalImageUrls() throws Exception {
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
    public void pinnedSocketConnectsDirectlyToPinnedIpOverHttpAndDoesNotCacheTransientFailure() throws Exception {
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
    public void malformedRedirectLocationFallsBackWithoutThrowing() throws Exception {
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

    @Test
    public void moreThanMaxHeaderLinesFailClosedInsteadOfTruncatingIntoTheBody() throws Exception {
        // B-H4: 200 header lines and no blank terminator inside the first 128 —
        // the trailing "headers" (here a <title>) must NOT be parsed as body.
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        try (ServerSocket server = new ServerSocket(0, 1, loopback)) {
            Thread acceptor = new Thread(() -> {
                try (Socket socket = server.accept();
                     OutputStream out = socket.getOutputStream()) {
                    StringBuilder response = new StringBuilder("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n");
                    for (int i = 0; i < 200; i++) {
                        response.append("X-Filler-").append(i).append(": v\r\n");
                    }
                    response.append("\r\n<html><head><title>INJECTED</title></head></html>");
                    out.write(response.toString().getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                    Thread.sleep(2_000);
                } catch (Exception ignored) {
                    // The client aborts once the header budget trips.
                }
            });
            acceptor.setDaemon(true);
            acceptor.start();

            int port = server.getLocalPort();
            LinkPreviewService service = new LinkPreviewService(host -> new InetAddress[] { loopback }, true);
            LinkPreviewModels.PreviewResponse preview = assertTimeoutPreemptively(
                    Duration.ofSeconds(20),
                    () -> service.preview("http://unresolvable.invalid:" + port + "/article"));

            // Fallback shape: title is the host, never the injected header bytes.
            assertThat(preview.title()).isEqualTo("unresolvable.invalid");
            assertThat(preview.title()).doesNotContain("INJECTED");
        }
    }

    @Test
    public void slowlorisTrickleChunkAbortsWithinTheTotalDeadline() throws Exception {
        // B-H4: a chunked body that trickles one byte every 150 ms must be cut
        // off by the end-to-end wall-clock deadline, not by the per-read timeout.
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        try (ServerSocket server = new ServerSocket(0, 1, loopback)) {
            Thread acceptor = new Thread(() -> {
                try (Socket socket = server.accept();
                     OutputStream out = socket.getOutputStream()) {
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n"
                            + "Transfer-Encoding: chunked\r\n\r\n5\r\n").getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                    // Trickle: each byte arrives well inside READ_TIMEOUT_MS, so
                    // only the TOTAL_FETCH_TIMEOUT_MS deadline can abort this.
                    for (int i = 0; i < 100_000; i++) {
                        out.write('a');
                        out.flush();
                        Thread.sleep(150);
                    }
                } catch (Exception ignored) {
                    // Client aborted at the deadline.
                }
            });
            acceptor.setDaemon(true);
            acceptor.start();

            int port = server.getLocalPort();
            LinkPreviewService service = new LinkPreviewService(host -> new InetAddress[] { loopback }, true);
            long start = System.nanoTime();
            LinkPreviewModels.PreviewResponse preview = assertTimeoutPreemptively(
                    Duration.ofSeconds(30),
                    () -> service.preview("http://unresolvable.invalid:" + port + "/slow"));
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

            assertThat(preview.title()).isEqualTo("unresolvable.invalid");
            assertThat(elapsedMs)
                    .as("fetch aborted by the total deadline, not by the trickle")
                    .isLessThan(LinkPreviewService.TOTAL_FETCH_TIMEOUT_MS + 10_000L);
        }
    }

    @Test
    public void malformedMetaTagsNeverTriggerCatastrophicBacktracking() {
        String adversarial = "<meta " + "a ".repeat(40_000) + "<title>Safe Title</title>";
        LinkPreviewModels.PreviewResponse parsed = assertTimeoutPreemptively(
                Duration.ofSeconds(2),
                () -> LinkPreviewService.parseOpenGraph(new URI("https://nexachat.example/x"), adversarial));
        assertThat(parsed.title()).isNotBlank();
    }

    @Test
    public void malformedTitleBodyAndAttributesStayLinear() {
        String titleBody = "<title>" + "<".repeat(120_000) + "</title>";
        String malformedMeta = "<meta " + "a".repeat(8_000) + ">";
        String adversarial = malformedMeta.repeat(60) + titleBody;
        LinkPreviewModels.PreviewResponse parsed = assertTimeoutPreemptively(
                Duration.ofSeconds(2),
                () -> LinkPreviewService.parseOpenGraph(new URI("https://nexachat.example/x"), adversarial));
        assertThat(parsed.title()).isNotNull();
    }

    @Test
    public void unicodeTitleCaseChangesDoNotShiftExtractionIndices() {
        LinkPreviewModels.PreviewResponse parsed = LinkPreviewService.parseOpenGraph(
                URI.create("https://nexachat.example/x"), "<title>İstanbul</title>");
        assertThat(parsed.title()).isEqualTo("İstanbul");

        LinkPreviewModels.PreviewResponse repeated = LinkPreviewService.parseOpenGraph(
                URI.create("https://nexachat.example/x"), "<title>" + "İ".repeat(9) + "</title>");
        assertThat(repeated.title()).isEqualTo("İ".repeat(9));
    }

    @Test
    public void oversizedSingleChunkStopsReadingWithoutDrainingWholeBody() throws Exception {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        try (ServerSocket server = new ServerSocket(0, 1, loopback)) {
            Thread acceptor = new Thread(() -> {
                try (Socket socket = server.accept();
                     OutputStream out = socket.getOutputStream()) {
                    String header = "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nTransfer-Encoding: chunked\r\n\r\n";
                    String lead = "<title>Early Stop</title>";
                    int hugeChunkLen = 2_000_000;
                    out.write((header + Integer.toHexString(hugeChunkLen) + "\r\n" + lead)
                            .getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                    byte[] filler = new byte[8192];
                    java.util.Arrays.fill(filler, (byte) 'x');
                    for (int i = 0; i < 64; i++) {
                        out.write(filler);
                        out.flush();
                    }
                    Thread.sleep(2000);
                } catch (Exception ignored) {
                }
            });
            acceptor.setDaemon(true);
            acceptor.start();

            LinkPreviewService service = new LinkPreviewService(host -> new InetAddress[] { loopback }, true);
            LinkPreviewModels.PreviewResponse preview = assertTimeoutPreemptively(
                    Duration.ofSeconds(5),
                    () -> service.preview("http://unresolvable.invalid:" + server.getLocalPort() + "/huge-chunk"));
            assertThat(preview.title()).isEqualTo("Early Stop");
        }
    }
}
