package com.nexachat.feature.chat.link;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.network.ApiResult;
import com.nexachat.core.network.LinkPreviewApi;
import com.nexachat.core.network.dto.LinkPreviewDto;
import com.nexachat.core.network.dto.LinkPreviewRequest;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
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
        if (host.isEmpty() || "localhost".equals(host) || host.endsWith(".local")) {
            return null;
        }
        return parsed.toString();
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
