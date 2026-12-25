package com.nexachat.maps.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import com.nexachat.common.util.BoundedHttpResponse;
import org.springframework.stereotype.Service;
import com.nexachat.maps.config.MapProxyProperties;
/**
 * Read-only proxy over OpenStreetMap raster tiles and the Nominatim geocoder.
 * Fetching is delegated to an {@link Upstream} seam so the byte-cache, PNG
 * sniffing, range validation and the Nominatim min-interval serializer are
 * testable without a live network. Disabled state, bad ranges and upstream
 * failures surface as {@link MapProxyException}.
 */
@Service
public class MapProxyService {

    /** Raw GET against a fixed upstream host; the byte cap bounds the response. */
    public interface Upstream {
        Fetch fetch(String url, long timeoutMs, int maxBytes) throws IOException, InterruptedException;
    }

    public record Fetch(int statusCode, byte[] body) {
    }

    public static final class MapProxyException extends RuntimeException {
        public enum Kind { DISABLED, NOT_FOUND, RATE_LIMITED, UPSTREAM, TIMEOUT, INVALID }
        private final Kind kind;
        public MapProxyException(Kind kind, String message) {
            super(message);
            this.kind = kind;
        }
        public Kind kind() {
            return kind;
        }
    }

    private static final int MAX_ZOOM = 19;
    private static final int MAX_GEO_BYTES = 64 * 1024;
    private static final long NOMINATIM_MIN_INTERVAL_MS = 1000L;
    private static final int MAX_ADDRESS_CHARS = 80;
    private static final int MAX_GEO_ENTRIES = 2000;

    private final MapProxyProperties props;
    private final ObjectMapper objectMapper;
    private final Upstream upstream;
    private final java.util.function.LongSupplier clock;

    private final Map<String, CacheEntry> tileCache = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<String, CacheEntry> geoCache = new LinkedHashMap<>(16, 0.75f, true);
    private long tileCacheBytes;
    private long geoCacheBytes;
    private long nextNominatimSlotMs;

    public MapProxyService(MapProxyProperties props, ObjectMapper objectMapper, MapProxyService.Upstream upstream) {
        this(props, objectMapper, upstream, System::currentTimeMillis);
    }

    public MapProxyService(MapProxyProperties props, ObjectMapper objectMapper, Upstream upstream,
                    java.util.function.LongSupplier clock) {
        this.props = props;
        this.objectMapper = objectMapper;
        this.upstream = upstream;
        this.clock = clock;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public MapProxyService(MapProxyProperties props, ObjectMapper objectMapper) {
        this(props, objectMapper, new HttpClientUpstream(props.userAgent()));
    }

    public static boolean isValidTile(int z, int x, int y) {
        if (z < 0 || z > MAX_ZOOM) {
            return false;
        }
        long max = 1L << z;
        return x >= 0 && x < max && y >= 0 && y < max;
    }

    public static boolean isValidSearchQuery(String query) {
        String q = query == null ? "" : query.trim();
        return !q.isEmpty() && q.length() <= 200;
    }

    public static boolean isValidCoordinate(double lat, double lon) {
        return Double.isFinite(lat) && Math.abs(lat) <= 90
                && Double.isFinite(lon) && Math.abs(lon) <= 180;
    }

    public byte[] fetchTile(int z, int x, int y) {
        requireEnabled();
        if (!isValidTile(z, x, y)) {
            throw new MapProxyException(MapProxyException.Kind.INVALID,
                    z < 0 || z > MAX_ZOOM ? "zoom out of range" : "tile out of range");
        }
        String key = z + "/" + x + "/" + y;
        byte[] hit = cacheGet(tileCache, key);
        if (hit != null) return hit;
        String url = props.tileBaseUrl() + "/" + z + "/" + x + "/" + y + ".png";
        Fetch response = call(url, props.maxTileBytes());
        if (response.statusCode() == 404) throw new MapProxyException(MapProxyException.Kind.NOT_FOUND, "tile not found");
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new MapProxyException(MapProxyException.Kind.UPSTREAM, "tile upstream HTTP " + response.statusCode());
        }
        if (!isPng(response.body())) throw new MapProxyException(MapProxyException.Kind.UPSTREAM, "tile is not a PNG");
        cachePut(tileCache, key, response.body(), true);
        return response.body();
    }

