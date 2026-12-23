package com.nexachat.bot.delivery;

import java.io.IOException;
import java.net.IDN;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Destination policy for outbound bot webhooks.
 *
 * <p>Accepts only canonical public HTTPS URLs (length &lt;= 2048, ports 443 or
 * 8443, no userinfo/query/fragment/IP/numeric-obfuscated/local/reserved host)
 * and validates <em>every</em> DNS answer against a conservative IANA
 * special-purpose address table before freezing the answer set into a
 * {@link PinnedDestination}. Mixed public/private answers, IPv4-mapped IPv6,
 * transition/Teredo/6to4/documentation/loopback/link-local/multicast/reserved
 * addresses are all rejected. The returned address list is immutable so a
 * later DNS change cannot affect an already validated destination.</p>
 */
public final class WebhookDestinationPolicy implements AutoCloseable {

    public static final int MAX_URL_LENGTH = 2048;
    public static final int MAX_DNS_ANSWERS = 8;
    public static final int DEFAULT_DNS_THREADS = 2;
    public static final int DEFAULT_DNS_TIMEOUT_MS = 2_000;

    private static final Pattern NUMERIC_HOST = Pattern.compile("^[0-9.]+$");
    private static final Pattern HEX_LABEL = Pattern.compile("0x[0-9a-f]+");
    private static final Set<String> RESERVED_SUFFIXES = Set.of(
            "localhost", "local", "internal", "invalid", "test", "example", "home.arpa", "onion");

    /** Safe failure codes returned to callers and persisted as webhook error codes. */
    public static final String CODE_INVALID_URL = "INVALID_URL";
    public static final String CODE_URL_TOO_LONG = "URL_TOO_LONG";
    public static final String CODE_INVALID_SCHEME = "INVALID_SCHEME";
    public static final String CODE_USERINFO_NOT_ALLOWED = "USERINFO_NOT_ALLOWED";
    public static final String CODE_QUERY_NOT_ALLOWED = "QUERY_NOT_ALLOWED";
    public static final String CODE_FRAGMENT_NOT_ALLOWED = "FRAGMENT_NOT_ALLOWED";
    public static final String CODE_IP_NOT_ALLOWED = "IP_NOT_ALLOWED";
    public static final String CODE_INVALID_HOST = "INVALID_HOST";
    public static final String CODE_LOCAL_HOST_NOT_ALLOWED = "LOCAL_HOST_NOT_ALLOWED";
    public static final String CODE_INVALID_PORT = "INVALID_PORT";
    public static final String CODE_NON_PUBLIC_ADDRESS = "NON_PUBLIC_ADDRESS";
    public static final String CODE_DNS_FAILED = "DNS_FAILED";
    public static final String CODE_DNS_CAPACITY = "DNS_CAPACITY";
    public static final String CODE_DNS_TIMEOUT = "DNS_TIMEOUT";
    public static final String CODE_DNS_ANSWER_LIMIT = "DNS_ANSWER_LIMIT";

    /** Raised for any destination that must not be contacted; message is always safe to persist. */
    public static final class InvalidDestinationException extends RuntimeException {
        private final String code;

        public InvalidDestinationException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    /** Testable DNS lookup seam; production uses {@link BoundedDnsLookup}. */
    @FunctionalInterface
    public interface DnsLookup {
        List<InetAddress> resolve(String hostname) throws IOException;
    }

