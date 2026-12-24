package com.nexachat.bot.delivery;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import javax.net.ssl.ExtendedSSLSession;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSession;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Focused synthetic-HTTPS evidence for plan 03-08 Task 2: frozen pin with
 * original hostname/SNI/certificate verification, untrusted certificate and
 * hostname mismatch failures, no redirect following, DNS rebinding immunity,
 * header/body/request bounds, retry-after capping, total deadline, in-flight
 * cancellation, and no secret/receiver-body logging. The synthetic truststore
 * and loopback address mapping are package-private test-only seams; destination
 * validation and public-IP pinning still run through the production policy.
 */
class PinnedWebhookTransportTest {

    private static final String HOST = "webhook.receiver-nexachat.com";
    private static final String OTHER_HOST = "other.receiver-nexachat.com";
    private static final String BASE = "https://" + HOST + ":8443";
    private static final String OTHER_BASE = "https://" + OTHER_HOST + ":8443";
    private static final int SYNTHETIC_PORT = 8443;
    private static final String SECRET = "secret_ABC-123_xyz";
    private static final InetAddress PINNED_PUBLIC = address("93.184.216.34");
    private static final InetAddress LOOPBACK = address("127.0.0.1");

    private static Path certDir;
    private static HttpsServer server;
    private static ExecutorService serverExecutor;
    private static SSLContext serverTls;
    private static SSLContext clientTrustGood;
    private static SSLContext clientTrustOther;

    private static final AtomicInteger HITS = new AtomicInteger();
    private static final AtomicReference<Captured> LAST = new AtomicReference<>();
    private static volatile CountDownLatch hangRelease = new CountDownLatch(1);
    private static volatile CountDownLatch hangStarted = new CountDownLatch(1);

    private final List<AutoCloseable> closeables = new ArrayList<>();

    private record Captured(String method, String path, String secretHeader, String contentType,
                            String hostHeader, String sni, byte[] body,
                            java.util.Map<String, List<String>> headers) {
    }

    private static InetAddress address(String literal) {
        try {
            return InetAddress.getByName(literal);
        } catch (UnknownHostException ex) {
            throw new AssertionError("bad test literal " + literal, ex);
        }
    }