    public List<Map<String, Object>> search(String query, Integer limit) {
        requireEnabled();
        if (!isValidSearchQuery(query)) throw new MapProxyException(MapProxyException.Kind.INVALID, "invalid query");
        String q = query.trim();
        int n = Math.max(1, Math.min(10, limit == null ? 5 : limit));
        String key = "search:" + q.toLowerCase(Locale.ROOT) + ":" + n;
        byte[] hit = cacheGet(geoCache, key);
        if (hit != null) return parseResults(hit);
        String url = props.nominatimBaseUrl() + "/search?q=" + urlEncode(q)
                + "&format=jsonv2&addressdetails=1&limit=" + n;
        byte[] body = nominatim(url);
        List<Map<String, Object>> results = parseResults(body);
        cachePut(geoCache, key, body, false);
        return results;
    }

    public String reverse(double lat, double lon) {
        requireEnabled();
        if (!isValidCoordinate(lat, lon)) {
            throw new MapProxyException(MapProxyException.Kind.INVALID, "coordinate out of range");
        }
        double rLat = round6(lat);
        double rLon = round6(lon);
        String key = "reverse:" + rLat + "," + rLon;
        byte[] hit = cacheGet(geoCache, key);
        if (hit != null) return firstDisplayName(hit);
        String url = props.nominatimBaseUrl() + "/reverse?lat=" + rLat + "&lon=" + rLon + "&format=jsonv2&addressdetails=1";
        byte[] body = nominatim(url);
        cachePut(geoCache, key, body, false);
        return firstDisplayName(body);
    }

