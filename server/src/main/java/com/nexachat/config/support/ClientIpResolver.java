package com.nexachat.config.support;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.regex.Pattern;
import com.nexachat.config.properties.SecurityProperties;
/**
 * Resolves the client IP used as the per-IP rate-limit bucket key.
 *
 * <p>The trust anchor is the socket peer captured by
 * {@link ClientIpCaptureThenForwardedHeaderFilter} before Spring's forwarded-header
 * rewriting. Forwarding headers are read only when that peer matches
 * {@code nexachat.security.trusted-proxy-cidrs}; a direct caller can therefore
 * never choose a bucket by sending a header.
 *
 * <p>With the default {@code X-Forwarded-For} header the chain is walked from
 * right to left and the first address outside the trusted ranges is used.
 * Proxies append the peer they saw, so the left end is caller-controlled and is
 * never selected. A deployment whose edge overwrites a single-value header can
 * set {@code nexachat.security.client-ip-header} to that header instead; when
 * it has more than one value the request falls back to the socket peer.
 */
@Component
public class ClientIpResolver {

    public static final String SOCKET_REMOTE_ADDR_ATTRIBUTE = "nexachat.socketRemoteAddr";

    public static final String DEFAULT_CLIENT_IP_HEADER = "X-Forwarded-For";
    public static final String VERCEL_ORIGIN_SECRET_HEADER = "X-NexaChat-Origin-Secret";
    public static final String VERCEL_VISITOR_IP_HEADER = "X-Vercel-Forwarded-For";
    private static final int MIN_ORIGIN_SECRET_BYTES = 32;

    private static final Pattern IPV4_LITERAL = Pattern.compile(
            "(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)"
                    + "(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}");
    private static final Pattern IPV6_LITERAL_CHARS = Pattern.compile("[0-9A-Fa-f:.]+");

    private final List<TrustedNetwork> trustedProxies;
    private final String clientIpHeader;
    private final List<byte[]> vercelOriginSecrets;

    public ClientIpResolver(SecurityProperties securityProperties) {
        this(securityProperties, "");
    }

    /**
     * Vercel same-origin rewrites replace the browser's TCP path, so Cloudflare
     * sees Vercel egress as CF-Connecting-IP. When Vercel adds the configured
     * shared secret to the rewritten request, the visitor address it sets in
     * {@code X-Vercel-Forwarded-For} is authoritative. Client-controlled
     * {@code X-Real-IP}/{@code X-Forwarded-For} values are never trusted for
     * this path. Requests without a matching secret keep the direct-origin
     * behavior.
     */
    @Autowired
    public ClientIpResolver(SecurityProperties securityProperties,
                            @Value("${nexachat.security.vercel-origin-secret:}") String originSecrets) {
        List<TrustedNetwork> matchers = new ArrayList<>();
        for (String entry : securityProperties.trustedProxyCidrs()) {
            TrustedNetwork parsed = TrustedNetwork.parse(entry);
            if (parsed != null) {
                matchers.add(parsed);
            }
        }
        this.trustedProxies = List.copyOf(matchers);
        String configured = securityProperties.clientIpHeader();
        this.clientIpHeader = configured == null || configured.isBlank()
                ? DEFAULT_CLIENT_IP_HEADER
                : configured.strip();
        List<byte[]> secrets = new ArrayList<>();
        if (originSecrets != null) {
            for (String part : originSecrets.split(",")) {
                String value = part.strip();
                if (value.isEmpty()) {
                    continue;
                }
                byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                if (bytes.length < MIN_ORIGIN_SECRET_BYTES) {
                    throw new IllegalStateException(
                            "nexachat.security.vercel-origin-secret must be at least 32 bytes");
                }
                secrets.add(bytes);
            }
        }
        this.vercelOriginSecrets = List.copyOf(secrets);
    }

