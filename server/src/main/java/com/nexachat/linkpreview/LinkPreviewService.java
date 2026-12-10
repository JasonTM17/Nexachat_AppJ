package com.nexachat.linkpreview;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.linkpreview.LinkPreviewModels.PreviewResponse;
import org.springframework.stereotype.Service;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SSRF-hardened OpenGraph metadata fetcher for chat URL preview cards.
 * Validates URI scheme/port, blocks all non-public IP ranges prior to connection,
 * pins the resolved IP into the underlying TCP/TLS socket to eliminate DNS
 * rebinding TOCTOU races, re-validates up to 3 redirect hops manually, and caps
 * downloaded HTML at 512 KiB.
 */
@Service
public class LinkPreviewService {

    interface DnsResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    static final int MAX_HTML_BYTES = 512 * 1024;
    static final int CONNECT_TIMEOUT_MS = 3000;
    static final int READ_TIMEOUT_MS = 3000;
    static final int MAX_REDIRECTS = 3;
    private static final long CACHE_TTL_MS = Duration.ofMinutes(15).toMillis();
    private static final int MAX_CACHE_ENTRIES = 256;

    private static final Pattern META_TAG = Pattern.compile(
            "<meta\\s+((?:[^\"'>]|\"[^\"]*\"|'[^']*')+?)/?>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern ATTR_PAIR = Pattern.compile("([a-zA-Z_:.-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+))");
    private static final Pattern TITLE_TAG = Pattern.compile("<title[^>]*>(.*?)</title>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern CHARSET_PATTERN = Pattern.compile("charset\\s*=\\s*([a-zA-Z0-9._-]+)", Pattern.CASE_INSENSITIVE);

    private record CacheEntry(PreviewResponse value, long expiresAtMs) {
    }

    private final DnsResolver dnsResolver;
    private final boolean allowUnsafeTestEndpoints;
    private final Map<String, CacheEntry> cache = Collections.synchronizedMap(
            new LinkedHashMap<>(MAX_CACHE_ENTRIES, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
                    return size() > MAX_CACHE_ENTRIES;
                }
            });

    public LinkPreviewService() {
        this(InetAddress::getAllByName, false);
    }

    LinkPreviewService(DnsResolver dnsResolver, boolean allowUnsafeTestEndpoints) {
        this.dnsResolver = dnsResolver;
        this.allowUnsafeTestEndpoints = allowUnsafeTestEndpoints;
    }

    public PreviewResponse preview(String rawUrl) {
        URI initial = validateUri(rawUrl);
        String key = initial.toString();
        CacheEntry cached = cache.get(key);
        long now = System.currentTimeMillis();
        if (cached != null && cached.expiresAtMs() > now) {
            return cached.value();
        }
        PreviewResponse fetched = fetchWithRedirects(initial);
        cache.put(key, new CacheEntry(fetched, now + CACHE_TTL_MS));
        return fetched;
    }

    private PreviewResponse fetchWithRedirects(URI current) {
        URI target = current;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            InetAddress pinnedIp = resolveAndValidateAddress(target.getHost());
            try {
                HttpURLConnection conn = openPinnedConnection(target, pinnedIp);
                int status = conn.getResponseCode();
                if (status == HttpURLConnection.HTTP_MOVED_PERM
                        || status == HttpURLConnection.HTTP_MOVED_TEMP
                        || status == HttpURLConnection.HTTP_SEE_OTHER
                        || status == 307 || status == 308) {
                    String location = conn.getHeaderField("Location");
                    conn.disconnect();
                    if (location == null || location.isBlank() || hop == MAX_REDIRECTS) {
                        return fallback(target.toString());
                    }
                    URI next = validateUri(target.resolve(location.trim()).toString());
                    target = next;
                    continue;
                }
                if (status < 200 || status >= 300) {
                    conn.disconnect();
                    return fallback(target.toString());
                }
                String contentType = conn.getContentType();
                if (contentType != null && !contentType.toLowerCase(Locale.ROOT).contains("html")) {
                    conn.disconnect();
                    return new PreviewResponse(target.toString(), target.getHost(), null, target.getHost(), null);
                }
                byte[] htmlBytes = readBounded(conn.getInputStream());
                conn.disconnect();
                String charset = extractCharset(contentType);
                String html = new String(htmlBytes, charset);
                return parseOpenGraph(target, html);
            } catch (IOException error) {
                return fallback(target.toString());
            }
        }
        return fallback(target.toString());
    }