    private byte[] nominatim(String url) {
        if (!tryReserveNominatimSlot()) {
            throw new MapProxyException(MapProxyException.Kind.RATE_LIMITED,
                    "Nominatim rate limit reached; retry in 1 second");
        }
        Fetch response = call(url, MAX_GEO_BYTES);
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new MapProxyException(MapProxyException.Kind.UPSTREAM, "geocoder upstream HTTP " + response.statusCode());
        }
        return response.body();
    }

    /**
     * Non-blocking single-flight slot reservation for Nominatim's 1 req/sec policy:
     * never sleeps Tomcat worker threads on contention; returns false so the controller
     * fails fast with 429 Too Many Requests.
     */
    private synchronized boolean tryReserveNominatimSlot() {
        long now = clock.getAsLong();
        if (now < nextNominatimSlotMs) {
            return false;
        }
        nextNominatimSlotMs = now + NOMINATIM_MIN_INTERVAL_MS;
        return true;
    }

    private Fetch call(String url, int maxBytes) {
        try {
            return upstream.fetch(url, 5000, maxBytes);
        } catch (HttpTimeoutException ex) {
            throw new MapProxyException(MapProxyException.Kind.TIMEOUT, "upstream timed out");
        } catch (IOException | InterruptedException ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new MapProxyException(MapProxyException.Kind.UPSTREAM, "upstream request failed");
        }
    }

    private void requireEnabled() {
        if (!props.enabled()) throw new MapProxyException(MapProxyException.Kind.DISABLED, "maps disabled");
    }

    private List<Map<String, Object>> parseResults(byte[] body) {
        try {
            JsonNode root = objectMapper.readTree(body);
            List<Map<String, Object>> out = new ArrayList<>();
            if (root.isArray()) {
                for (JsonNode node : root) out.add(toResult(node));
            }
            return out;
        } catch (IOException ex) {
            throw new MapProxyException(MapProxyException.Kind.UPSTREAM, "unparsable geocoder response");
        }
    }

    private Map<String, Object> toResult(JsonNode node) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", node.path("name").asText(node.path("display_name").asText("")));
        m.put("displayName", truncate(node.path("display_name").asText("")));
        double lat = parseDouble(node.path("lat").asText(""));
        double lon = parseDouble(node.path("lon").asText(""));
        if (Double.isFinite(lat)) m.put("lat", lat);
        if (Double.isFinite(lon)) m.put("lon", lon);
        m.put("address", truncate(composeAddress(node.path("address"))));
        return m;
    }

    private String firstDisplayName(byte[] body) {
        try {
            JsonNode root = objectMapper.readTree(body);
            return truncate(root.path("display_name").asText(""));
        } catch (IOException ex) {
            throw new MapProxyException(MapProxyException.Kind.UPSTREAM, "unparsable geocoder response");
        }
    }

    private static String composeAddress(JsonNode addr) {
        if (addr == null || addr.isMissingNode()) return "";
        for (String key : new String[] {"road", "suburb", "city_district", "city", "town", "village", "county", "state", "country"}) {
            if (addr.hasNonNull(key)) return addr.get(key).asText("");
        }
        return "";
    }

    private byte[] cacheGet(Map<String, CacheEntry> cache, String key) {
        synchronized (this) {
            CacheEntry entry = cache.get(key);
            if (entry == null) return null;
            if (clock.getAsLong() - entry.storedAtMs > TimeUnit.SECONDS.toMillis(props.cacheTtlSeconds())) {
                removeCost(cache, key);
                return null;
            }
            return entry.bytes;
        }
    }

    private void cachePut(Map<String, CacheEntry> cache, String key, byte[] bytes, boolean isTile) {
        if (isTile && bytes.length > props.maxTileBytes()) return; // too large to cache; still returned
        synchronized (this) {
            removeCost(cache, key);
            cache.put(key, new CacheEntry(bytes, clock.getAsLong()));
            if (isTile) {
                tileCacheBytes += bytes.length;
                while (tileCacheBytes > props.maxCacheBytes() && !cache.isEmpty()) {
                    removeCost(cache, cache.keySet().iterator().next());
                }
            } else {
                geoCacheBytes += bytes.length;
                while ((geoCacheBytes > props.maxCacheBytes() || cache.size() > MAX_GEO_ENTRIES) && !cache.isEmpty()) {
                    removeCost(cache, cache.keySet().iterator().next());
                }
            }
        }
    }

    private void removeCost(Map<String, CacheEntry> cache, String key) {
        CacheEntry removed = cache.remove(key);
        if (removed == null) return;
        if (cache == tileCache) tileCacheBytes -= removed.bytes.length;
        else geoCacheBytes -= removed.bytes.length;
    }

    private record CacheEntry(byte[] bytes, long storedAtMs) {
    }

    private static boolean isPng(byte[] body) {
        return body != null && body.length > 8
                && (body[0] & 0xff) == 0x89 && body[1] == 0x50 && body[2] == 0x4E && body[3] == 0x47;
    }

    private static String truncate(String value) {
        if (value == null) return "";
        String s = value.trim();
        return s.length() > MAX_ADDRESS_CHARS ? s.substring(0, MAX_ADDRESS_CHARS) : s;
    }

    private static double parseDouble(String s) {
        try {
            return Double.parseDouble(s);
        } catch (RuntimeException ex) {
            return Double.NaN;
        }
    }

    private static double round6(double value) {
        return Math.round(value * 1_000_000.0) / 1_000_000.0;
    }

    private static String urlEncode(String value) {
        return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    /** Production upstream: bounded GET with a fixed per-request deadline and byte cap. */
    private static final class HttpClientUpstream implements Upstream {
        private final HttpClient client;
        private final String userAgent;

        public HttpClientUpstream(String userAgent) {
            this.userAgent = (userAgent == null || userAgent.isBlank()) ? "NexaChat-Maps/1.0" : userAgent;
            this.client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(3))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .version(HttpClient.Version.HTTP_1_1)
                    .build();
        }

        @Override
        public Fetch fetch(String url, long timeoutMs, int maxBytes) throws IOException, InterruptedException {
            long millis = Math.max(100, timeoutMs);
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofMillis(millis))
                    .header("User-Agent", userAgent)
                    .header("Accept", "*/*")
                    .GET()
                    .build();
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
            BoundedHttpResponse.Response response = BoundedHttpResponse.send(client, request, deadline, maxBytes);
            return new Fetch(response.statusCode(), response.body());
        }
    }
}