    /**
     * Frozen validated destination: canonical ASCII-host URI, original hostname
     * for Host/SNI/certificate verification, port, and immutable public IP list.
     */
    public record PinnedDestination(URI canonicalUri, String hostname, int port,
                                    List<InetAddress> addresses) {
        public PinnedDestination {
            if (hostname == null || hostname.isBlank() || !hostname.equals(hostname.toLowerCase(Locale.ROOT))) {
                throw new InvalidDestinationException(CODE_INVALID_HOST, "Webhook hostname is invalid");
            }
            if (port != 443 && port != 8443) {
                throw new InvalidDestinationException(CODE_INVALID_PORT, "Webhook port is not allowed");
            }
            if (canonicalUri == null || !"https".equalsIgnoreCase(canonicalUri.getScheme())
                    || !hostname.equalsIgnoreCase(canonicalUri.getHost())) {
                throw new InvalidDestinationException(CODE_INVALID_URL, "Webhook canonical URI is invalid");
            }
            if (addresses == null || addresses.isEmpty()) {
                throw new InvalidDestinationException(CODE_DNS_FAILED, "Webhook hostname did not resolve");
            }
            List<InetAddress> frozen = new ArrayList<>(addresses.size());
            for (InetAddress address : addresses) {
                if (!isPublicAddress(address)) {
                    throw new InvalidDestinationException(CODE_NON_PUBLIC_ADDRESS,
                            "Webhook destination is not a public address");
                }
                frozen.add(address);
            }
            addresses = List.copyOf(frozen);
        }
    }

    private final DnsLookup lookup;
    private final int maxAnswers;
    private final BoundedDnsLookup ownedLookup;

    /** Production constructor: bounded DNS executor from validated properties. */
    public WebhookDestinationPolicy(BotDeliveryProperties properties) {
        Objects.requireNonNull(properties, "properties");
        BotDeliveryProperties.Dns dns = properties.getDns();
        dns.validate();
        if (dns.getThreads() != DEFAULT_DNS_THREADS) {
            // The plan fixes the DNS worker at two threads; configuration still
            // allows 1 for a smaller single-thread deployment.
        }
        BoundedDnsLookup bounded = new BoundedDnsLookup(hostname -> List.of(hostnameAnswers(hostname)),
                dns.getThreads(), dns.getQueueCapacity(), dns.getTimeoutMs());
        this.ownedLookup = bounded;
        this.lookup = bounded;
        this.maxAnswers = dns.getMaxAnswers();
    }

    /** Package-private test seam; production configuration always uses the bounded lookup. */
    WebhookDestinationPolicy(DnsLookup lookup, int maxAnswers) {
        this.lookup = Objects.requireNonNull(lookup, "lookup");
        if (maxAnswers < 1 || maxAnswers > MAX_DNS_ANSWERS) {
            throw new IllegalArgumentException("maxAnswers must be 1..8");
        }
        this.maxAnswers = maxAnswers;
        this.ownedLookup = null;
    }

    private static InetAddress[] hostnameAnswers(String hostname) throws UnknownHostException {
        return InetAddress.getAllByName(hostname);
    }

    @Override
    public void close() {
        if (ownedLookup != null) {
            ownedLookup.close();
        }
    }

    /**
     * Validates the URL, resolves it with the bounded lookup, rejects any
     * forbidden answer and returns a frozen destination.
     */
    public PinnedDestination resolve(String url) {
        Target target = parseUrl(url);
        List<InetAddress> answers;
        try {
            answers = lookup.resolve(target.hostname());
        } catch (InvalidDestinationException ex) {
            throw ex;
        } catch (DnsLookupException ex) {
            throw new InvalidDestinationException(ex.code(), "Webhook hostname could not be resolved");
        } catch (UnknownHostException ex) {
            throw new InvalidDestinationException(CODE_DNS_FAILED, "Webhook hostname could not be resolved");
        } catch (IOException | RuntimeException ex) {
            throw new InvalidDestinationException(CODE_DNS_FAILED, "Webhook hostname could not be resolved");
        }
        if (answers == null || answers.isEmpty()) {
            throw new InvalidDestinationException(CODE_DNS_FAILED, "Webhook hostname did not resolve");
        }
        if (answers.size() > maxAnswers) {
            throw new InvalidDestinationException(CODE_DNS_ANSWER_LIMIT,
                    "Webhook hostname returned too many addresses");
        }
        Set<InetAddress> unique = new LinkedHashSet<>();
        for (InetAddress answer : answers) {
            if (answer == null || !isPublicAddress(answer)) {
                throw new InvalidDestinationException(CODE_NON_PUBLIC_ADDRESS,
                        "Webhook destination is not a public address");
            }
            unique.add(answer);
        }
        if (unique.isEmpty()) {
            throw new InvalidDestinationException(CODE_DNS_FAILED, "Webhook hostname did not resolve");
        }
        URI canonical = target.canonicalUri();
        return new PinnedDestination(canonical, target.hostname(), target.port(), List.copyOf(unique));
    }

