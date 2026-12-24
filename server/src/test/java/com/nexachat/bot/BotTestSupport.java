package com.nexachat.bot;


import com.nexachat.bot.repository.BotRegistryRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.bot.delivery.BotDeliveryProperties;
import com.nexachat.bot.delivery.PinnedWebhookTransport;
import com.nexachat.bot.delivery.WebhookDestinationPolicy;
import com.nexachat.testutil.FeatureItSupport;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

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
import java.lang.reflect.Constructor;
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
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Existing test reset truncates users; re-establish the credential-free built-in identities and registry rows. */
public abstract class BotTestSupport extends FeatureItSupport {
    @Autowired
    protected BotRegistryRepository botRegistryRepository;

    @BeforeEach
    void seedBots() {
        botRegistryRepository.seedBuiltins();
    }

    protected String botsPath(UUID conversation) { return "/api/v1/conversations/" + conversation + "/bots"; }

    /**
     * Genuine stored WEBHOOK mode fixture for plan 03-07 (before plan 03-09
     * adds the configuration control API): writes the real bot_dispatch_config mode,
     * destination and authoritative bots.delivery_generation bump so polling
     * conflicts are proven against persisted state, never a stubbed service.
     */
    protected void storeWebhookModeFixture(UUID botId) {
        int updated = jdbcTemplate.update("""
                UPDATE bot_dispatch_config
                SET mode = 'WEBHOOK', webhook_url = ?,
                    poll_lease_id = NULL, poll_lease_until = NULL, updated_at = now()
                WHERE bot_id = ?
                """, "https://webhook-fixture.example.test/hook", botId);
        if (updated != 1) {
            jdbcTemplate.update("""
                    INSERT INTO bot_dispatch_config (bot_id, mode, webhook_url)
                    VALUES (?, 'WEBHOOK', ?)
                    """, botId, "https://webhook-fixture.example.test/hook");
        }
        jdbcTemplate.update(
                "UPDATE bots SET delivery_generation = delivery_generation + 1 WHERE id = ?", botId);
    }

    // ---------------------------------------------------------- webhook helpers

    protected record IssuedBot(UUID id, String username, String token) {
    }

