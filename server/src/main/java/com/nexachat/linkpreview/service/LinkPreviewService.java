package com.nexachat.linkpreview.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.linkpreview.dto.LinkPreviewModels.PreviewResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
/**
 * SSRF-hardened OpenGraph metadata fetcher for chat URL preview cards.
 * Validates URI scheme/port, blocks all non-public IP ranges prior to connection,
 * pins the resolved {@link InetAddress} directly on the underlying TCP/TLS socket
 * for both HTTP and HTTPS to eliminate DNS rebinding TOCTOU races, re-validates
 * up to 3 redirect hops manually, validates {@code og:image} targets, and caps
 * downloaded HTML at 512 KiB.
 */
@Service
public class LinkPreviewService {

    public interface DnsResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    public static final int MAX_HTML_BYTES = 512 * 1024;
    public static final int MAX_HEADER_BYTES = 16 * 1024;
    public static final int MAX_HEADER_LINES = 128;
    public static final int CONNECT_TIMEOUT_MS = 3000;
    public static final int READ_TIMEOUT_MS = 3000;
    public static final int MAX_REDIRECTS = 3;
    /** Hard end-to-end wall-clock budget across connect, handshake, redirects and every body read. */
    public static final int TOTAL_FETCH_TIMEOUT_MS = 8000;
    /** Cumulative byte budget for chunk size/extension/trailer lines of one chunked body. */
    public static final int MAX_CHUNK_HEADER_BYTES = 16 * 1024;
    /** Maximum number of chunks accepted in one chunked body. */
    public static final int MAX_CHUNKS = 256;
    private static final long CACHE_TTL_MS = Duration.ofMinutes(15).toMillis();
    private static final int MAX_CACHE_ENTRIES = 256;

    private static final int MAX_META_TAG_CHARS = 8 * 1024;
    private static final int MAX_TITLE_BODY_CHARS = 16 * 1024;
    private static final Pattern CHARSET_PATTERN = Pattern.compile("charset\\s*=\\s*([a-zA-Z0-9._-]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern IPV4_LITERAL = Pattern.compile("^\\d{1,3}(?:\\.\\d{1,3}){3}$");
    private static final Pattern IPV6_LITERAL = Pattern.compile("^\\[?[0-9a-fA-F:]+(?:%[a-zA-Z0-9._-]+)?\\]?$");

    private record CacheEntry(PreviewResponse value, long expiresAtMs) {
    }

    private record FetchResult(PreviewResponse response, boolean cacheable) {
    }

    private record PinnedHttpResponse(
            int statusCode,
            String contentType,
            String location,
            byte[] body) {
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

    @Autowired
    public LinkPreviewService() {
        this(InetAddress::getAllByName, false);
    }

    public LinkPreviewService(DnsResolver dnsResolver, boolean allowUnsafeTestEndpoints) {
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
        FetchResult fetched = fetchWithRedirects(initial);
        if (fetched.cacheable()) {
            cache.put(key, new CacheEntry(fetched.response(), System.currentTimeMillis() + CACHE_TTL_MS));
        }
        return fetched.response();
    }

    private FetchResult fetchWithRedirects(URI current) {
        URI target = current;
        // One wall-clock deadline spans every redirect hop and every blocking
        // read, so a Slowloris trickle cannot stretch one fetch indefinitely.
        final long deadlineNanos = System.nanoTime() + Duration.ofMillis(TOTAL_FETCH_TIMEOUT_MS).toNanos();
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            InetAddress pinnedIp = resolveAndValidateAddress(target.getHost());
            try {
                PinnedHttpResponse response = fetchPinned(target, pinnedIp, deadlineNanos);
                int status = response.statusCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = response.location();
                    if (location == null || location.isBlank() || hop == MAX_REDIRECTS) {
                        return new FetchResult(fallback(target.toString()), false);
                    }
                    target = validateUri(target.resolve(location.trim()).toString());
                    continue;
                }
                if (status >= 400 && status < 500 && status != 408 && status != 425 && status != 429) {
                    return new FetchResult(fallback(target.toString()), true);
                }
                if (status < 200 || status >= 300) {
                    return new FetchResult(fallback(target.toString()), false);
                }
                String contentType = response.contentType();
                if (contentType != null && !contentType.toLowerCase(Locale.ROOT).contains("html")) {
                    return new FetchResult(
                            new PreviewResponse(target.toString(), target.getHost(), null, target.getHost(), null),
                            true);
                }
                String charset = extractCharset(contentType);
                String html = new String(response.body(), charset);
                PreviewResponse parsed = parseOpenGraph(target, html);
                String safeImage = sanitizeImageWithDns(parsed.imageUrl());
                if (!java.util.Objects.equals(parsed.imageUrl(), safeImage)) {
                    parsed = new PreviewResponse(
                            parsed.url(), parsed.title(), parsed.description(), parsed.siteName(), safeImage);
                }
                return new FetchResult(parsed, true);
            } catch (IOException | IllegalArgumentException error) {
                return new FetchResult(fallback(target.toString()), false);
            }
        }
        return new FetchResult(fallback(target.toString()), false);
    }

