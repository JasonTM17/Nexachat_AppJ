package com.nexachat.feature.chat.link;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.common.AppConfig;
import com.nexachat.core.network.client.ApiResult;
import com.nexachat.core.network.api.LinkPreviewApi;
import com.nexachat.core.network.dto.LinkPreviewDto;
import com.nexachat.core.network.dto.LinkPreviewRequest;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.inject.Inject;
import javax.inject.Singleton;
import okhttp3.HttpUrl;
/**
 * Extracts public HTTP(S) URLs from message bodies, deduplicates concurrent OpenGraph
 * fetches, and keeps a bounded in-memory LRU cache across RecyclerView rebinds.
 */
@Singleton
public final class LinkPreviewRepository {

    private static final int MAX_CACHE_ENTRIES = 64;
    private static final int MAX_URL_LENGTH = 2048;
    private static final Pattern HTTP_URL_PATTERN =
            Pattern.compile("(?i)\\bhttps?://[^\\s<>\"'\\]\\[]+");
    private static final Pattern IPV4_LITERAL =
            Pattern.compile("^\\d{1,3}(?:\\.\\d{1,3}){3}$");

    private final LinkPreviewApi api;
    private final Map<String, Optional<LinkPreviewDto>> cache = Collections.synchronizedMap(
            new LinkedHashMap<>(MAX_CACHE_ENTRIES, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Optional<LinkPreviewDto>> eldest) {
                    return size() > MAX_CACHE_ENTRIES;
                }
            });
    private final ConcurrentHashMap<String, Single<Optional<LinkPreviewDto>>> inFlight =
            new ConcurrentHashMap<>();

    @Inject
    public LinkPreviewRepository(@NonNull LinkPreviewApi api) {
        this.api = api;
    }

    /** Returns an already-cached preview immediately without starting network work. */
    @Nullable
    public Optional<LinkPreviewDto> peekCached(@NonNull String normalizedUrl) {
        return cache.get(normalizedUrl);
    }

    /** Fetches and caches an OpenGraph preview for {@code normalizedUrl}, sharing concurrent requests. */
    @NonNull
    public Single<Optional<LinkPreviewDto>> fetchPreview(@NonNull String normalizedUrl) {
        Optional<LinkPreviewDto> cached = cache.get(normalizedUrl);
        if (cached != null) {
            return Single.just(cached);
        }
        return inFlight.computeIfAbsent(normalizedUrl, url ->
                ApiResult.safeApiCall(api.preview(new LinkPreviewRequest(url)))
                        .subscribeOn(Schedulers.io())
                        .map(result -> {
                            if (result instanceof ApiResult.Success<LinkPreviewDto> success
                                    && success.getBody() != null
                                    && success.getBody().hasRenderableContent()) {
                                Optional<LinkPreviewDto> resolved = Optional.of(success.getBody());
                                cache.put(url, resolved);
                                return resolved;
                            }
                            if (result instanceof ApiResult.HttpError<?> http
                                    && http.getStatus() >= 400
                                    && http.getStatus() < 500
                                    && http.getStatus() != 429) {
                                // Negative-cache deterministic 4xx refusals/misses to stop retry storms.
                                cache.put(url, Optional.empty());
                            }
                            return Optional.<LinkPreviewDto>empty();
                        })
                        .onErrorReturnItem(Optional.empty())
                        .doFinally(() -> inFlight.remove(url))
                        .cache());
    }

    /** Extracts the first safe external {@code http(s)://} URL from plaintext message content. */
    @Nullable
    public static String extractFirstHttpUrl(@Nullable String content) {
        if (content == null || content.isBlank()) {
            return null;
        }
        Matcher matcher = HTTP_URL_PATTERN.matcher(content);
        while (matcher.find()) {
            String candidate = trimTrailingPunctuation(matcher.group());
            String normalized = normalizeExternalHttpUrl(candidate);
            if (normalized != null) {
                return normalized;
            }
        }
        return null;
    }

    /** Validates and canonicalizes a URL suitable for remote OpenGraph preview or ACTION_VIEW. */
    @Nullable
    public static String normalizeExternalHttpUrl(@Nullable String raw) {
        if (raw == null || raw.length() > MAX_URL_LENGTH) {
            return null;
        }
        HttpUrl parsed = HttpUrl.parse(raw.trim());
        if (parsed == null) {
            return null;
        }
        String scheme = parsed.scheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return null;
        }
        if (!parsed.username().isEmpty() || !parsed.password().isEmpty()) {
            return null;
        }
        String host = parsed.host().toLowerCase(Locale.ROOT);
        if (host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
            host = host.substring(1, host.length() - 1);
        }
        if (host.isEmpty()
                || "localhost".equals(host)
                || host.endsWith(".localhost")
                || host.endsWith(".local")
                || host.endsWith(".internal")) {
            return null;
        }
        if (isIpLiteral(host) && !isPublicIpLiteral(host)) {
            return null;
        }
        return parsed.toString();
    }

    /**
     * True only when a preview image is served from the configured API origin.
     * Third-party {@code og:image} URLs must never be fetched automatically because
     * that would reveal the viewer's IP address and viewing time (audit M-07).
     */
    public static boolean isTrustedPreviewImageUrl(@Nullable String raw) {
        if (raw == null || raw.length() > MAX_URL_LENGTH) {
            return false;
        }
        HttpUrl parsed = HttpUrl.parse(raw.trim());
        if (parsed == null || !parsed.username().isEmpty() || !parsed.password().isEmpty()) {
            return false;
        }
        String scheme = parsed.scheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return false;
        }
        return AppConfig.isSameOrigin(parsed, HttpUrl.parse(AppConfig.API_BASE_URL));
    }

    private static boolean isIpLiteral(String host) {
        return IPV4_LITERAL.matcher(host).matches() || host.contains(":");
    }

    private static boolean isPublicIpLiteral(String literal) {
        final InetAddress addr;
        try {
            addr = InetAddress.getByName(literal);
        } catch (UnknownHostException ignored) {
            return false;
        }
        if (addr.isAnyLocalAddress()
                || addr.isLoopbackAddress()
                || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress()
                || addr.isMulticastAddress()) {
            return false;
        }
        byte[] b = addr.getAddress();
        if (addr instanceof Inet4Address && b.length == 4) {
            int b0 = b[0] & 0xFF;
            int b1 = b[1] & 0xFF;
            int b2 = b[2] & 0xFF;
            if (b0 == 0 || b0 == 10 || b0 == 127) return false;
            if (b0 == 100 && b1 >= 64 && b1 <= 127) return false;
            if (b0 == 169 && b1 == 254) return false;
            if (b0 == 172 && b1 >= 16 && b1 <= 31) return false;
            if (b0 == 192 && b1 == 0 && (b2 == 0 || b2 == 2)) return false;
            if (b0 == 192 && b1 == 168) return false;
            if (b0 == 198 && (b1 == 18 || b1 == 19)) return false;
            if (b0 == 198 && b1 == 51 && b2 == 100) return false;
            if (b0 == 203 && b1 == 0 && b2 == 113) return false;
            if (b0 >= 224) return false;
            return true;
        }
        if (addr instanceof Inet6Address && b.length == 16) {
            int b0 = b[0] & 0xFF;
            int b1 = b[1] & 0xFF;
            int b2 = b[2] & 0xFF;
            int b3 = b[3] & 0xFF;
            if ((b0 & 0xFE) == 0xFC) return false;
            if (b0 == 0xFE && (b1 & 0xC0) == 0x80) return false;
            if (b0 == 0xFF) return false;
            if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00) return false;
            if (b0 == 0x20 && b1 == 0x02) return false;
            if (b0 == 0x20 && b1 == 0x01 && b2 == 0x0D && b3 == 0xB8) return false;
            if (b0 == 0x00 && b1 == 0x64 && b2 == 0xFF && b3 == 0x9B) return false;
            return true;
        }
        return false;
    }

    private static String trimTrailingPunctuation(String raw) {
        int end = raw.length();
        while (end > 0) {
            char ch = raw.charAt(end - 1);
            if (ch == '.' || ch == ',' || ch == ';' || ch == ':' || ch == '!' || ch == '?'
                    || ch == '"' || ch == '\'') {
                end--;
            } else if (ch == ')' && countChar(raw, '(', end) < countChar(raw, ')', end)) {
                end--;
            } else {
                break;
            }
        }
        return raw.substring(0, end);
    }

    private static int countChar(String text, char needle, int endExclusive) {
        int count = 0;
        for (int i = 0; i < endExclusive; i++) {
            if (text.charAt(i) == needle) {
                count++;
            }
        }
        return count;
    }
}