    protected IssuedBot createOwnedExternalBot(Actor owner, String username, String displayName)
            throws Exception {
        Map<String, Object> body = Map.of(
                "username", username,
                "displayName", displayName,
                "description", "Webhook worker test bot");
        MvcResult result = mockMvc.perform(post("/api/v1/bots/me")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode node = json(result);
        return new IssuedBot(UUID.fromString(node.get("bot").get("id").asText()), username,
                node.get("token").asText());
    }

    protected void setPingCommand(IssuedBot bot) throws Exception {
        mockMvc.perform(post("/api/v1/bot-api/setMyCommands")
                        .header("X-NexaChat-Bot-Token", bot.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"commands\":[{\"command\":\"ping\","
                                + "\"description\":\"Ping command\","
                                + "\"usage_suffix\":\" <text>\"}]}"))
                .andExpect(status().isOk());
    }

    protected void installExternalBot(Actor actor, UUID conversation, String username)
            throws Exception {
        mockMvc.perform(put(botsPath(conversation) + "/" + username)
                        .header(HttpHeaders.AUTHORIZATION, bearer(actor)))
                .andExpect(status().isOk());
    }

    protected UUID sendPingCommand(UUID conversation, Actor sender, String username,
                                   String arguments) throws Exception {
        String suffix = arguments == null || arguments.isEmpty() ? "" : " " + arguments;
        MvcResult result = sendText(conversation, sender, "/ping@" + username + suffix)
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(json(result).get("id").asText());
    }

    protected void setOwnerWebhook(Actor owner, IssuedBot bot, String url, String secret)
            throws Exception {
        String body = "{\"url\":\"" + url + "\",\"secretAction\":\"REPLACE\","
                + "\"secretToken\":\"" + secret + "\"}";
        mockMvc.perform(put("/api/v1/bots/me/" + bot.id() + "/webhook")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());
    }

    protected void deleteOwnerWebhook(Actor owner, UUID botId, boolean dropPendingUpdates)
            throws Exception {
        mockMvc.perform(delete("/api/v1/bots/me/" + botId + "/webhook?dropPendingUpdates="
                        + dropPendingUpdates)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk());
    }

    protected String botUpdateState(UUID botId, long updateId) {
        return jdbcTemplate.queryForObject(
                "SELECT state FROM bot_updates WHERE bot_id = ? AND update_id = ?",
                String.class, botId, updateId);
    }

    protected long updateAttempts(UUID botId, long updateId) {
        return jdbcTemplate.queryForObject(
                "SELECT attempts FROM bot_updates WHERE bot_id = ? AND update_id = ?",
                Long.class, botId, updateId);
    }

    /**
     * Test-only synthetic HTTPS/DNS fixture: a real JDK HTTPS server on
     * loopback with a generated certificate for a public test hostname, a
     * synthetic DNS map validated by the production destination policy, and a
     * pinned transport seam that maps frozen public addresses to loopback.
     * No production code path reads any of this state.
     */
    protected static final class SyntheticWebhook {
        public static final String HOST = "webhook.receiver-nexachat.com";
        public static final String HOST_MISMATCH = "tls-mismatch.receiver-nexachat.com";
        public static final String HOST_SECOND = "second.receiver-nexachat.com";
        private static final int PORT = 8443;
        private static final String SECRET_ALPHABET_UNUSED = "unused";

        private static final InetAddress PUBLIC_IPV4 = address("93.184.216.34");
        private static final InetAddress LOOPBACK = address("127.0.0.1");

        private static final Set<String> FAILING_HOSTS = ConcurrentHashMap.newKeySet();
        private static final AtomicInteger DNS_LOOKUPS = new AtomicInteger();
        private static final AtomicBoolean DNS_GATE_ARMED = new AtomicBoolean();
        private static volatile CountDownLatch dnsGateStarted = new CountDownLatch(1);
        private static volatile CountDownLatch dnsGateRelease = new CountDownLatch(1);

        private static final CopyOnWriteArrayList<CapturedWebhook> CAPTURED =
                new CopyOnWriteArrayList<>();
        private static final Map<String, Queue<ScriptedResponse>> SCRIPTS =
                new ConcurrentHashMap<>();
        private static final AtomicBoolean HTTP_HOLD_ARMED = new AtomicBoolean();
        private static volatile CountDownLatch httpHoldStarted = new CountDownLatch(1);
        private static volatile CountDownLatch httpHoldRelease = new CountDownLatch(1);

        private static final Object LOCK = new Object();
        private static Path certDir;
        private static SSLContext serverTls;
        private static SSLContext clientTrust;
        private static HttpsServer server;
        private static ExecutorService serverExecutor;

        public record ScriptedResponse(int status, String retryAfter) {
            public static ScriptedResponse status(int status) {
                return new ScriptedResponse(status, null);
            }

            public static ScriptedResponse retryAfter(int status, String retryAfter) {
                return new ScriptedResponse(status, retryAfter);
            }
        }

        public record CapturedWebhook(String method, String path, String secretHeader,
                                      String contentType, String hostHeader, String sni,
                                      byte[] body, String eventHeader, String botIdHeader,
                                      String deliveryHeader, String attemptHeader,
                                      String timestampHeader, String signatureHeader) {
            public CapturedWebhook(String method, String path, String secretHeader,
                                   String contentType, String hostHeader, String sni,
                                   byte[] body) {
                this(method, path, secretHeader, contentType, hostHeader, sni, body,
                        null, null, null, null, null, null);
            }

            public String bodyText() {
                return new String(body, StandardCharsets.UTF_8);
            }

            public CapturedWebhook {
                body = body == null ? new byte[0] : body.clone();
            }

            @Override
            public byte[] body() {
                return body.clone();
            }
        }

        private SyntheticWebhook() {
        }

        public static String url(String path) {
            return "https://" + HOST + ":" + PORT + path;
        }

        public static String mismatchUrl(String path) {
            return "https://" + HOST_MISMATCH + ":" + PORT + path;
        }

        public static String secondUrl(String path) {
            return "https://" + HOST_SECOND + ":" + PORT + path;
        }

        public static void start() {
            synchronized (LOCK) {
                ensureStarted();
            }
        }

        public static void stop() {
            synchronized (LOCK) {
                if (server != null) {
                    server.stop(0);
                    server = null;
                }
                if (serverExecutor != null) {
                    serverExecutor.shutdownNow();
                    serverExecutor = null;
                }
            }
        }

        public static void reset() {
            CAPTURED.clear();
            SCRIPTS.clear();
            FAILING_HOSTS.clear();
            DNS_LOOKUPS.set(0);
            DNS_GATE_ARMED.set(false);
            dnsGateRelease.countDown();
            dnsGateStarted = new CountDownLatch(1);
            dnsGateRelease = new CountDownLatch(1);
            HTTP_HOLD_ARMED.set(false);
            httpHoldRelease.countDown();
            httpHoldStarted = new CountDownLatch(1);
            httpHoldRelease = new CountDownLatch(1);
        }

        public static int dnsLookups() {
            return DNS_LOOKUPS.get();
        }

        public static void blockNextDnsLookup() {
            dnsGateStarted = new CountDownLatch(1);
            dnsGateRelease = new CountDownLatch(1);
            DNS_GATE_ARMED.set(true);
        }

        public static boolean awaitDnsLookupBlocked(long seconds) {
            return awaitQuietly(dnsGateStarted, seconds);
        }

        public static void releaseDnsLookup() {
            DNS_GATE_ARMED.set(false);
            dnsGateRelease.countDown();
        }

        public static void failHost(String host) {
            FAILING_HOSTS.add(host);
        }

        public static void allowHost(String host) {
            FAILING_HOSTS.remove(host);
        }

        public static void armHttpHold() {
            httpHoldStarted = new CountDownLatch(1);
            httpHoldRelease = new CountDownLatch(1);
            HTTP_HOLD_ARMED.set(true);
        }

        public static boolean awaitHttpHold(long seconds) {
            return awaitQuietly(httpHoldStarted, seconds);
        }

        public static void releaseHttpHold() {
            HTTP_HOLD_ARMED.set(false);
            httpHoldRelease.countDown();
        }

        public static void script(String path, ScriptedResponse... responses) {
            SCRIPTS.put(path, new ConcurrentLinkedQueue<>(Arrays.asList(responses)));
        }

        public static List<CapturedWebhook> requests() {
            return List.copyOf(CAPTURED);
        }

        public static void clearRequests() {
            CAPTURED.clear();
        }

        public static WebhookDestinationPolicy policy() {
            WebhookDestinationPolicy.DnsLookup lookup = SyntheticWebhook::lookup;
            try {
                Constructor<WebhookDestinationPolicy> constructor =
                        WebhookDestinationPolicy.class.getDeclaredConstructor(
                                WebhookDestinationPolicy.DnsLookup.class, int.class);
                constructor.setAccessible(true);
                return constructor.newInstance(lookup,
                        WebhookDestinationPolicy.MAX_DNS_ANSWERS);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("synthetic DNS policy seam unavailable", failure);
            }
        }

        public static PinnedWebhookTransport transport(BotDeliveryProperties properties,
                                                       WebhookDestinationPolicy policy) {
            synchronized (LOCK) {
                ensureStarted();
            }
            try {
                Constructor<PinnedWebhookTransport> constructor =
                        PinnedWebhookTransport.class.getDeclaredConstructor(
                                BotDeliveryProperties.class, WebhookDestinationPolicy.class,
                                SSLContext.class, UnaryOperator.class);
                constructor.setAccessible(true);
                UnaryOperator<InetAddress> loopback = pinned -> LOOPBACK;
                return constructor.newInstance(properties, policy, clientTrust, loopback);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("synthetic transport seam unavailable", failure);
            }
        }

        private static List<InetAddress> lookup(String host) throws UnknownHostException {
            DNS_LOOKUPS.incrementAndGet();
            if (DNS_GATE_ARMED.compareAndSet(true, false)) {
                dnsGateStarted.countDown();
                awaitUninterruptibly(dnsGateRelease);
            }
            if (FAILING_HOSTS.contains(host)) {
                throw new UnknownHostException(host);
            }
            if (HOST.equalsIgnoreCase(host) || HOST_MISMATCH.equalsIgnoreCase(host)
                    || HOST_SECOND.equalsIgnoreCase(host)) {
                return List.of(PUBLIC_IPV4);
            }
            throw new UnknownHostException(host);
        }

        private static void ensureStarted() {
            if (server != null) {
                return;
            }
            try {
                if (clientTrust == null) {
                    certDir = Files.createTempDirectory("nexachat-webhook-worker-it-");
                    Path serverStore = certDir.resolve("server.p12");
                    Path trustStore = certDir.resolve("trust.p12");
                    createKeystoreAndTruststore(serverStore, trustStore, HOST);
                    serverTls = serverContext(serverStore);
                    clientTrust = clientContext(trustStore);
                }
                server = HttpsServer.create(new InetSocketAddress(LOOPBACK, PORT), 0);
                server.setHttpsConfigurator(new HttpsConfigurator(serverTls));
                serverExecutor = Executors.newFixedThreadPool(8, runnable -> {
                    Thread thread = new Thread(runnable, "synthetic-webhook-it-receiver");
                    thread.setDaemon(true);
                    return thread;
                });
                server.setExecutor(serverExecutor);
                server.createContext("/", exchange -> handleRequest((HttpsExchange) exchange));
                server.start();
            } catch (Exception failure) {
                throw new IllegalStateException("synthetic HTTPS receiver unavailable", failure);
            }
        }

        private static void handleRequest(HttpsExchange exchange) {
            try {
                byte[] body = exchange.getRequestBody().readAllBytes();
                String path = exchange.getRequestURI().getRawPath();
                CAPTURED.add(new CapturedWebhook(
                        exchange.getRequestMethod(),
                        path,
                        exchange.getRequestHeaders().getFirst(PinnedWebhookTransport.SECRET_HEADER),
                        exchange.getRequestHeaders().getFirst("Content-Type"),
                        exchange.getRequestHeaders().getFirst("Host"),
                        requestedSni(exchange.getSSLSession()),
                        body,
                        exchange.getRequestHeaders().getFirst(PinnedWebhookTransport.EVENT_HEADER),
                        exchange.getRequestHeaders().getFirst(PinnedWebhookTransport.BOT_ID_HEADER),
                        exchange.getRequestHeaders().getFirst(PinnedWebhookTransport.DELIVERY_HEADER),
                        exchange.getRequestHeaders().getFirst(PinnedWebhookTransport.ATTEMPT_HEADER),
                        exchange.getRequestHeaders().getFirst(PinnedWebhookTransport.TIMESTAMP_HEADER),
                        exchange.getRequestHeaders().getFirst(PinnedWebhookTransport.SIGNATURE_HEADER)));
                if ("/hold".equals(path) || "/hang".equals(path)) {
                    httpHoldStarted.countDown();
                    awaitUninterruptibly(httpHoldRelease);
                    sendEmpty(exchange, 200);
                    return;
                }
                if ("/redirect".equals(path)) {
                    exchange.getResponseHeaders().add("Location", mismatchUrl("/redirected"));
                    sendEmpty(exchange, 302);
                    return;
                }
                ScriptedResponse response;
                if ("/status500".equals(path)) {
                    response = ScriptedResponse.status(500);
                } else if ("/status429".equals(path)) {
                    response = ScriptedResponse.retryAfter(429, "9999");
                } else {
                    Queue<ScriptedResponse> queue = SCRIPTS.get(path);
                    response = queue == null ? null : queue.poll();
                }
                if (response == null) {
                    response = ScriptedResponse.status(200);
                }
                if (response.retryAfter() != null) {
                    exchange.getResponseHeaders().add("Retry-After", response.retryAfter());
                }
                sendEmpty(exchange, response.status());
            } catch (IOException failure) {
                exchange.close();
            }
        }

        private static void sendEmpty(HttpsExchange exchange, int status) {
            try {
                exchange.sendResponseHeaders(status, -1);
            } catch (IOException ignored) {
                // Receiver response failures are observed through the transport outcome.
            } finally {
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

        private static boolean awaitQuietly(CountDownLatch latch, long seconds) {
            try {
                return latch.await(seconds, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        private static void awaitUninterruptibly(CountDownLatch latch) {
            boolean done = false;
            while (!done) {
                try {
                    done = latch.await(20, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    // The synthetic receiver stays open until the test releases it.
                }
            }
        }

        private static InetAddress address(String literal) {
            try {
                return InetAddress.getByName(literal);
            } catch (UnknownHostException failure) {
                throw new IllegalStateException("bad test address " + literal, failure);
            }
        }

        private static void createKeystoreAndTruststore(Path store, Path trust, String host)
                throws Exception {
            Path keytool = keytoolPath();
            runKeytool(keytool,
                    "-genkeypair", "-alias", "server", "-keyalg", "RSA", "-keysize", "2048",
                    "-validity", "2", "-dname", "CN=" + host, "-ext", "SAN=dns:" + host,
                    "-keystore", store.toString(), "-storetype", "PKCS12",
                    "-storepass", "changeit", "-keypass", "changeit", "-noprompt");
            Path cert = certDir.resolve(host + ".crt");
            runKeytool(keytool,
                    "-exportcert", "-alias", "server", "-keystore", store.toString(),
                    "-storepass", "changeit", "-rfc", "-file", cert.toString());
            runKeytool(keytool,
                    "-importcert", "-noprompt", "-alias", "server", "-file", cert.toString(),
                    "-keystore", trust.toString(), "-storetype", "PKCS12",
                    "-storepass", "changeit");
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
            String output = new String(process.getInputStream().readAllBytes(),
                    StandardCharsets.UTF_8);
            boolean exited = process.waitFor(30, TimeUnit.SECONDS);
            if (!exited || process.exitValue() != 0) {
                process.destroyForcibly();
                throw new IllegalStateException("keytool failed: " + output);
            }
        }

        private static SSLContext serverContext(Path storePath) throws Exception {
            KeyStore store = loadStore(storePath);
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(
                    KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(store, "changeit".toCharArray());
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(kmf.getKeyManagers(), null, null);
            return context;
        }

        private static SSLContext clientContext(Path trustPath) throws Exception {
            KeyStore trust = loadStore(trustPath);
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(
                    TrustManagerFactory.getDefaultAlgorithm());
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
    }

    /** Synthetic DNS policy + trusted loopback transport seams for worker ITs only. */
    @TestConfiguration(proxyBeanMethods = false)
    public static class SyntheticWebhookConfiguration {
        @Bean
        @Primary
        public WebhookDestinationPolicy syntheticWebhookDestinationPolicy() {
            return SyntheticWebhook.policy();
        }

        @Bean(destroyMethod = "close")
        @Primary
        public PinnedWebhookTransport syntheticPinnedWebhookTransport(
                BotDeliveryProperties properties, WebhookDestinationPolicy policy) {
            return SyntheticWebhook.transport(properties, policy);
        }
    }
}