    URI validateUri(String raw) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "URL must not be blank");
        }
        final URI uri;
        try {
            uri = new URI(raw.trim());
        } catch (URISyntaxException error) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Only HTTP and HTTPS URLs are allowed");
        }
        if (uri.getRawUserInfo() != null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "URL must not include credentials");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "URL must specify a valid host");
        }
        int port = uri.getPort();
        if (!allowUnsafeTestEndpoints && port != -1 && port != 80 && port != 443) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Disallowed URL port");
        }
        return uri;
    }

    InetAddress resolveAndValidateAddress(String host) {
        if (host == null || host.isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "URL host cannot be empty");
        }
        String normalized = host.toLowerCase(Locale.ROOT);
        if (!allowUnsafeTestEndpoints && (normalized.equals("localhost")
                || normalized.endsWith(".localhost")
                || normalized.endsWith(".local")
                || normalized.endsWith(".internal"))) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Disallowed private or local host");
        }
        final InetAddress[] addresses;
        try {
            addresses = dnsResolver.resolve(host);
        } catch (UnknownHostException error) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Could not resolve host");
        }
        if (addresses == null || addresses.length == 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Could not resolve host");
        }
        for (InetAddress address : addresses) {
            if (!allowUnsafeTestEndpoints && !isPublicIp(address)) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Disallowed private or reserved IP address");
            }
        }
        return addresses[0];
    }

    static boolean isPublicIp(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = address.getAddress();
        if (address instanceof Inet4Address && bytes.length == 4) {
            int b0 = bytes[0] & 0xFF;
            int b1 = bytes[1] & 0xFF;
            int b2 = bytes[2] & 0xFF;
            if (b0 == 0 || b0 == 10 || b0 == 127) return false;
            if (b0 == 100 && b1 >= 64 && b1 <= 127) return false; // CGNAT 100.64.0.0/10
            if (b0 == 169 && b1 == 254) return false; // link-local & cloud metadata 169.254.0.0/16
            if (b0 == 172 && b1 >= 16 && b1 <= 31) return false;
            if (b0 == 192 && b1 == 0 && (b2 == 0 || b2 == 2)) return false;
            if (b0 == 192 && b1 == 168) return false;
            if (b0 == 198 && (b1 == 18 || b1 == 19)) return false; // benchmark 198.18.0.0/15
            if (b0 == 198 && b1 == 51 && b2 == 100) return false; // TEST-NET-2
            if (b0 == 203 && b1 == 0 && b2 == 113) return false; // TEST-NET-3
            if (b0 >= 224) return false; // multicast/reserved
            return true;
        }
        if (address instanceof Inet6Address && bytes.length == 16) {
            int first = bytes[0] & 0xFF;
            if ((first & 0xFE) == 0xFC) return false; // fc00::/7 Unique Local Address
            if (first == 0xFE && (bytes[1] & 0xC0) == 0x80) return false; // fe80::/10 Link-Local
            if (first == 0xFF) return false; // multicast
            boolean allZeroPrefix = true;
            for (int i = 0; i < 10; i++) {
                if (bytes[i] != 0) {
                    allZeroPrefix = false;
                    break;
                }
            }
            if (allZeroPrefix && ((bytes[10] == (byte) 0xFF && bytes[11] == (byte) 0xFF)
                    || (bytes[10] == 0 && bytes[11] == 0))) {
                byte[] v4 = new byte[] {bytes[12], bytes[13], bytes[14], bytes[15]};
                try {
                    return isPublicIp(InetAddress.getByAddress(v4));
                } catch (UnknownHostException ignored) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    private HttpURLConnection openPinnedConnection(URI target, InetAddress pinnedIp) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) target.toURL().openConnection(Proxy.NO_PROXY);
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent", "NexaChat-LinkPreview/1.0");
        conn.setRequestProperty("Accept", "text/html,application/xhtml+xml");
        if (conn instanceof HttpsURLConnection https) {
            SSLSocketFactory base = https.getSSLSocketFactory();
            https.setSSLSocketFactory(new PinnedIpSslSocketFactory(base, pinnedIp));
        }
        return conn;
    }

    static PreviewResponse parseOpenGraph(URI baseUri, String html) {
        String ogTitle = null;
        String ogDesc = null;
        String ogImage = null;
        String ogSite = null;
        String metaDesc = null;
        Matcher metaMatcher = META_TAG.matcher(html);
        while (metaMatcher.find()) {
            String attrsText = metaMatcher.group(1);
            String key = null;
            String content = null;
            Matcher attrMatcher = ATTR_PAIR.matcher(attrsText);
            while (attrMatcher.find()) {
                String attrName = attrMatcher.group(1).toLowerCase(Locale.ROOT);
                String val = attrMatcher.group(2) != null ? attrMatcher.group(2)
                        : (attrMatcher.group(3) != null ? attrMatcher.group(3) : attrMatcher.group(4));
                if ("property".equals(attrName) || "name".equals(attrName)) {
                    key = val == null ? null : val.toLowerCase(Locale.ROOT).trim();
                } else if ("content".equals(attrName)) {
                    content = val;
                }
            }
            if (key == null || content == null || content.isBlank()) {
                continue;
            }
            switch (key) {
                case "og:title", "twitter:title" -> { if (ogTitle == null) ogTitle = cleanText(content, 160); }
                case "og:description", "twitter:description" -> { if (ogDesc == null) ogDesc = cleanText(content, 280); }
                case "description" -> { if (metaDesc == null) metaDesc = cleanText(content, 280); }
                case "og:image", "twitter:image" -> { if (ogImage == null) ogImage = resolveSafeImage(baseUri, content); }
                case "og:site_name" -> { if (ogSite == null) ogSite = cleanText(content, 80); }
                default -> {}
            }
        }
        if (ogTitle == null) {
            Matcher titleMatcher = TITLE_TAG.matcher(html);
            if (titleMatcher.find()) {
                ogTitle = cleanText(titleMatcher.group(1), 160);
            }
        }
        String finalTitle = ogTitle != null ? ogTitle : baseUri.getHost();
        String finalDesc = ogDesc != null ? ogDesc : metaDesc;
        String finalSite = ogSite != null ? ogSite : baseUri.getHost();
        return new PreviewResponse(baseUri.toString(), finalTitle, finalDesc, finalSite, ogImage);
    }

    private static String resolveSafeImage(URI baseUri, String candidate) {
        try {
            URI resolved = baseUri.resolve(candidate.trim());
            String scheme = resolved.getScheme() == null ? "" : resolved.getScheme().toLowerCase(Locale.ROOT);
            if ((scheme.equals("http") || scheme.equals("https")) && resolved.getHost() != null
                    && resolved.getRawUserInfo() == null) {
                String value = resolved.toString();
                return value.length() <= 2048 ? value : null;
            }
        } catch (IllegalArgumentException ignored) {
            return null;
        }
        return null;
    }

    private static byte[] readBounded(InputStream in) throws IOException {
        if (in == null) return new byte[0];
        try (InputStream stream = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int remaining = MAX_HTML_BYTES;
            int read;
            while (remaining > 0 && (read = stream.read(buf, 0, Math.min(buf.length, remaining))) != -1) {
                out.write(buf, 0, read);
                remaining -= read;
            }
            return out.toByteArray();
        }
    }

    private static String extractCharset(String contentType) {
        if (contentType != null) {
            Matcher m = CHARSET_PATTERN.matcher(contentType);
            if (m.find()) {
                try {
                    return java.nio.charset.Charset.forName(m.group(1).trim()).name();
                } catch (IllegalArgumentException ignored) {
                    return StandardCharsets.UTF_8.name();
                }
            }
        }
        return StandardCharsets.UTF_8.name();
    }

    private static String cleanText(String raw, int maxLen) {
        String unescaped = raw
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
                .replaceAll("<[^>]+>", " ")
                .replaceAll("[\\p{Cntrl}&&[^\r\n\t]]", "")
                .replaceAll("\\s+", " ")
                .strip();
        if (unescaped.isEmpty()) return null;
        return unescaped.length() <= maxLen ? unescaped : unescaped.substring(0, maxLen - 1) + "…";
    }

    private static PreviewResponse fallback(String url) {
        String host = null;
        try {
            host = new URI(url).getHost();
        } catch (URISyntaxException ignored) {
        }
        return new PreviewResponse(url, host != null ? host : url, null, host, null);
    }

    private static final class PinnedIpSslSocketFactory extends SSLSocketFactory {
        private final SSLSocketFactory delegate;
        private final InetAddress pinnedIp;

        PinnedIpSslSocketFactory(SSLSocketFactory delegate, InetAddress pinnedIp) {
            this.delegate = delegate;
            this.pinnedIp = pinnedIp;
        }

        @Override public String[] getDefaultCipherSuites() { return delegate.getDefaultCipherSuites(); }
        @Override public String[] getSupportedCipherSuites() { return delegate.getSupportedCipherSuites(); }

        @Override
        public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            return delegate.createSocket(s, host, port, autoClose);
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            Socket tcp = new Socket(pinnedIp, port);
            return delegate.createSocket(tcp, host, port, true);
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
            Socket tcp = new Socket(pinnedIp, port, localHost, localPort);
            return delegate.createSocket(tcp, host, port, true);
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return delegate.createSocket(pinnedIp, port);
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
            return delegate.createSocket(pinnedIp, port, localAddress, localPort);
        }
    }
}