    private record Target(String hostname, int port, URI canonicalUri) {
    }

    private static Target parseUrl(String url) {
        if (url == null || url.isEmpty()) {
            throw new InvalidDestinationException(CODE_INVALID_URL, "Webhook URL is required");
        }
        if (url.length() > MAX_URL_LENGTH) {
            throw new InvalidDestinationException(CODE_URL_TOO_LONG, "Webhook URL is too long");
        }
        for (int i = 0; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c <= 0x20 || c == 0x7f) {
                throw new InvalidDestinationException(CODE_INVALID_URL, "Webhook URL contains invalid characters");
            }
        }
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException ex) {
            throw new InvalidDestinationException(CODE_INVALID_URL, "Webhook URL is invalid");
        }
        if (uri.isOpaque()) {
            throw new InvalidDestinationException(CODE_INVALID_URL, "Webhook URL is invalid");
        }
        String scheme = uri.getScheme();
        if (scheme == null || !scheme.equalsIgnoreCase("https")) {
            throw new InvalidDestinationException(CODE_INVALID_SCHEME, "Webhook URL must use HTTPS");
        }
        if (uri.getRawUserInfo() != null || uri.getUserInfo() != null) {
            throw new InvalidDestinationException(CODE_USERINFO_NOT_ALLOWED, "Webhook URL must not contain userinfo");
        }
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
            if (uri.getRawQuery() != null) {
                throw new InvalidDestinationException(CODE_QUERY_NOT_ALLOWED, "Webhook URL must not contain a query");
            }
            throw new InvalidDestinationException(CODE_FRAGMENT_NOT_ALLOWED,
                    "Webhook URL must not contain a fragment");
        }
        String rawAuthority = uri.getRawAuthority();
        if (rawAuthority == null || rawAuthority.isEmpty()) {
            throw new InvalidDestinationException(CODE_INVALID_HOST, "Webhook hostname is required");
        }
        if (rawAuthority.indexOf('@') >= 0) {
            throw new InvalidDestinationException(CODE_USERINFO_NOT_ALLOWED, "Webhook URL must not contain userinfo");
        }
        if (rawAuthority.startsWith("[")) {
            throw new InvalidDestinationException(CODE_IP_NOT_ALLOWED, "Webhook host must be a public DNS name");
        }
        String rawHost;
        String rawPort = null;
        int colon = rawAuthority.indexOf(':');
        if (colon >= 0) {
            if (rawAuthority.indexOf(':', colon + 1) >= 0) {
                throw new InvalidDestinationException(CODE_IP_NOT_ALLOWED,
                        "Webhook host must be a public DNS name");
            }
            rawHost = rawAuthority.substring(0, colon);
            rawPort = rawAuthority.substring(colon + 1);
        } else {
            rawHost = rawAuthority;
        }
        if (rawHost.isEmpty()) {
            throw new InvalidDestinationException(CODE_INVALID_HOST, "Webhook hostname is required");
        }
        if (rawHost.indexOf('%') >= 0) {
            throw new InvalidDestinationException(CODE_INVALID_HOST, "Webhook hostname is invalid");
        }
        int port = 443;
        if (rawPort != null) {
            if (rawPort.isEmpty() || rawPort.length() > 5) {
                throw new InvalidDestinationException(CODE_INVALID_PORT, "Webhook port is not allowed");
            }
            if (rawPort.length() > 1 && rawPort.charAt(0) == '0') {
                throw new InvalidDestinationException(CODE_INVALID_PORT, "Webhook port is not allowed");
            }
            for (int i = 0; i < rawPort.length(); i++) {
                char c = rawPort.charAt(i);
                if (c < '0' || c > '9') {
                    throw new InvalidDestinationException(CODE_INVALID_PORT, "Webhook port is not allowed");
                }
            }
            try {
                port = Integer.parseInt(rawPort);
            } catch (NumberFormatException ex) {
                throw new InvalidDestinationException(CODE_INVALID_PORT, "Webhook port is not allowed");
            }
            if (port != 443 && port != 8443) {
                throw new InvalidDestinationException(CODE_INVALID_PORT, "Webhook port is not allowed");
            }
        }
        String hostname = canonicalHost(rawHost);
        String rawPath = uri.getRawPath();
        if (rawPath == null || rawPath.isEmpty()) {
            rawPath = "/";
        }
        if (rawPath.indexOf('\\') >= 0) {
            throw new InvalidDestinationException(CODE_INVALID_URL, "Webhook URL path is invalid");
        }
        if (!rawPath.startsWith("/")) {
            throw new InvalidDestinationException(CODE_INVALID_URL, "Webhook URL path is invalid");
        }
        URI canonical;
        try {
            canonical = new URI("https://" + hostname + (port == 443 ? "" : ":" + port) + rawPath);
        } catch (URISyntaxException ex) {
            throw new InvalidDestinationException(CODE_INVALID_URL, "Webhook URL is invalid");
        }
        return new Target(hostname, port, canonical);
    }

    private static String canonicalHost(String rawHost) {
        if (rawHost.endsWith(".") || rawHost.startsWith(".") || rawHost.contains("..")) {
            throw new InvalidDestinationException(CODE_INVALID_HOST, "Webhook hostname is invalid");
        }
        String lower = rawHost.toLowerCase(Locale.ROOT);
        if (rawHost.indexOf(':') >= 0 || lower.startsWith("[") || lower.endsWith("]")) {
            throw new InvalidDestinationException(CODE_IP_NOT_ALLOWED, "Webhook host must be a public DNS name");
        }
        if (looksNumeric(rawHost) || looksNumeric(lower)) {
            throw new InvalidDestinationException(CODE_IP_NOT_ALLOWED, "Webhook host must be a public DNS name");
        }
        String ascii;
        try {
            ascii = IDN.toASCII(rawHost, IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException ex) {
            throw new InvalidDestinationException(CODE_INVALID_HOST, "Webhook hostname is invalid");
        }
        if (ascii.isEmpty() || ascii.length() > 253) {
            throw new InvalidDestinationException(CODE_INVALID_HOST, "Webhook hostname is invalid");
        }
        if (looksNumeric(ascii)) {
            throw new InvalidDestinationException(CODE_IP_NOT_ALLOWED, "Webhook host must be a public DNS name");
        }
        String[] labels = ascii.split("\\.", -1);
        if (labels.length < 2) {
            throw new InvalidDestinationException(CODE_LOCAL_HOST_NOT_ALLOWED,
                    "Webhook host must be a public DNS name");
        }
        for (String label : labels) {
            if (label.isEmpty() || label.length() > 63 || label.charAt(0) == '-'
                    || label.charAt(label.length() - 1) == '-') {
                throw new InvalidDestinationException(CODE_INVALID_HOST, "Webhook hostname is invalid");
            }
            for (int i = 0; i < label.length(); i++) {
                char c = label.charAt(i);
                if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-')) {
                    throw new InvalidDestinationException(CODE_INVALID_HOST, "Webhook hostname is invalid");
                }
            }
        }
        String tld = labels[labels.length - 1];
        boolean tldDigits = !tld.isEmpty();
        for (int i = 0; i < tld.length(); i++) {
            if (tld.charAt(i) < '0' || tld.charAt(i) > '9') {
                tldDigits = false;
                break;
            }
        }
        if (tldDigits) {
            throw new InvalidDestinationException(CODE_IP_NOT_ALLOWED, "Webhook host must be a public DNS name");
        }
        for (String reserved : RESERVED_SUFFIXES) {
            if (ascii.equals(reserved) || ascii.endsWith("." + reserved)) {
                throw new InvalidDestinationException(CODE_LOCAL_HOST_NOT_ALLOWED,
                        "Webhook host must be a public DNS name");
            }
        }
        return ascii;
    }

    private static boolean looksNumeric(String host) {
        if (NUMERIC_HOST.matcher(host).matches()) {
            return true;
        }
        if (HEX_LABEL.matcher(host).matches()) {
            return true;
        }
        String[] labels = host.split("\\.", -1);
        if (labels.length == 0) {
            return false;
        }
        boolean allNumericOrHex = true;
        for (String label : labels) {
            if (!(NUMERIC_HOST.matcher(label).matches() || HEX_LABEL.matcher(label).matches())) {
                allNumericOrHex = false;
                break;
            }
        }
        return allNumericOrHex;
    }

    /** Conservative public-address check; any special-purpose address is rejected. */
    public static boolean isPublicAddress(InetAddress address) {
        if (address == null) {
            return false;
        }
        if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = address.getAddress();
        if (address instanceof Inet4Address && bytes.length == 4) {
            return isPublicIpv4(bytes);
        }
        if (address instanceof Inet6Address && bytes.length == 16) {
            return isPublicIpv6(bytes);
        }
        return false;
    }

    private static boolean isPublicIpv4(byte[] b) {
        long v = ((b[0] & 0xffL) << 24) | ((b[1] & 0xffL) << 16)
                | ((b[2] & 0xffL) << 8) | (b[3] & 0xffL);
        return !(inV4(v, 0x00000000L, 8)      // 0.0.0.0/8 this network
                || inV4(v, 0x0a000000L, 8)    // 10.0.0.0/8 private
                || inV4(v, 0x64400000L, 10)   // 100.64.0.0/10 shared
                || inV4(v, 0x7f000000L, 8)    // 127.0.0.0/8 loopback
                || inV4(v, 0xa9fe0000L, 16)   // 169.254.0.0/16 link-local
                || inV4(v, 0xac100000L, 12)   // 172.16.0.0/12 private
                || inV4(v, 0xc0000000L, 24)   // 192.0.0.0/24 IETF protocol
                || inV4(v, 0xc0000200L, 24)   // 192.0.2.0/24 documentation
                || inV4(v, 0xc01fc400L, 24)   // 192.31.196.0/24 AS112
                || inV4(v, 0xc034c100L, 24)   // 192.52.193.0/24 AMT
                || inV4(v, 0xc0586300L, 24)   // 192.88.99.0/24 6to4 relay
                || inV4(v, 0xc0a80000L, 16)   // 192.168.0.0/16 private
                || inV4(v, 0xc0af3000L, 24)   // 192.175.48.0/24 AS112
                || inV4(v, 0xc6120000L, 15)   // 198.18.0.0/15 benchmark
                || inV4(v, 0xc6336400L, 24)   // 198.51.100.0/24 documentation
                || inV4(v, 0xcb007100L, 24)   // 203.0.113.0/24 documentation
                || inV4(v, 0xe0000000L, 4)    // 224.0.0.0/4 multicast
                || inV4(v, 0xf0000000L, 4));  // 240.0.0.0/4 reserved/broadcast
    }

    private static boolean inV4(long value, long prefix, int bits) {
        long mask = bits == 32 ? 0xffffffffL : (~((1L << (32 - bits)) - 1)) & 0xffffffffL;
        return (value & mask) == (prefix & mask);
    }

    private static int u(byte value) {
        return value & 0xff;
    }

    private static boolean isPublicIpv6(byte[] b) {
        // Only global unicast 2000::/3 can be public; this removes ::, ::1,
        // IPv4-mapped/translated, NAT64 64:ff9b::/96, 100::/64, ULA fc00::/7,
        // link-local fe80::/10, site-local fec0::/10 and multicast ff00::/8.
        if ((u(b[0]) & 0xE0) != 0x20) {
            return false;
        }
        if (u(b[0]) == 0x20 && u(b[1]) == 0x01 && (u(b[2]) & 0xFE) == 0x00) {
            return false; // 2001::/23 IETF protocol assignments incl. Teredo/ORCHID
        }
        if (u(b[0]) == 0x20 && u(b[1]) == 0x01 && u(b[2]) == 0x0d && u(b[3]) == 0xb8) {
            return false; // 2001:db8::/32 documentation
        }
        if (u(b[0]) == 0x20 && u(b[1]) == 0x01 && u(b[2]) == 0x00 && u(b[3]) == 0x04
                && u(b[4]) == 0x01 && u(b[5]) == 0x12) {
            return false; // 2001:4:112::/48 AS112
        }
        if (u(b[0]) == 0x20 && u(b[1]) == 0x02) {
            return false; // 2002::/16 6to4
        }
        if (u(b[0]) == 0x26 && u(b[1]) == 0x20 && u(b[2]) == 0x00 && u(b[3]) == 0x4f
                && u(b[4]) == 0x80 && u(b[5]) == 0x00) {
            return false; // 2620:4f:8000::/48 AS112
        }
        if (u(b[0]) == 0x3f && u(b[1]) == 0xff && (u(b[2]) & 0xf0) == 0x00) {
            return false; // 3fff::/20 documentation
        }
        return !(u(b[0]) == 0x5f && u(b[1]) == 0x00); // 5f00::/16 SRv6 SIDs
    }

    /** DNS failure carrying a bounded safe code. */
    public static final class DnsLookupException extends IOException {
        private final String code;

        DnsLookupException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    /**
     * Bounded DNS lookup: a fixed set of daemon threads and a bounded queue, so
     * a resolver call that ignores interruption cannot grow the thread count.
     * Every wait is bounded by the configured timeout; overflow fails closed.
     */
    static final class BoundedDnsLookup implements DnsLookup, AutoCloseable {
        @FunctionalInterface
        interface RawLookup {
            List<InetAddress> resolve(String hostname) throws IOException;
        }

        private final RawLookup raw;
        private final ThreadPoolExecutor executor;
        private final long timeoutMs;

        BoundedDnsLookup(BotDeliveryProperties.Dns config) {
            this(BoundedDnsLookup::hostnameAnswersAsList,
                    config.getThreads(), config.getQueueCapacity(), config.getTimeoutMs());
        }

        BoundedDnsLookup(RawLookup raw, int threads, int queueCapacity, long timeoutMs) {
            if (threads < 1 || threads > 2) {
                throw new IllegalArgumentException("DNS threads must be 1..2");
            }
            if (queueCapacity < 1) {
                throw new IllegalArgumentException("DNS queue capacity must be positive");
            }
            this.raw = Objects.requireNonNull(raw, "raw");
            this.timeoutMs = timeoutMs;
            AtomicInteger counter = new AtomicInteger();
            ThreadFactory factory = runnable -> {
                Thread thread = new Thread(runnable, "bot-webhook-dns-" + counter.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            };
            this.executor = new ThreadPoolExecutor(threads, threads, 0L, TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(queueCapacity), factory, new ThreadPoolExecutor.AbortPolicy());
        }

        private static List<InetAddress> hostnameAnswersAsList(String hostname) throws IOException {
            return List.of(hostnameAnswers(hostname));
        }

        @Override
        public List<InetAddress> resolve(String hostname) throws IOException {
            Future<List<InetAddress>> future;
            try {
                future = executor.submit(() -> raw.resolve(hostname));
            } catch (RejectedExecutionException ex) {
                throw new DnsLookupException(CODE_DNS_CAPACITY, "DNS lookup capacity exhausted");
            }
            try {
                List<InetAddress> answers = future.get(timeoutMs, TimeUnit.MILLISECONDS);
                return answers == null ? List.of() : answers;
            } catch (TimeoutException ex) {
                future.cancel(true);
                throw new DnsLookupException(CODE_DNS_TIMEOUT, "DNS lookup timed out");
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                future.cancel(true);
                throw new DnsLookupException(CODE_DNS_TIMEOUT, "DNS lookup was interrupted");
            } catch (ExecutionException ex) {
                Throwable cause = ex.getCause();
                if (cause instanceof IOException io) {
                    throw io;
                }
                throw new DnsLookupException(CODE_DNS_FAILED, "DNS lookup failed");
            }
        }

        int threadCount() {
            return executor.getPoolSize();
        }

        int queuedCount() {
            return executor.getQueue().size();
        }

        @Override
        public void close() {
            executor.shutdownNow();
        }
    }
}