    /** A shared proxy fallback is useful for throttling but would falsely link unrelated accounts. */
    public String loginClientIp(HttpServletRequest request) {
        InetAddress peer = parseLiteral(socketPeer(request));
        if (peer == null) {
            return null;
        }
        if (isTrusted(peer) && hasValidVercelOriginSecret(request)) {
            return vercelVisitorIp(request);
        }
        return untrustedLiteral(rateLimitClientIp(request));
    }

    /** IP string used as the per-IP rate-limit key for this request. */
    public String rateLimitClientIp(HttpServletRequest request) {
        String peer = socketPeer(request);
        InetAddress peerAddress = parseLiteral(peer);
        if (peerAddress == null || !isTrusted(peerAddress)) {
            return peer;
        }

        if (hasValidVercelOriginSecret(request)) {
            String visitor = vercelVisitorIp(request);
            if (visitor != null) {
                return visitor;
            }
        }

        List<String> values = headerValues(unwrap(request), clientIpHeader);
        if (values.isEmpty()) {
            return peer;
        }
        if (DEFAULT_CLIENT_IP_HEADER.equalsIgnoreCase(clientIpHeader)) {
            return rightMostUntrusted(values, peer);
        }
        String address = singleAddress(values);
        return address != null ? address : peer;
    }

    private boolean hasValidVercelOriginSecret(HttpServletRequest request) {
        if (vercelOriginSecrets.isEmpty()) {
            return false;
        }
        List<String> values = headerValues(unwrap(request), VERCEL_ORIGIN_SECRET_HEADER);
        if (values.size() != 1) {
            return false;
        }
        byte[] presented = values.get(0).getBytes(StandardCharsets.UTF_8);
        boolean matched = false;
        for (byte[] expected : vercelOriginSecrets) {
            matched |= MessageDigest.isEqual(presented, expected);
        }
        return matched;
    }

    /**
     * Visitor address set by Vercel; only used after the origin secret matched.
     * Only the platform-overwritten {@code X-Vercel-Forwarded-For} header is
     * accepted, and only as a single literal outside the trusted proxy ranges.
     * Anything else falls back to the direct-origin shared egress bucket.
     */
    private String vercelVisitorIp(HttpServletRequest request) {
        HttpServletRequest raw = unwrap(request);
        List<String> forwarded = headerValues(raw, VERCEL_VISITOR_IP_HEADER);
        String address = singleAddress(forwarded);
        return address == null ? null : untrustedLiteral(address);
    }

    private String untrustedLiteral(String raw) {
        InetAddress address = parseLiteral(raw);
        if (address == null || isTrusted(address)) {
            return null;
        }
        return address.getHostAddress();
    }