    private PinnedHttpResponse fetchPinned(URI target, InetAddress pinnedIp, long deadlineNanos) throws IOException {
        String scheme = target.getScheme().toLowerCase(Locale.ROOT);
        int port = target.getPort() > 0 ? target.getPort() : ("https".equals(scheme) ? 443 : 80);
        String host = unbracketHost(target.getHost());

        Socket tcp = new Socket();
        Socket transport = tcp;
        try {
            tcp.connect(new InetSocketAddress(pinnedIp, port), remainingTimeoutMs(deadlineNanos, CONNECT_TIMEOUT_MS));
            applyDeadline(tcp, deadlineNanos);
            if ("https".equals(scheme)) {
                SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
                SSLSocket ssl = (SSLSocket) factory.createSocket(tcp, host, port, true);
                transport = ssl;
                SSLParameters params = ssl.getSSLParameters();
                params.setEndpointIdentificationAlgorithm("HTTPS");
                if (isDnsHostname(host)) {
                    params.setServerNames(List.of(new SNIHostName(host)));
                }
                params.setApplicationProtocols(new String[] {"http/1.1"});
                ssl.setSSLParameters(params);
                applyDeadline(ssl, deadlineNanos);
                ssl.startHandshake();
                if (deadlineNanos - System.nanoTime() <= 0) {
                    throw new SocketTimeoutException("Total link-preview fetch deadline exceeded");
                }
            }

            String path = target.getRawPath();
            if (path == null || path.isEmpty()) {
                path = "/";
            }
            String requestTarget = target.getRawQuery() != null ? path + "?" + target.getRawQuery() : path;
            String hostHeader = target.getPort() > 0 ? target.getHost() + ":" + target.getPort() : target.getHost();
            String request = "GET " + requestTarget + " HTTP/1.1\r\n"
                    + "Host: " + hostHeader + "\r\n"
                    + "User-Agent: NexaChat-LinkPreview/1.0\r\n"
                    + "Accept: text/html,application/xhtml+xml\r\n"
                    + "Accept-Encoding: identity\r\n"
                    + "Connection: close\r\n\r\n";

            OutputStream out = transport.getOutputStream();
            out.write(request.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();

            BufferedInputStream in = new BufferedInputStream(transport.getInputStream(), 8192);
            return readHttpResponse(in, transport, deadlineNanos);
        } finally {
            try {
                transport.close();
            } catch (IOException ignored) {
                // Closing best-effort
            }
            if (transport != tcp) {
                try {
                    tcp.close();
                } catch (IOException ignored) {
                    // Already closed via autoClose
                }
            }
        }
    }

    private static PinnedHttpResponse readHttpResponse(BufferedInputStream in, Socket transport,
                                                        long deadlineNanos) throws IOException {
        ByteArrayOutputStream headerCounter = new ByteArrayOutputStream();
        String statusLine = readHeaderLine(in, headerCounter, MAX_HEADER_BYTES, transport, deadlineNanos);
        if (statusLine == null || !statusLine.startsWith("HTTP/")) {
            throw new IOException("Malformed HTTP status line");
        }
        String[] parts = statusLine.split(" ", 3);
        if (parts.length < 2) {
            throw new IOException("Missing HTTP status code");
        }
        final int statusCode;
        try {
            statusCode = Integer.parseInt(parts[1].trim());
        } catch (NumberFormatException ex) {
            throw new IOException("Invalid HTTP status code", ex);
        }

        Map<String, String> headers = new HashMap<>();
        boolean sawHeaderTerminator = false;
        for (int i = 0; i < MAX_HEADER_LINES; i++) {
            String line = readHeaderLine(in, headerCounter, MAX_HEADER_BYTES, transport, deadlineNanos);
            if (line == null) {
                break;
            }
            if (line.isEmpty()) {
                sawHeaderTerminator = true;
                break;
            }
            int colon = line.indexOf(':');
            if (colon > 0) {
                String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String val = line.substring(colon + 1).trim();
                headers.put(name, val);
            }
        }
        // More than MAX_HEADER_LINES header lines (or EOF) without the blank
        // terminator must never silently truncate: the trailing "headers"
        // would be fed into the HTML body parser as content.
        if (!sawHeaderTerminator) {
            throw new IOException("Too many HTTP response headers");
        }

        boolean redirect = statusCode == 301 || statusCode == 302 || statusCode == 303
                || statusCode == 307 || statusCode == 308;
        byte[] body;
        if (redirect || statusCode == 204 || statusCode == 304) {
            body = new byte[0];
        } else {
            String transferEncoding = headers.getOrDefault("transfer-encoding", "");
            if (transferEncoding.toLowerCase(Locale.ROOT).contains("chunked")) {
                body = readChunkedBounded(in, transport, deadlineNanos);
            } else {
                long contentLength = parseContentLength(headers.get("content-length"));
                int cap = contentLength >= 0 ? (int) Math.min(contentLength, MAX_HTML_BYTES) : MAX_HTML_BYTES;
                body = readBounded(in, cap, transport, deadlineNanos);
            }
        }
        return new PinnedHttpResponse(
                statusCode,
                headers.get("content-type"),
                headers.get("location"),
                body);
    }

    /**
     * Applies the shared wall-clock deadline before one blocking socket read:
     * throws {@link SocketTimeoutException} once the budget is spent and
     * otherwise shrinks the socket timeout to the remaining time.
     */
    private static int remainingTimeoutMs(long deadlineNanos, int maxMs) throws SocketTimeoutException {
        long remainingNanos = deadlineNanos - System.nanoTime();
        if (remainingNanos <= 0) {
            throw new SocketTimeoutException("Total link-preview fetch deadline exceeded");
        }
        long remainingMs = Math.max(1L, remainingNanos / 1_000_000L);
        return (int) Math.min(maxMs, remainingMs);
    }

    private static void applyDeadline(Socket transport, long deadlineNanos) throws IOException {
        transport.setSoTimeout(remainingTimeoutMs(deadlineNanos, READ_TIMEOUT_MS));
    }

    private static String readHeaderLine(BufferedInputStream in, ByteArrayOutputStream budget, int maxBudget,
                                         Socket transport, long deadlineNanos) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream(128);
        int prev = -1;
        int b;
        while (true) {
            applyDeadline(transport, deadlineNanos);
            b = in.read();
            if (b == -1) {
                break;
            }
            budget.write(b);
            if (budget.size() > maxBudget) {
                throw new IOException("HTTP response headers too large");
            }
            if (b == '\n') {
                byte[] raw = line.toByteArray();
                int len = (prev == '\r' && raw.length > 0) ? raw.length - 1 : raw.length;
                return new String(raw, 0, len, StandardCharsets.ISO_8859_1);
            }
            line.write(b);
            prev = b;
        }
        return line.size() == 0 ? null : line.toString(StandardCharsets.ISO_8859_1);
    }