    @BeforeAll
    static void generateCertificatesAndStartSyntheticReceiver() throws Exception {
        certDir = Files.createTempDirectory("nexachat-webhook-transport-test-");
        Path goodStore = certDir.resolve("good-server.p12");
        Path goodTrust = certDir.resolve("trust-good.p12");
        Path otherStore = certDir.resolve("other-server.p12");
        Path otherTrust = certDir.resolve("trust-other.p12");
        createServerKeystoreAndTruststore(goodStore, goodTrust, HOST);
        createServerKeystoreAndTruststore(otherStore, otherTrust, OTHER_HOST);

        serverTls = serverContext(goodStore);
        clientTrustGood = clientContext(goodTrust);
        clientTrustOther = clientContext(otherTrust);

        server = HttpsServer.create(new InetSocketAddress(LOOPBACK, SYNTHETIC_PORT), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(serverTls));
        serverExecutor = Executors.newFixedThreadPool(4, runnable -> {
            Thread thread = new Thread(runnable, "synthetic-webhook-receiver");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(serverExecutor);
        server.createContext("/", exchange -> handleRequest((HttpsExchange) exchange));
        server.start();
    }

    @AfterAll
    static void stopSyntheticReceiver() {
        if (server != null) {
            server.stop(0);
        }
        if (serverExecutor != null) {
            serverExecutor.shutdownNow();
        }
    }

    @BeforeEach
    void resetState() {
        HITS.set(0);
        LAST.set(null);
        hangRelease = new CountDownLatch(1);
        hangStarted = new CountDownLatch(1);
    }

    @AfterEach
    void closeOwned() throws Exception {
        hangRelease.countDown();
        for (AutoCloseable closeable : closeables) {
            closeable.close();
        }
        closeables.clear();
    }

    private static void createServerKeystoreAndTruststore(Path store, Path trust, String host)
            throws Exception {
        Path keytool = keytoolPath();
        runKeytool(keytool,
                "-genkeypair", "-alias", "server", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "2", "-dname", "CN=" + host,
                "-ext", "SAN=dns:" + host,
                "-keystore", store.toString(), "-storetype", "PKCS12",
                "-storepass", "changeit", "-keypass", "changeit", "-noprompt");
        Path cert = certDir.resolve(host + ".crt");
        runKeytool(keytool,
                "-exportcert", "-alias", "server", "-keystore", store.toString(),
                "-storepass", "changeit", "-rfc", "-file", cert.toString());
        runKeytool(keytool,
                "-importcert", "-noprompt", "-alias", "server", "-file", cert.toString(),
                "-keystore", trust.toString(), "-storetype", "PKCS12", "-storepass", "changeit");
    }

    private static Path keytoolPath() {
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Path exe = bin.resolve(System.getProperty("os.name", "").toLowerCase().contains("win")
                ? "keytool.exe" : "keytool");
        if (Files.exists(exe)) {
            return exe;
        }
        Path plain = bin.resolve("keytool");
        if (Files.exists(plain)) {
            return plain;
        }
        throw new IllegalStateException("keytool not found under " + bin);
    }

    private static void runKeytool(Path keytool, String... args) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(keytool.toString());
        command.addAll(Arrays.asList(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        boolean exited = process.waitFor(30, TimeUnit.SECONDS);
        if (!exited || process.exitValue() != 0) {
            process.destroyForcibly();
            throw new IllegalStateException("keytool failed: " + output);
        }
    }

    private static SSLContext serverContext(Path storePath) throws Exception {
        KeyStore store = loadStore(storePath);
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(store, "changeit".toCharArray());
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(kmf.getKeyManagers(), null, null);
        return context;
    }

    private static SSLContext clientContext(Path trustPath) throws Exception {
        KeyStore trust = loadStore(trustPath);
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trust);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, tmf.getTrustManagers(), null);
        return context;
    }

    private static KeyStore loadStore(Path path) throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream input = Files.newInputStream(path)) {
            store.load(input, "changeit".toCharArray());
        }
        return store;
    }

    private static void handleRequest(HttpsExchange exchange) {
        HITS.incrementAndGet();
        try {
            byte[] requestBody = exchange.getRequestBody().readAllBytes();
            String sni = requestedSni(exchange.getSSLSession());
            LAST.set(new Captured(
                    exchange.getRequestMethod(),
                    exchange.getRequestURI().getRawPath(),
                    exchange.getRequestHeaders().getFirst(PinnedWebhookTransport.SECRET_HEADER),
                    exchange.getRequestHeaders().getFirst("Content-Type"),
                    exchange.getRequestHeaders().getFirst("Host"),
                    sni,
                    requestBody,
                    caseInsensitiveHeaders(exchange.getRequestHeaders())));
            String path = exchange.getRequestURI().getPath();
            switch (path) {
                case "/redirect" -> {
                    exchange.getResponseHeaders().add("Location", OTHER_BASE + "/redirect-target");
                    sendEmpty(exchange, 302);
                }
                case "/large-body" -> {
                    byte[] big = new byte[5000];
                    Arrays.fill(big, (byte) 'x');
                    exchange.sendResponseHeaders(200, big.length);
                    try (OutputStream out = exchange.getResponseBody()) {
                        out.write(big);
                    }
                }
                case "/big-headers" -> {
                    for (int i = 0; i < 30; i++) {
                        exchange.getResponseHeaders().add("X-Big-" + i, "v".repeat(600));
                    }
                    sendBody(exchange, 200, new byte[0]);
                }
                case "/many-headers" -> {
                    for (int i = 0; i < 70; i++) {
                        exchange.getResponseHeaders().add("X-H-" + i, "v" + i);
                    }
                    sendBody(exchange, 200, new byte[0]);
                }
                case "/slow" -> {
                    Thread.sleep(2_000);
                    sendSafe(exchange, 200, "late".getBytes(StandardCharsets.UTF_8));
                }
                case "/hang" -> {
                    hangStarted.countDown();
                    awaitUninterruptibly(hangRelease);
                    sendSafe(exchange, 200, "released".getBytes(StandardCharsets.UTF_8));
                }
                case "/status429" -> {
                    exchange.getResponseHeaders().add("Retry-After", "120");
                    sendBody(exchange, 429, "RECEIVER_SECRET_BODY_429".getBytes(StandardCharsets.UTF_8));
                }
                case "/status429-huge-retry" -> {
                    exchange.getResponseHeaders().add("Retry-After", "9999");
                    sendBody(exchange, 429, "busy".getBytes(StandardCharsets.UTF_8));
                }
                case "/status429-http-date" -> {
                    String date = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME
                            .format(java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC).plusSeconds(45));
                    exchange.getResponseHeaders().add("Retry-After", date);
                    sendBody(exchange, 429, "busy-date".getBytes(StandardCharsets.UTF_8));
                }
                case "/status500" ->
                        sendBody(exchange, 500, "RECEIVER_SECRET_BODY_500".getBytes(StandardCharsets.UTF_8));
                case "/status204" -> sendEmpty(exchange, 204);
                default -> sendBody(exchange, 200, "ok".getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException ex) {
            exchange.close();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            exchange.close();
        }
    }

    private static java.util.Map<String, List<String>> caseInsensitiveHeaders(
            com.sun.net.httpserver.Headers headers) {
        java.util.TreeMap<String, List<String>> copy =
                new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        copy.putAll(headers);
        return copy;
    }

    private static void awaitUninterruptibly(CountDownLatch latch) {
        boolean done = false;
        while (!done) {
            try {
                done = latch.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                // Synthetic receiver stays open until the test releases it.
            }
        }
    }

    private static void sendBody(HttpsExchange exchange, int status, byte[] body) throws IOException {
        if (body.length == 0) {
            sendEmpty(exchange, status);
            return;
        }
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private static void sendEmpty(HttpsExchange exchange, int status) throws IOException {
        try {
            exchange.sendResponseHeaders(status, -1);
        } finally {
            exchange.close();
        }
    }

    private static void sendSafe(HttpsExchange exchange, int status, byte[] body) {
        try {
            sendBody(exchange, status, body);
        } catch (IOException ignored) {
            exchange.close();
        }
    }

    private static String requestedSni(SSLSession session) {
        if (session instanceof ExtendedSSLSession extended) {
            for (SNIServerName name : extended.getRequestedServerNames()) {
                if (name instanceof SNIHostName hostName) {
                    return hostName.getAsciiName();
                }
            }
        }
        return "";
    }

    private WebhookDestinationPolicy publicPolicy(AtomicInteger lookupCalls, InetAddress... answers) {
        WebhookDestinationPolicy policy = new WebhookDestinationPolicy(host -> {
            lookupCalls.incrementAndGet();
            return List.of(answers);
        }, 8);
        closeables.add(policy);
        return policy;
    }

    private WebhookDestinationPolicy publicPolicy() {
        return publicPolicy(new AtomicInteger(), PINNED_PUBLIC);
    }

    private PinnedWebhookTransport transport(SSLContext tls, WebhookDestinationPolicy policy,
                                             Consumer<BotDeliveryProperties> customizer) {
        BotDeliveryProperties properties = new BotDeliveryProperties();
        customizer.accept(properties);
        properties.validate();
        AtomicReference<InetAddress> mappedInput = new AtomicReference<>();
        PinnedWebhookTransport transport = new PinnedWebhookTransport(properties, policy, tls, pinned -> {
            mappedInput.set(pinned);
            return LOOPBACK;
        });
        closeables.add(transport);
        return transport;
    }

    private PinnedWebhookTransport transport() {
        return transport(clientTrustGood, publicPolicy(), props -> {
        });
    }

    @Test
    void deliversWithPinnedPublicAddressOriginalHostSniAndSecretHeader() throws Exception {
        AtomicInteger lookupCalls = new AtomicInteger();
        WebhookDestinationPolicy policy = new WebhookDestinationPolicy(host -> {
            if (lookupCalls.incrementAndGet() == 1) {
                return List.of(PINNED_PUBLIC);
            }
            return List.of(address("10.0.0.1"));
        }, 8);
        closeables.add(policy);
        PinnedWebhookTransport transport = transport(clientTrustGood, policy, props -> {
        });

        byte[] payload = "{\"update_id\":1}".getBytes(StandardCharsets.UTF_8);
        PinnedWebhookTransport.DeliveryOutcome outcome =
                transport.deliver(BASE + "/capture", SECRET, payload, () -> false);

        assertThat(outcome.success()).isTrue();
        assertThat(outcome.statusCode()).isEqualTo(200);
        assertThat(outcome.errorCode()).isNull();
        assertThat(outcome.retryAfterSeconds()).isNull();
        // The first validated answer is frozen; rebinding to 10.0.0.1 is never consulted.
        assertThat(lookupCalls.get()).isEqualTo(1);
        Captured captured = LAST.get();
        assertThat(captured).isNotNull();
        assertThat(captured.method()).isEqualTo("POST");
        assertThat(captured.path()).isEqualTo("/capture");
        assertThat(captured.secretHeader()).isEqualTo(SECRET);
        assertThat(captured.contentType()).startsWith("application/json");
        assertThat(captured.hostHeader()).contains(HOST).doesNotContain("127.0.0.1");
        assertThat(captured.sni()).isEqualTo(HOST);
        assertThat(captured.body()).isEqualTo(payload);
    }

    @Test
    void rejectsUntrustedCertificate() {
        PinnedWebhookTransport transport = transport(clientTrustOther, publicPolicy(), props -> {
        });

        PinnedWebhookTransport.DeliveryOutcome outcome =
                transport.deliver(BASE + "/capture", SECRET, "{}".getBytes(StandardCharsets.UTF_8),
                        () -> false);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.statusCode()).isZero();
        assertThat(outcome.errorCode()).isEqualTo("TLS_FAILED");
        assertThat(HITS.get()).isZero();
    }

    @Test
    void rejectsCertificateHostnameMismatch() {
        PinnedWebhookTransport transport = transport();

        PinnedWebhookTransport.DeliveryOutcome outcome =
                transport.deliver(OTHER_BASE + "/capture", SECRET, "{}".getBytes(StandardCharsets.UTF_8),
                        () -> false);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.statusCode()).isZero();
        assertThat(outcome.errorCode()).isEqualTo("TLS_FAILED");
        assertThat(HITS.get()).isZero();
    }

    @Test
    void doesNotFollowRedirects() {
        PinnedWebhookTransport transport = transport();

        PinnedWebhookTransport.DeliveryOutcome outcome =
                transport.deliver(BASE + "/redirect", SECRET, "{}".getBytes(StandardCharsets.UTF_8),
                        () -> false);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.statusCode()).isEqualTo(302);
        assertThat(outcome.errorCode()).isEqualTo("REDIRECT_BLOCKED");
        assertThat(HITS.get()).isEqualTo(1);
        assertThat(LAST.get().path()).isEqualTo("/redirect");
    }

    @Test
    void rejectsOversizedResponseBody() {
        PinnedWebhookTransport transport = transport();

        PinnedWebhookTransport.DeliveryOutcome outcome =
                transport.deliver(BASE + "/large-body", SECRET, "{}".getBytes(StandardCharsets.UTF_8),
                        () -> false);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.statusCode()).isEqualTo(200);
        assertThat(outcome.errorCode()).isEqualTo("RESPONSE_TOO_LARGE");
    }

    @Test
    void rejectsResponseHeaderBlockOverCumulativeByteLimit() {
        PinnedWebhookTransport transport = transport();

        PinnedWebhookTransport.DeliveryOutcome outcome =
                transport.deliver(BASE + "/big-headers", SECRET, "{}".getBytes(StandardCharsets.UTF_8),
                        () -> false);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.errorCode()).isEqualTo("HEADER_LIMIT");
    }

    @Test
    void rejectsResponseWithTooManyHeadersBeforeParsingAttempt() {
        PinnedWebhookTransport transport = transport();

        PinnedWebhookTransport.DeliveryOutcome outcome =
                transport.deliver(BASE + "/many-headers", SECRET, "{}".getBytes(StandardCharsets.UTF_8),
                        () -> false);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.errorCode()).isIn("HEADER_LIMIT", "PROTOCOL_ERROR");
    }

    @Test
    void rejectsOversizedRequestInvalidSecretAndPrivateDestinationWithoutNetwork() {
        PinnedWebhookTransport transport = transport();
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);

        PinnedWebhookTransport.DeliveryOutcome tooLarge =
                transport.deliver(BASE + "/capture", SECRET, new byte[65_537], () -> false);
        assertThat(tooLarge.success()).isFalse();
        assertThat(tooLarge.errorCode()).isEqualTo("REQUEST_TOO_LARGE");

        PinnedWebhookTransport.DeliveryOutcome nullBody =
                transport.deliver(BASE + "/capture", SECRET, null, () -> false);
        assertThat(nullBody.errorCode()).isEqualTo("INVALID_REQUEST");

        PinnedWebhookTransport.DeliveryOutcome badSecret =
                transport.deliver(BASE + "/capture", "bad secret!", body, () -> false);
        assertThat(badSecret.errorCode()).isEqualTo("INVALID_SECRET");

        PinnedWebhookTransport.DeliveryOutcome nullSecret =
                transport.deliver(BASE + "/capture", null, body, () -> false);
        assertThat(nullSecret.errorCode()).isEqualTo("INVALID_SECRET");

        PinnedWebhookTransport.DeliveryOutcome longSecret =
                transport.deliver(BASE + "/capture", "a".repeat(257), body, () -> false);
        assertThat(longSecret.errorCode()).isEqualTo("INVALID_SECRET");

        assertThat(HITS.get()).isZero();

        WebhookDestinationPolicy privatePolicy =
                new WebhookDestinationPolicy(host -> List.of(LOOPBACK), 8);
        closeables.add(privatePolicy);
        PinnedWebhookTransport privateTransport = transport(clientTrustGood, privatePolicy, props -> {
        });
        PinnedWebhookTransport.DeliveryOutcome privateOutcome =
                privateTransport.deliver(BASE + "/capture", SECRET, body, () -> false);
        assertThat(privateOutcome.success()).isFalse();
        assertThat(privateOutcome.errorCode())
                .isEqualTo(WebhookDestinationPolicy.CODE_NON_PUBLIC_ADDRESS);
        assertThat(HITS.get()).isZero();
    }

    @Test
    void enforcesTotalDeadlineAgainstSlowReceiver() {
        PinnedWebhookTransport transport = transport(clientTrustGood, publicPolicy(), props -> {
            props.getHttp().setTotalTimeoutMs(300);
            props.getHttp().setReadTimeoutMs(300);
        });
        long start = System.nanoTime();

        PinnedWebhookTransport.DeliveryOutcome outcome =
                transport.deliver(BASE + "/slow", SECRET, "{}".getBytes(StandardCharsets.UTF_8),
                        () -> false);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.errorCode()).isEqualTo("TIMEOUT");
        assertThat(elapsedMs).isLessThan(2_000);
    }

    @Test
    void cancellationAbortsInFlightRequestPromptly() throws Exception {
        PinnedWebhookTransport transport = transport();
        AtomicBoolean cancelled = new AtomicBoolean(false);
        AtomicReference<PinnedWebhookTransport.DeliveryOutcome> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread deliver = new Thread(() -> {
            try {
                result.set(transport.deliver(BASE + "/hang", SECRET,
                        "{}".getBytes(StandardCharsets.UTF_8), cancelled::get));
            } catch (Throwable ex) {
                failure.set(ex);
            }
        }, "transport-cancel-caller");
        deliver.setDaemon(true);
        long start = System.nanoTime();
        deliver.start();
        assertThat(hangStarted.await(2, TimeUnit.SECONDS)).isTrue();
        cancelled.set(true);
        deliver.join(3_000);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        hangRelease.countDown();

        assertThat(failure.get()).isNull();
        assertThat(deliver.isAlive()).isFalse();
        assertThat(result.get()).isNotNull();
        assertThat(result.get().success()).isFalse();
        assertThat(result.get().errorCode()).isEqualTo("CANCELLED");
        assertThat(elapsedMs).isLessThan(2_500);
        assertThat(HITS.get()).isEqualTo(1);
    }

    @Test
    void mapsNon2xxBoundedRetryAfterAndSuccess204() {
        PinnedWebhookTransport transport = transport();
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);

        PinnedWebhookTransport.DeliveryOutcome rateLimited =
                transport.deliver(BASE + "/status429", SECRET, body, () -> false);
        assertThat(rateLimited.success()).isFalse();
        assertThat(rateLimited.statusCode()).isEqualTo(429);
        assertThat(rateLimited.errorCode()).isEqualTo("RATE_LIMITED");
        assertThat(rateLimited.retryAfterSeconds()).isEqualTo(120);

        PinnedWebhookTransport.DeliveryOutcome hugeRetry =
                transport.deliver(BASE + "/status429-huge-retry", SECRET, body, () -> false);
        assertThat(hugeRetry.statusCode()).isEqualTo(429);
        assertThat(hugeRetry.retryAfterSeconds()).isEqualTo(300);

        PinnedWebhookTransport.DeliveryOutcome serverError =
                transport.deliver(BASE + "/status500", SECRET, body, () -> false);
        assertThat(serverError.success()).isFalse();
        assertThat(serverError.statusCode()).isEqualTo(500);
        assertThat(serverError.errorCode()).isEqualTo("HTTP_ERROR");
        assertThat(serverError.retryAfterSeconds()).isNull();

        PinnedWebhookTransport.DeliveryOutcome noContent =
                transport.deliver(BASE + "/status204", SECRET, body, () -> false);
        assertThat(noContent.success()).isTrue();
        assertThat(noContent.statusCode()).isEqualTo(204);
        assertThat(noContent.errorCode()).isNull();
        // Exactly one request per deliver call: no ambient/automatic retry.
        assertThat(HITS.get()).isEqualTo(4);
    }

    @Test
    void neverLogsSecretRequestBodyOrReceiverBody() {
        Logger logger = (Logger) LoggerFactory.getLogger(PinnedWebhookTransport.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        Level previous = logger.getLevel();
        logger.setLevel(Level.DEBUG);
        logger.addAppender(appender);
        try {
            PinnedWebhookTransport transport = transport();

            transport.deliver(BASE + "/capture", "LOG_SECRET_TOKEN_XYZ",
                    "PAYLOAD_SECRET_BODY_XYZ".getBytes(StandardCharsets.UTF_8), () -> false);
            transport.deliver(BASE + "/status500", "LOG_SECRET_TOKEN_XYZ",
                    "PAYLOAD_SECRET_BODY_XYZ".getBytes(StandardCharsets.UTF_8), () -> false);
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(previous);
        }
        List<String> messages = appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
        String joined = String.join("\n", messages);
        assertThat(joined).doesNotContain("LOG_SECRET_TOKEN_XYZ");
        assertThat(joined).doesNotContain("PAYLOAD_SECRET_BODY_XYZ");
        assertThat(joined).doesNotContain("RECEIVER_SECRET_BODY_500");
        assertThat(joined).doesNotContain("RECEIVER_SECRET_BODY_429");
        assertThat(messages).allMatch(message -> message.length() < 200);
    }

    @Test
    void deliversAllowlistedSignedHeadersAndParsesHttpDateRetryAfter() {
        PinnedWebhookTransport transport = transport();
        byte[] payload = "{\"event\":\"ping\"}".getBytes(StandardCharsets.UTF_8);
        String ts = "1700000000";
        String sig = PinnedWebhookTransport.computeSignature(SECRET, ts, payload);
        java.util.Map<String, String> extra = new java.util.LinkedHashMap<>();
        extra.put(PinnedWebhookTransport.EVENT_HEADER, "ping");
        extra.put(PinnedWebhookTransport.BOT_ID_HEADER, "11111111-1111-4111-8111-111111111111");
        extra.put(PinnedWebhookTransport.DELIVERY_HEADER, "22222222-2222-4222-8222-222222222222");
        extra.put(PinnedWebhookTransport.ATTEMPT_HEADER, "1");
        extra.put(PinnedWebhookTransport.TIMESTAMP_HEADER, ts);
        extra.put(PinnedWebhookTransport.SIGNATURE_HEADER, sig);
        extra.put("X-Forbidden-Header", "must-not-send");
        extra.put("Authorization", "Bearer nope");

        PinnedWebhookTransport.DeliveryOutcome ok =
                transport.deliver(BASE + "/capture", SECRET, payload, extra, () -> false);
        assertThat(ok.success()).isTrue();
        Captured captured = LAST.get();
        assertThat(captured.headers().get(PinnedWebhookTransport.EVENT_HEADER)).containsExactly("ping");
        assertThat(captured.headers().get(PinnedWebhookTransport.BOT_ID_HEADER))
                .containsExactly("11111111-1111-4111-8111-111111111111");
        assertThat(captured.headers().get(PinnedWebhookTransport.DELIVERY_HEADER))
                .containsExactly("22222222-2222-4222-8222-222222222222");
        assertThat(captured.headers().get(PinnedWebhookTransport.ATTEMPT_HEADER)).containsExactly("1");
        assertThat(captured.headers().get(PinnedWebhookTransport.TIMESTAMP_HEADER)).containsExactly(ts);
        assertThat(captured.headers().get(PinnedWebhookTransport.SIGNATURE_HEADER)).containsExactly(sig);
        assertThat(captured.headers()).doesNotContainKey("X-Forbidden-Header");
        assertThat(captured.headers()).doesNotContainKey("Authorization");

        PinnedWebhookTransport.DeliveryOutcome httpDate =
                transport.deliver(BASE + "/status429-http-date", SECRET, payload, () -> false);
        assertThat(httpDate.success()).isFalse();
        assertThat(httpDate.statusCode()).isEqualTo(429);
        assertThat(httpDate.errorCode()).isEqualTo("RATE_LIMITED");
        assertThat(httpDate.retryAfterSeconds()).isBetween(30, 50);
    }
}