    private boolean isTrusted(InetAddress address) {
        for (TrustedNetwork network : trustedProxies) {
            if (network.contains(address)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Walks the forwarded chain right to left, skipping trusted proxies. A
     * malformed hop fails closed to the socket peer: accepting the entries to
     * its left could select a caller-supplied address.
     */
    private String rightMostUntrusted(List<String> values, String peer) {
        for (int valueIndex = values.size() - 1; valueIndex >= 0; valueIndex--) {
            String[] hops = values.get(valueIndex).split(",", -1);
            for (int hopIndex = hops.length - 1; hopIndex >= 0; hopIndex--) {
                String hop = hops[hopIndex].strip();
                if (hop.isEmpty()) {
                    return peer;
                }
                InetAddress address = parseLiteral(hop);
                if (address == null) {
                    return peer;
                }
                if (!isTrusted(address)) {
                    return address.getHostAddress();
                }
            }
        }
        return peer;
    }

    /** A single-value header (for example {@code CF-Connecting-IP}) must hold exactly one address. */
    private static String singleAddress(List<String> values) {
        if (values.size() != 1) {
            return null;
        }
        String text = values.get(0).strip();
        if (text.indexOf(',') >= 0) {
            return null;
        }
        InetAddress address = parseLiteral(text);
        return address == null ? null : address.getHostAddress();
    }

    private static List<String> headerValues(HttpServletRequest request, String name) {
        List<String> values = new ArrayList<>();
        Enumeration<String> headers = request.getHeaders(name);
        while (headers != null && headers.hasMoreElements()) {
            String value = headers.nextElement();
            if (value != null && !value.isBlank()) {
                values.add(value);
            }
        }
        return values;
    }

    private static String socketPeer(HttpServletRequest request) {
        Object captured = request.getAttribute(SOCKET_REMOTE_ADDR_ATTRIBUTE);
        if (captured instanceof String peer && !peer.isBlank()) {
            return peer;
        }
        return unwrap(request).getRemoteAddr();
    }

    /** The innermost request keeps the socket peer after {@code ForwardedHeaderFilter} wraps it. */
    public static HttpServletRequest unwrap(HttpServletRequest request) {
        HttpServletRequest current = request;
        while (current instanceof HttpServletRequestWrapper wrapper) {
            current = (HttpServletRequest) wrapper.getRequest();
        }
        return current;
    }

    /**
     * Parses an address literal without DNS resolution. Hostnames, ports, zone
     * ids and comma-separated lists are rejected, so a header value can never
     * be turned into a lookup or matched by a name that resolves into a trusted
     * range.
     */
    public static InetAddress parseLiteral(String value) {
        if (value == null) {
            return null;
        }
        String text = value.strip();
        if (text.isEmpty()) {
            return null;
        }
        if (text.length() > 1 && text.charAt(0) == '[' && text.charAt(text.length() - 1) == ']') {
            text = text.substring(1, text.length() - 1);
        }
        if (text.indexOf('%') >= 0) {
            return null;
        }
        if (text.indexOf(':') >= 0) {
            if (!IPV6_LITERAL_CHARS.matcher(text).matches()) {
                return null;
            }
        } else if (!IPV4_LITERAL.matcher(text).matches()) {
            return null;
        }
        try {
            return InetAddress.getByName(text);
        } catch (UnknownHostException ex) {
            return null;
        }
    }

    public static final class TrustedNetwork {

        private final InetAddress network;
        private final int prefixLength;
        private final InetAddress exact;

        private TrustedNetwork(InetAddress network, int prefixLength, InetAddress exact) {
            this.network = network;
            this.prefixLength = prefixLength;
            this.exact = exact;
        }

        public static TrustedNetwork parse(String entry) {
            if (entry == null) {
                return null;
            }
            String trimmed = entry.strip();
            if (trimmed.isEmpty()) {
                return null;
            }
            if (trimmed.contains("/")) {
                String[] parts = trimmed.split("/", 2);
                InetAddress base = parseLiteral(parts[0].strip());
                if (base == null) {
                    return null;
                }
                try {
                    int prefix = Integer.parseInt(parts[1].strip());
                    int maxBits = base.getAddress().length * 8;
                    if (prefix < 0 || prefix > maxBits) {
                        return null;
                    }
                    return new TrustedNetwork(base, prefix, null);
                } catch (NumberFormatException ex) {
                    return null;
                }
            }
            InetAddress single = parseLiteral(trimmed);
            return single == null ? null : new TrustedNetwork(null, 0, single);
        }

        public boolean contains(InetAddress candidate) {
            if (exact != null) {
                return exact.equals(candidate);
            }
            byte[] networkBytes = network.getAddress();
            byte[] candidateBytes = candidate.getAddress();
            if (networkBytes.length != candidateBytes.length) {
                return false;
            }
            int fullBytes = prefixLength / 8;
            int remainingBits = prefixLength % 8;
            for (int i = 0; i < fullBytes; i++) {
                if (networkBytes[i] != candidateBytes[i]) {
                    return false;
                }
            }
            if (remainingBits == 0) {
                return true;
            }
            int mask = 0xFF << (8 - remainingBits);
            return (networkBytes[fullBytes] & mask) == (candidateBytes[fullBytes] & mask);
        }
    }
}