    private static byte[] readChunkedBounded(BufferedInputStream in, Socket transport, long deadlineNanos)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // Cumulative budget across ALL chunk size/extension/trailer lines of this
        // body — never reset per chunk, so an endless stream of tiny chunk
        // metadata lines is capped too.
        ByteArrayOutputStream chunkMetaBudget = new ByteArrayOutputStream();
        int chunkCount = 0;
        while (out.size() < MAX_HTML_BYTES) {
            if (chunkCount >= MAX_CHUNKS) {
                throw new IOException("Too many HTTP chunks");
            }
            chunkCount++;
            String sizeLine = readHeaderLine(in, chunkMetaBudget, MAX_CHUNK_HEADER_BYTES, transport, deadlineNanos);
            if (sizeLine == null) {
                break;
            }
            int semi = sizeLine.indexOf(';');
            String hex = (semi >= 0 ? sizeLine.substring(0, semi) : sizeLine).trim();
            final int chunkSize;
            try {
                chunkSize = Integer.parseInt(hex, 16);
            } catch (NumberFormatException ex) {
                throw new IOException("Invalid HTTP chunk size", ex);
            }
            if (chunkSize < 0) {
                throw new IOException("Negative HTTP chunk size");
            }
            if (chunkSize == 0) {
                break;
            }
            int remainingInChunk = chunkSize;
            byte[] buf = new byte[Math.min(8192, remainingInChunk)];
            while (remainingInChunk > 0) {
                applyDeadline(transport, deadlineNanos);
                int toRead = Math.min(buf.length, remainingInChunk);
                int read = in.read(buf, 0, toRead);
                if (read == -1) {
                    throw new EOFException("Unexpected EOF in chunked response");
                }
                int spaceLeft = MAX_HTML_BYTES - out.size();
                if (spaceLeft > 0) {
                    out.write(buf, 0, Math.min(read, spaceLeft));
                }
                remainingInChunk -= read;
                if (out.size() >= MAX_HTML_BYTES) {
                    break;
                }
            }
            if (out.size() >= MAX_HTML_BYTES) {
                break;
            }
            applyDeadline(transport, deadlineNanos);
            int cr = in.read();
            applyDeadline(transport, deadlineNanos);
            int lf = in.read();
            if (cr == -1 || lf == -1) {
                break;
            }
        }
        return out.toByteArray();
    }

    private static long parseContentLength(String header) {
        if (header == null || header.isBlank()) {
            return -1L;
        }
        try {
            return Long.parseLong(header.trim());
        } catch (NumberFormatException ignored) {
            return -1L;
        }
    }

    public URI validateUri(String raw) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "URL must not be blank");
        }
        String trimmed = raw.trim();
        if (containsControlChars(trimmed)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid URL characters");
        }
        final URI uri;
        try {
            uri = new URI(trimmed);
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
        if (host == null || host.isBlank() || containsControlChars(host)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "URL must specify a valid host");
        }
        int port = uri.getPort();
        if (!allowUnsafeTestEndpoints && port != -1 && port != 80 && port != 443) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Disallowed URL port");
        }
        return uri;
    }

    public InetAddress resolveAndValidateAddress(String host) {
        if (host == null || host.isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "URL host cannot be empty");
        }
        String unbracketed = unbracketHost(host);
        if (!allowUnsafeTestEndpoints && isDisallowedLocalHostname(unbracketed)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Disallowed private or local host");
        }
        final InetAddress[] addresses;
        try {
            addresses = dnsResolver.resolve(unbracketed);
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

    private String sanitizeImageWithDns(String imageUrl) {
        if (imageUrl == null || imageUrl.isBlank()) {
            return null;
        }
        try {
            URI imgUri = validateUri(imageUrl);
            resolveAndValidateAddress(imgUri.getHost());
            return imgUri.toString();
        } catch (ApiException rejected) {
            return null;
        }
    }

    public static boolean isPublicIp(InetAddress address) {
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
            int b0 = bytes[0] & 0xFF;
            int b1 = bytes[1] & 0xFF;
            int b2 = bytes[2] & 0xFF;
            int b3 = bytes[3] & 0xFF;
            if ((b0 & 0xFE) == 0xFC) return false; // fc00::/7 Unique Local Address
            if (b0 == 0xFE && (b1 & 0xC0) == 0x80) return false; // fe80::/10 Link-Local
            if (b0 == 0xFF) return false; // multicast
            // Teredo (2001:0000::/32) & 6to4 (2002::/16) tunneling
            if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00) return false;
            if (b0 == 0x20 && b1 == 0x02) return false;
            // Documentation 2001:db8::/32
            if (b0 == 0x20 && b1 == 0x01 && b2 == 0x0D && b3 == 0xB8) return false;
            // Discard-Only 100::/64
            if (b0 == 0x01 && b1 == 0 && b2 == 0 && b3 == 0
                    && bytes[4] == 0 && bytes[5] == 0 && bytes[6] == 0 && bytes[7] == 0) {
                return false;
            }
            // NAT64 64:ff9b::/96 and local-use 64:ff9b:1::/48
            if (b0 == 0x00 && b1 == 0x64 && b2 == 0xFF && b3 == 0x9B) {
                return false;
            }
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

    public static PreviewResponse parseOpenGraph(URI baseUri, String html) {
        String ogTitle = null;
        String ogDesc = null;
        String ogImage = null;
        String ogSite = null;
        String metaDesc = null;
        if (html != null && !html.isEmpty()) {
            int len = html.length();
            int pos = 0;
            while (pos < len) {
                int idx = indexOfAsciiIgnoreCase(html, "<meta", pos);
                if (idx < 0) {
                    break;
                }
                int afterName = idx + 5;
                if (afterName >= len || !isAsciiWhitespace(html.charAt(afterName))) {
                    pos = afterName;
                    continue;
                }
                int attrStart = afterName + 1;
                while (attrStart < len && isAsciiWhitespace(html.charAt(attrStart))) {
                    attrStart++;
                }
                int cursor = attrStart;
                char quote = 0;
                int limit = Math.min(len, attrStart + MAX_META_TAG_CHARS);
                boolean closed = false;
                boolean hitLt = false;
                while (cursor < limit) {
                    char ch = html.charAt(cursor);
                    if (quote != 0) {
                        if (ch == quote) {
                            quote = 0;
                        }
                    } else if (ch == '"' || ch == '\'') {
                        quote = ch;
                    } else if (ch == '<') {
                        hitLt = true;
                        break;
                    } else if (ch == '>') {
                        closed = true;
                        break;
                    }
                    cursor++;
                }
                if (hitLt) {
                    pos = cursor;
                    continue;
                }
                if (!closed) {
                    pos = Math.max(cursor, afterName);
                    continue;
                }
                int attrEnd = cursor;
                if (attrEnd > attrStart && html.charAt(attrEnd - 1) == '/') {
                    attrEnd--;
                }
                if (attrEnd > attrStart) {
                    String attrsText = html.substring(attrStart, attrEnd);
                    MetaAttributes attrs = parseMetaAttributes(attrsText);
                    String key = attrs.key();
                    String content = attrs.content();
                    if (key != null && content != null && !content.isBlank()) {
                        switch (key) {
                            case "og:title", "twitter:title" -> {
                                if (ogTitle == null) ogTitle = cleanText(content, 240);
                            }
                            case "og:description", "twitter:description" -> {
                                if (ogDesc == null) ogDesc = cleanText(content, 400);
                            }
                            case "description" -> {
                                if (metaDesc == null) metaDesc = cleanText(content, 400);
                            }
                            case "og:image", "twitter:image" -> {
                                if (ogImage == null) ogImage = resolveSafeImage(baseUri, content);
                            }
                            case "og:site_name" -> {
                                if (ogSite == null) ogSite = cleanText(content, 120);
                            }
                            default -> { }
                        }
                    }
                }
                pos = cursor + 1;
            }
            if (ogTitle == null) {
                int searchFrom = 0;
                while (searchFrom < len) {
                    int titleStart = indexOfAsciiIgnoreCase(html, "<title", searchFrom);
                    if (titleStart < 0) {
                        break;
                    }
                    int afterTag = titleStart + 6;
                    if (afterTag >= len) {
                        break;
                    }
                    char next = html.charAt(afterTag);
                    if (next != '>' && !isAsciiWhitespace(next)) {
                        searchFrom = afterTag;
                        continue;
                    }
                    int openEnd = html.indexOf('>', afterTag);
                    if (openEnd < 0) {
                        break;
                    }
                    int closeStart = indexOfAsciiIgnoreCase(html, "</title>", openEnd + 1);
                    if (closeStart > openEnd) {
                        // The rendered title is capped at 240 characters; never feed an
                        // unbounded body into the text cleanup pass.
                        int bodyEnd = Math.min(closeStart, openEnd + 1 + MAX_TITLE_BODY_CHARS);
                        ogTitle = cleanText(html.substring(openEnd + 1, bodyEnd), 240);
                    }
                    break;
                }
            }
        }
        String host = baseUri.getHost();
        return new PreviewResponse(
                baseUri.toString(),
                ogTitle != null ? ogTitle : host,
                ogDesc != null ? ogDesc : metaDesc,
                ogSite != null ? ogSite : host,
                ogImage);
    }

    private record MetaAttributes(String key, String content) {
    }

    /**
     * Linear attribute scanner for one {@code <meta>} tag. The previous regex
     * matcher was quadratic on malformed attribute text; this single pass never
     * backtracks.
     */
    private static MetaAttributes parseMetaAttributes(String attrsText) {
        String key = null;
        String content = null;
        int i = 0;
        int n = attrsText.length();
        while (i < n) {
            while (i < n && isAsciiWhitespace(attrsText.charAt(i))) {
                i++;
            }
            if (i >= n) {
                break;
            }
            int nameStart = i;
            while (i < n && isAttrNameChar(attrsText.charAt(i))) {
                i++;
            }
            if (i == nameStart) {
                i++;
                continue;
            }
            String name = attrsText.substring(nameStart, i).toLowerCase(Locale.ROOT);
            while (i < n && isAsciiWhitespace(attrsText.charAt(i))) {
                i++;
            }
            if (i >= n || attrsText.charAt(i) != '=') {
                continue;
            }
            i++;
            while (i < n && isAsciiWhitespace(attrsText.charAt(i))) {
                i++;
            }
            if (i >= n) {
                break;
            }
            String value;
            char quote = attrsText.charAt(i);
            if (quote == '"' || quote == '\'') {
                int start = ++i;
                int close = attrsText.indexOf(quote, start);
                if (close < 0) {
                    value = attrsText.substring(start);
                    i = n;
                } else {
                    value = attrsText.substring(start, close);
                    i = close + 1;
                }
            } else {
                int start = i;
                while (i < n && !isAsciiWhitespace(attrsText.charAt(i))
                        && attrsText.charAt(i) != '"' && attrsText.charAt(i) != '\''
                        && attrsText.charAt(i) != '>' && attrsText.charAt(i) != '<') {
                    i++;
                }
                value = attrsText.substring(start, i);
            }
            if ("property".equals(name) || "name".equals(name)) {
                key = value.toLowerCase(Locale.ROOT).trim();
            } else if ("content".equals(name)) {
                content = value;
            }
        }
        return new MetaAttributes(key, content);
    }

    private static boolean isAttrNameChar(char ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')
                || ch == '_' || ch == ':' || ch == '.' || ch == '-';
    }

    /** ASCII case-insensitive search that keeps indices aligned with the original string. */
    private static int indexOfAsciiIgnoreCase(String haystack, String needle, int from) {
        int start = Math.max(0, from);
        int max = haystack.length() - needle.length();
        for (int i = start; i <= max; i++) {
            if (haystack.regionMatches(true, i, needle, 0, needle.length())) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isAsciiWhitespace(char ch) {
        return ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n' || ch == '\f';
    }

    private static String resolveSafeImage(URI baseUri, String candidate) {
        try {
            URI resolved = baseUri.resolve(candidate.trim());
            String scheme = resolved.getScheme() == null ? "" : resolved.getScheme().toLowerCase(Locale.ROOT);
            if ((!scheme.equals("http") && !scheme.equals("https"))
                    || resolved.getHost() == null
                    || resolved.getRawUserInfo() != null) {
                return null;
            }
            String raw = resolved.toString();
            if (raw.length() > 2048 || containsControlChars(raw)) {
                return null;
            }
            int port = resolved.getPort();
            if (port != -1 && port != 80 && port != 443) {
                return null;
            }
            String host = unbracketHost(resolved.getHost());
            if (isDisallowedLocalHostname(host)) {
                return null;
            }
            if (isIpLiteral(host)) {
                try {
                    if (!isPublicIp(InetAddress.getByName(host))) {
                        return null;
                    }
                } catch (UnknownHostException ignored) {
                    return null;
                }
            }
            return raw;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static boolean isDisallowedLocalHostname(String unbracketedHost) {
        String normalized = unbracketedHost.toLowerCase(Locale.ROOT);
        return normalized.equals("localhost")
                || normalized.endsWith(".localhost")
                || normalized.endsWith(".local")
                || normalized.endsWith(".internal");
    }

    private static boolean isIpLiteral(String host) {
        return IPV4_LITERAL.matcher(host).matches() || host.contains(":");
    }

    private static boolean isDnsHostname(String host) {
        return !isIpLiteral(host) && !IPV6_LITERAL.matcher(host).matches();
    }

    private static String unbracketHost(String host) {
        if (host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }

    private static boolean containsControlChars(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                return true;
            }
        }
        return false;
    }

    private static byte[] readBounded(InputStream in, int maxBytes, Socket transport, long deadlineNanos)
            throws IOException {
        if (in == null || maxBytes <= 0) return new byte[0];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int remaining = maxBytes;
        int read;
        while (remaining > 0) {
            applyDeadline(transport, deadlineNanos);
            read = in.read(buf, 0, Math.min(buf.length, remaining));
            if (read == -1) {
                break;
            }
            out.write(buf, 0, read);
            remaining -= read;
        }
        return out.toByteArray();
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
        String unescaped = stripTags(raw
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'"))
                .replaceAll("[\\p{Cntrl}&&[^\r\n\t]]", "")
                .replaceAll("\\s+", " ")
                .strip();
        if (unescaped.isEmpty()) return null;
        return unescaped.length() <= maxLen ? unescaped : unescaped.substring(0, maxLen - 1) + "…";
    }

    /** Removes HTML-like tags in one linear pass; no regex backtracking. */
    private static String stripTags(String raw) {
        int n = raw.length();
        StringBuilder out = new StringBuilder(n);
        int i = 0;
        while (i < n) {
            char ch = raw.charAt(i);
            if (ch == '<') {
                int end = raw.indexOf('>', i + 1);
                if (end < 0) {
                    out.append(raw, i, n);
                    break;
                }
                out.append(' ');
                i = end + 1;
            } else {
                out.append(ch);
                i++;
            }
        }
        return out.toString();
    }

    private static PreviewResponse fallback(String url) {
        String host = null;
        try {
            host = new URI(url).getHost();
        } catch (URISyntaxException ignored) {
        }
        return new PreviewResponse(url, host != null ? host : url, null, host, null);
    }
}
