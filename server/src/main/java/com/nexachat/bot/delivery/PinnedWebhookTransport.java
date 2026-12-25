package com.nexachat.bot.delivery;

import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.config.TlsConfig;
import org.apache.hc.client5.http.impl.DefaultSchemePortResolver;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.io.ManagedHttpClientConnectionFactory;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.impl.routing.DefaultRoutePlanner;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.client5.http.ssl.ClientTlsStrategyBuilder;
import org.apache.hc.client5.http.ssl.DefaultHostnameVerifier;
import org.apache.hc.client5.http.ssl.HostnameVerificationPolicy;
import org.apache.hc.client5.http.ssl.TlsSocketStrategy;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.MessageConstraintException;
import org.apache.hc.core5.http.ProtocolException;
import org.apache.hc.core5.http.config.Http1Config;
import org.apache.hc.core5.http.io.SocketConfig;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.http.message.BasicHeader;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.http.ssl.TLS;
import org.apache.hc.core5.ssl.SSLContexts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/**
 * Secure, bounded outbound webhook transport.
 *
 * <p>Each attempt validates the destination through
 * {@link WebhookDestinationPolicy}, freezes the validated public IPs into an
 * immutable Apache {@link DnsResolver}, and sends the request to the original
 * hostname URI so TLS SNI, certificate hostname verification and the HTTP
 * {@code Host} header all retain the configured public identity. A fresh
 * single-connection manager/client is created per attempt: no shared pool, no
 * redirects, no automatic retries, no proxy/system-property routing, no
 * cookies, no compression, and no trust-all path. Pool/connect/TLS/read/total
 * deadlines, request/response/header byte caps, header count and concurrency
 * are bounded. Receiver bodies and the webhook secret are never logged or
 * returned.</p>
 */
@Component
public class PinnedWebhookTransport implements AutoCloseable {

    public static final String SECRET_HEADER = "X-NexaChat-Bot-Api-Secret-Token";
    public static final String EVENT_HEADER = "X-NexaChat-Webhook-Event";
    public static final String BOT_ID_HEADER = "X-NexaChat-Bot-Id";
    public static final String DELIVERY_HEADER = "X-NexaChat-Webhook-Delivery";
    public static final String ATTEMPT_HEADER = "X-NexaChat-Webhook-Attempt";
    public static final String TIMESTAMP_HEADER = "X-NexaChat-Webhook-Timestamp";
    public static final String SIGNATURE_HEADER = "X-NexaChat-Webhook-Signature-256";
    public static final String SIGNATURE_PREFIX = "sha256=";
    public static final Pattern SECRET_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,256}");
    private static final Set<String> ALLOWED_EXTRA_HEADERS = Set.of(
            EVENT_HEADER, BOT_ID_HEADER, DELIVERY_HEADER, ATTEMPT_HEADER,
            TIMESTAMP_HEADER, SIGNATURE_HEADER);
    private static final int MAX_EXTRA_HEADER_VALUE_LEN = 128;
    private static final Logger log = LoggerFactory.getLogger(PinnedWebhookTransport.class);
    private static final ProxySelector NO_PROXY_SELECTOR = new ProxySelector() {
        @Override
        public List<Proxy> select(URI uri) {
            return List.of(Proxy.NO_PROXY);
        }

        @Override
        public void connectFailed(URI uri, java.net.SocketAddress sa, IOException ioe) {
            // Never retried; nothing to record here.
        }
    };

    /**
     * Bounded outcome of one delivery attempt. {@code errorCode} is a safe
     * stable code; {@code retryAfterSeconds} is parsed only from a 429
     * {@code Retry-After} header and capped to the configured retry bound.
     */
    public record DeliveryOutcome(boolean success, int statusCode, String errorCode,
                                  Integer retryAfterSeconds, long durationMs) {
        public boolean retryable() {
            return !success;
        }
    }

    private final BotDeliveryProperties properties;
    private final WebhookDestinationPolicy policy;
    private final TlsSocketStrategy tlsStrategy;
    private final UnaryOperator<InetAddress> testAddressMapping;
    private final ScheduledExecutorService scheduler;
    private final boolean ownedScheduler;
    private final Semaphore concurrency;

    /** Production wiring: system trust store, no address override, shared watchdog scheduler. */
    @Autowired
    public PinnedWebhookTransport(BotDeliveryProperties properties, WebhookDestinationPolicy policy,
                                  @Qualifier("botWebhookTransportScheduler")
                                  ScheduledExecutorService scheduler) {
        this(properties, policy, systemTlsContext(), null, scheduler, false);
    }

    /**
     * Package-private test seam for synthetic HTTPS trust and a loopback
     * receiver mapping. Production configuration never supplies either;
     * destination validation and public-IP pinning still execute unchanged.
     */
    PinnedWebhookTransport(BotDeliveryProperties properties, WebhookDestinationPolicy policy,
                           SSLContext tlsContext, UnaryOperator<InetAddress> testAddressMapping) {
        this(properties, policy, tlsContext, testAddressMapping, null, true);
    }

    PinnedWebhookTransport(BotDeliveryProperties properties, WebhookDestinationPolicy policy,
                           SSLContext tlsContext, UnaryOperator<InetAddress> testAddressMapping,
                           ScheduledExecutorService scheduler) {
        this(properties, policy, tlsContext, testAddressMapping, scheduler, scheduler == null);
    }

    private PinnedWebhookTransport(BotDeliveryProperties properties, WebhookDestinationPolicy policy,
                                   SSLContext tlsContext, UnaryOperator<InetAddress> testAddressMapping,
                                   ScheduledExecutorService scheduler, boolean ownedScheduler) {
        this.properties = Objects.requireNonNull(properties, "properties").validate();
        this.policy = Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(tlsContext, "tlsContext");
        this.tlsStrategy = ClientTlsStrategyBuilder.create()
                .setSslContext(tlsContext)
                .setTlsVersions(TLS.V_1_2, TLS.V_1_3)
                .setHostVerificationPolicy(HostnameVerificationPolicy.BOTH)
                .setHostnameVerifier(new DefaultHostnameVerifier())
                .buildClassic();
        this.testAddressMapping = testAddressMapping;
        if (scheduler == null) {
            this.scheduler = BotDeliveryConfiguration.singleDaemonScheduler("bot-webhook-watchdog");
            this.ownedScheduler = true;
        } else {
            this.scheduler = scheduler;
            this.ownedScheduler = ownedScheduler;
        }
        this.concurrency = new Semaphore(properties.getHttp().getGlobalConcurrency(), true);
    }

    private static SSLContext systemTlsContext() {
        try {
            return SSLContexts.createSystemDefault();
        } catch (RuntimeException ex) {
            throw new IllegalStateException("System TLS trust context is unavailable", ex);
        }
    }

    @Override
    public void close() {
        if (ownedScheduler) {
            scheduler.shutdownNow();
        }
    }

    /**
     * Computes {@code sha256=<hex>} HMAC-SHA256 over {@code "<timestamp>.<rawBody>"}
     * using the webhook secret, matching {@code AppUpdateWebhookController}.
     */
    public static String computeSignature(String secretToken, String timestamp, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secretToken.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            byte[] digest = mac.doFinal(rawBody == null ? new byte[0] : rawBody);
            return SIGNATURE_PREFIX + HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Unable to compute HMAC-SHA256 webhook signature", ex);
        }
    }

    /**
     * Validates and delivers one JSON webhook payload. The body is bounded to
     * the configured request cap, the secret to the allowed header alphabet,
     * and every network step to the configured deadlines.
     */
    public DeliveryOutcome deliver(String url, String secretToken, byte[] body, BooleanSupplier cancelled) {
        return deliver(url, secretToken, body, Map.of(), cancelled);
    }

    /**
     * Validates and delivers one JSON webhook payload with optional allowlisted
     * {@code X-NexaChat-*} tracing and HMAC-SHA256 signature headers.
     */
    public DeliveryOutcome deliver(String url, String secretToken, byte[] body,
                                   Map<String, String> extraHeaders, BooleanSupplier cancelled) {
        long startNanos = System.nanoTime();
        BooleanSupplier cancelCheck = cancelled == null ? () -> false : cancelled;
        if (cancelCheck.getAsBoolean()) {
            return failure("CANCELLED", startNanos);
        }
        if (body == null) {
            return failure("INVALID_REQUEST", startNanos);
        }
        if (body.length > properties.getHttp().getRequestMaxBytes()) {
            return failure("REQUEST_TOO_LARGE", startNanos);
        }
        if (secretToken == null || !SECRET_PATTERN.matcher(secretToken).matches()) {
            return failure("INVALID_SECRET", startNanos);
        }
        WebhookDestinationPolicy.PinnedDestination destination;
        try {
            destination = policy.resolve(url);
        } catch (WebhookDestinationPolicy.InvalidDestinationException ex) {
            return failure(ex.code(), startNanos);
        } catch (RuntimeException ex) {
            return failure("DESTINATION_REJECTED", startNanos);
        }
        return deliverPinned(destination, secretToken, body,
                extraHeaders == null ? Map.of() : extraHeaders, cancelCheck, startNanos);
    }

    /**
     * Delivers one JSON webhook payload using an already validated and resolved
     * {@link WebhookDestinationPolicy.PinnedDestination} so callers that ran
     * DNS resolution outside a transaction do not resolve the hostname twice.
     */
    public DeliveryOutcome deliverPinned(WebhookDestinationPolicy.PinnedDestination destination,
                                         String secretToken, byte[] body,
                                         Map<String, String> extraHeaders,
                                         BooleanSupplier cancelled) {
        long startNanos = System.nanoTime();
        BooleanSupplier cancelCheck = cancelled == null ? () -> false : cancelled;
        if (cancelCheck.getAsBoolean()) {
            return failure("CANCELLED", startNanos);
        }
        if (destination == null || body == null) {
            return failure("INVALID_REQUEST", startNanos);
        }
        if (body.length > properties.getHttp().getRequestMaxBytes()) {
            return failure("REQUEST_TOO_LARGE", startNanos);
        }
        if (secretToken == null || !SECRET_PATTERN.matcher(secretToken).matches()) {
            return failure("INVALID_SECRET", startNanos);
        }
        return deliverPinned(destination, secretToken, body,
                extraHeaders == null ? Map.of() : extraHeaders, cancelCheck, startNanos);
    }

    private DeliveryOutcome deliverPinned(WebhookDestinationPolicy.PinnedDestination destination,
                                          String secretToken, byte[] body,
                                          Map<String, String> extraHeaders,
                                          BooleanSupplier cancelCheck, long startNanos) {
        long totalNanos = TimeUnit.MILLISECONDS.toNanos(properties.getHttp().getTotalTimeoutMs());
        long deadlineNanos = startNanos + totalNanos;
        long remaining = deadlineNanos - System.nanoTime();
        boolean acquired;
        try {
            acquired = remaining > 0 && concurrency.tryAcquire(remaining, TimeUnit.NANOSECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return failure("CANCELLED", startNanos);
        }
        if (!acquired) {
            return cancelCheck.getAsBoolean() ? failure("CANCELLED", startNanos)
                    : failure("TIMEOUT", startNanos);
        }
        try {
            if (cancelCheck.getAsBoolean()) {
                return failure("CANCELLED", startNanos);
            }
            return attempt(destination, secretToken, body, extraHeaders,
                    cancelCheck, startNanos, deadlineNanos);
        } finally {
            concurrency.release();
        }
    }

    private DeliveryOutcome attempt(WebhookDestinationPolicy.PinnedDestination destination,
                                    String secretToken, byte[] body,
                                    Map<String, String> extraHeaders,
                                    BooleanSupplier cancelCheck,
                                    long startNanos, long deadlineNanos) {
        BotDeliveryProperties.Http limits = properties.getHttp();
        long remainingMs = Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
        int connectMs = (int) Math.min(limits.getConnectTimeoutMs(), remainingMs);
        int readMs = (int) Math.min(limits.getReadTimeoutMs(), remainingMs);
        int poolMs = (int) Math.min(limits.getPoolTimeoutMs(), remainingMs);
        int handshakeMs = (int) Math.min(limits.getTlsHandshakeTimeoutMs(), remainingMs);
        int totalMs = (int) Math.min(limits.getTotalTimeoutMs(), remainingMs);

        DnsResolver pinnedResolver = new PinnedDnsResolver(destination, testAddressMapping);
        ManagedHttpClientConnectionFactory connectionFactory = ManagedHttpClientConnectionFactory.builder()
                .http1Config(Http1Config.custom()
                        .setMaxHeaderCount(limits.getMaxHeaderCount())
                        .setMaxLineLength(limits.getMaxHeaderLineBytes())
                        .build())
                .build();
        PoolingHttpClientConnectionManager manager = PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(pinnedResolver)
                .setTlsSocketStrategy(tlsStrategy)
                .setConnectionFactory(connectionFactory)
                .setMaxConnTotal(1)
                .setMaxConnPerRoute(1)
                .setDefaultSocketConfig(SocketConfig.custom()
                        .setSoTimeout(readMs, TimeUnit.MILLISECONDS)
                        .setTcpNoDelay(true)
                        .build())
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setConnectTimeout(connectMs, TimeUnit.MILLISECONDS)
                        .setSocketTimeout(readMs, TimeUnit.MILLISECONDS)
                        .build())
                .setDefaultTlsConfig(TlsConfig.custom()
                        .setHandshakeTimeout(handshakeMs, TimeUnit.MILLISECONDS)
                        .setSupportedProtocols(TLS.V_1_2, TLS.V_1_3)
                        .build())
                .build();
        RequestConfig requestConfig = RequestConfig.custom()
                .setConnectTimeout(connectMs, TimeUnit.MILLISECONDS)
                .setConnectionRequestTimeout(poolMs, TimeUnit.MILLISECONDS)
                .setResponseTimeout(totalMs, TimeUnit.MILLISECONDS)
                .setRedirectsEnabled(false)
                .setContentCompressionEnabled(false)
                .setExpectContinueEnabled(false)
                .setProtocolUpgradeEnabled(false)
                .setAuthenticationEnabled(false)
                .setHardCancellationEnabled(true)
                .setProxy(null)
                .build();
        CloseableHttpClient client = HttpClientBuilder.create()
                .setConnectionManager(manager)
                .setConnectionManagerShared(false)
                .setRoutePlanner(new DirectOnlyRoutePlanner())
                .setProxySelector(NO_PROXY_SELECTOR)
                .setDefaultRequestConfig(requestConfig)
                .disableConnectionState()
                .disableRedirectHandling()
                .disableAutomaticRetries()
                .disableCookieManagement()
                .disableContentCompression()
                .disableAuthCaching()
                .disableDefaultUserAgent()
                .build();
        HttpPost post = new HttpPost(destination.canonicalUri());
        post.setConfig(requestConfig);
        post.setEntity(new ByteArrayEntity(body, ContentType.APPLICATION_JSON));
        post.setHeader(new BasicHeader(SECRET_HEADER, secretToken, true));
        for (Map.Entry<String, String> entry : extraHeaders.entrySet()) {
            String name = entry.getKey();
            String value = entry.getValue();
            if (name != null && ALLOWED_EXTRA_HEADERS.contains(name)
                    && value != null && isSafeHeaderValue(value)) {
                post.setHeader(new BasicHeader(name, value));
            }
        }

        AtomicBoolean finished = new AtomicBoolean(false);
        AtomicBoolean cancelledFlag = new AtomicBoolean(false);
        AtomicBoolean timedOutFlag = new AtomicBoolean(false);
        ScheduledFuture<?> watchdog;
        try {
            watchdog = scheduler.scheduleWithFixedDelay(() -> {
                if (finished.get()) {
                    return;
                }
                if (cancelCheck.getAsBoolean()) {
                    if (cancelledFlag.compareAndSet(false, true)) {
                        cancelQuietly(post);
                    }
                } else if (System.nanoTime() >= deadlineNanos) {
                    if (timedOutFlag.compareAndSet(false, true)) {
                        cancelQuietly(post);
                    }
                }
            }, 5, 15, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException ex) {
            closeQuietly(client, manager);
            return failure("TRANSPORT_UNAVAILABLE", startNanos);
        }

        try {
            DeliveryOutcome outcome = client.execute(post, HttpClientContext.create(),
                    response -> handleResponse(response, deadlineNanos, cancelCheck, startNanos));
            if (outcome.success()) {
                log.debug("Webhook delivery succeeded status={}", outcome.statusCode());
            } else {
                log.debug("Webhook delivery failed status={} code={}",
                        outcome.statusCode(), outcome.errorCode());
            }
            return outcome;
        } catch (IOException ex) {
            if (cancelCheck.getAsBoolean() || cancelledFlag.get()) {
                return failure("CANCELLED", startNanos);
            }
            if (timedOutFlag.get() || System.nanoTime() >= deadlineNanos) {
                return failure("TIMEOUT", startNanos);
            }
            if (post.isCancelled()) {
                return failure(timedOutFlag.get() ? "TIMEOUT" : "CANCELLED", startNanos);
            }
            return mapIOException(ex, startNanos);
        } catch (RuntimeException ex) {
            if (cancelCheck.getAsBoolean() || cancelledFlag.get()) {
                return failure("CANCELLED", startNanos);
            }
            if (timedOutFlag.get() || System.nanoTime() >= deadlineNanos) {
                return failure("TIMEOUT", startNanos);
            }
            return failure("TRANSPORT_ERROR", startNanos);
        } finally {
            finished.set(true);
            watchdog.cancel(true);
            closeQuietly(client, manager);
        }
    }

    private static void cancelQuietly(HttpPost post) {
        try {
            post.cancel();
        } catch (RuntimeException ignored) {
            // Cancellation is best effort; the owning deadline still bounds the call.
        }
    }

    private static void closeQuietly(CloseableHttpClient client,
                                     PoolingHttpClientConnectionManager manager) {
        try {
            client.close();
        } catch (IOException ignored) {
            // Closing a per-attempt client must never mask the delivery outcome.
        }
        // The client owns the non-shared manager, so this is an idempotent safety close.
        manager.close();
    }

    private DeliveryOutcome handleResponse(ClassicHttpResponse response, long deadlineNanos,
                                           BooleanSupplier cancelCheck, long startNanos) throws IOException {
        BotDeliveryProperties.Http limits = properties.getHttp();
        int status = response.getCode();
        Header[] headers = response.getHeaders();
        if (headers == null) {
            headers = new Header[0];
        }
        if (headers.length > limits.getMaxHeaderCount()) {
            return failure(status, "HEADER_LIMIT", startNanos, null);
        }
        long headerBytes = 0;
        for (Header header : headers) {
            String name = header.getName() == null ? "" : header.getName();
            String value = header.getValue() == null ? "" : header.getValue();
            headerBytes += name.getBytes(StandardCharsets.UTF_8).length
                    + value.getBytes(StandardCharsets.UTF_8).length + 4L;
            if (headerBytes > limits.getMaxHeaderBytes()) {
                return failure(status, "HEADER_LIMIT", startNanos, null);
            }
        }
        if (status >= 300 && status < 400) {
            return failure(status, "REDIRECT_BLOCKED", startNanos, null);
        }
        HttpEntity entity = response.getEntity();
        boolean tooLarge = false;
        if (entity != null) {
            long contentLength = entity.getContentLength();
            if (contentLength > limits.getResponseMaxBytes()) {
                tooLarge = true;
            } else {
                try (InputStream input = entity.getContent()) {
                    if (input != null) {
                        byte[] buffer = new byte[1024];
                        long total = 0;
                        int read;
                        while ((read = input.read(buffer)) != -1) {
                            total += read;
                            if (total > limits.getResponseMaxBytes()) {
                                tooLarge = true;
                                break;
                            }
                            if (cancelCheck.getAsBoolean()) {
                                return failure(status, "CANCELLED", startNanos, null);
                            }
                            if (System.nanoTime() >= deadlineNanos) {
                                return failure(status, "TIMEOUT", startNanos, null);
                            }
                        }
                    }
                }
            }
        }
        if (tooLarge) {
            return failure(status, "RESPONSE_TOO_LARGE", startNanos, null);
        }
        if (cancelCheck.getAsBoolean()) {
            return failure(status, "CANCELLED", startNanos, null);
        }
        if (System.nanoTime() >= deadlineNanos) {
            return failure(status, "TIMEOUT", startNanos, null);
        }
        if (status >= 200 && status < 300) {
            return new DeliveryOutcome(true, status, null, null, elapsedMillis(startNanos));
        }
        Integer retryAfter = status == 429 ? parseRetryAfter(response) : null;
        return failure(status, status == 429 ? "RATE_LIMITED" : "HTTP_ERROR", startNanos, retryAfter);
    }

    private Integer parseRetryAfter(ClassicHttpResponse response) {
        Header header = response.getFirstHeader("Retry-After");
        if (header == null || header.getValue() == null) {
            return null;
        }
        String value = header.getValue().trim();
        if (value.isEmpty() || value.length() > 64) {
            return null;
        }
        int cap = Math.min(300, properties.getWorker().getRetryMaxSeconds());
        boolean digitsOnly = value.length() <= 9;
        if (digitsOnly) {
            for (int i = 0; i < value.length(); i++) {
                if (value.charAt(i) < '0' || value.charAt(i) > '9') {
                    digitsOnly = false;
                    break;
                }
            }
        }
        if (digitsOnly) {
            try {
                long seconds = Long.parseLong(value);
                return (int) Math.min(Math.max(0, seconds), cap);
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        // RFC 9110 HTTP-date form (e.g. "Wed, 21 Oct 2015 07:28:00 GMT").
        try {
            Instant target = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant();
            long seconds = Duration.between(Instant.now(), target).getSeconds();
            return (int) Math.min(Math.max(0, seconds), cap);
        } catch (DateTimeParseException ex) {
            return null;
        }
    }

    private static boolean isSafeHeaderValue(String value) {
        if (value.isEmpty() || value.length() > MAX_EXTRA_HEADER_VALUE_LEN) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c >= 0x7f) {
                return false;
            }
        }
        return true;
    }

    private static DeliveryOutcome mapIOException(IOException ex, long startNanos) {
        Throwable cursor = ex;
        while (cursor != null) {
            if (cursor instanceof MessageConstraintException) {
                return failure("HEADER_LIMIT", startNanos);
            }
            if (cursor instanceof ProtocolException) {
                return failure("PROTOCOL_ERROR", startNanos);
            }
            if (cursor instanceof SSLException) {
                return failure("TLS_FAILED", startNanos);
            }
            if (cursor instanceof SocketTimeoutException || cursor instanceof HttpTimeoutException) {
                return failure("TIMEOUT", startNanos);
            }
            if (cursor instanceof ConnectException) {
                return failure("CONNECT_FAILED", startNanos);
            }
            if (cursor instanceof UnknownHostException) {
                return failure("DNS_FAILED", startNanos);
            }
            cursor = cursor.getCause();
        }
        return failure("NETWORK_ERROR", startNanos);
    }

    private static DeliveryOutcome failure(String code, long startNanos) {
        return new DeliveryOutcome(false, 0, code, null, elapsedMillis(startNanos));
    }

    private static DeliveryOutcome failure(int statusCode, String code, long startNanos,
                                           Integer retryAfterSeconds) {
        return new DeliveryOutcome(false, statusCode, code, retryAfterSeconds, elapsedMillis(startNanos));
    }

    private static long elapsedMillis(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    /** Immutable resolver that only returns the frozen validated addresses. */
    private static final class PinnedDnsResolver implements DnsResolver {
        private final WebhookDestinationPolicy.PinnedDestination destination;
        private final UnaryOperator<InetAddress> testAddressMapping;

        private PinnedDnsResolver(WebhookDestinationPolicy.PinnedDestination destination,
                                  UnaryOperator<InetAddress> testAddressMapping) {
            this.destination = destination;
            this.testAddressMapping = testAddressMapping;
        }

        @Override
        public InetAddress[] resolve(String host) throws UnknownHostException {
            if (host == null || !destination.hostname().equalsIgnoreCase(host)) {
                throw new UnknownHostException("Unexpected webhook host");
            }
            List<InetAddress> pinned = destination.addresses();
            InetAddress[] resolved = new InetAddress[pinned.size()];
            for (int i = 0; i < pinned.size(); i++) {
                InetAddress address = pinned.get(i);
                if (testAddressMapping != null) {
                    address = testAddressMapping.apply(address);
                    if (address == null) {
                        throw new UnknownHostException("Synthetic test receiver is unavailable");
                    }
                }
                resolved[i] = address;
            }
            return resolved;
        }

        @Override
        public String resolveCanonicalHostname(String host) throws UnknownHostException {
            if (host == null || !destination.hostname().equalsIgnoreCase(host)) {
                throw new UnknownHostException("Unexpected webhook host");
            }
            return destination.hostname();
        }
    }

    /** Direct route only; an ambient proxy selector never applies. */
    private static final class DirectOnlyRoutePlanner extends DefaultRoutePlanner {
        private DirectOnlyRoutePlanner() {
            super(DefaultSchemePortResolver.INSTANCE);
        }

        @Override
        protected HttpHost determineProxy(HttpHost target, HttpContext context) {
            return null;
        }
    }
}
