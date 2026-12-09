package com.nexachat.core.media;

import androidx.annotation.NonNull;
import com.nexachat.core.common.AppConfig;
import java.io.IOException;
import okhttp3.HttpUrl;
import okhttp3.Interceptor;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Keeps the media HTTP client out of the business of caching, while letting Glide's own
 * disk cache do its job.
 *
 * <p>Two kinds of traffic go through this client:
 *
 * <ul>
 *   <li>media reads — attachment content, avatars and feed images — fetched by
 *       {@link AuthenticatedOkHttpModelLoader} as an {@code InputStream} that Glide
 *       writes to its bounded internal disk cache ({@code MediaCacheConfig
 *       .GLIDE_DISK_CACHE_BYTES}, 1 GiB). These must not be forced {@code no-store}:
 *       the header is redundant at the HTTP layer (there is no OkHttp {@code Cache})
 *       and, if a cache were reintroduced, would only defeat the Glide path.
 *   <li>everything else, which keeps {@code Cache-Control: no-store} as the guard that
 *       no response body — audit F-02 — is ever persisted by OkHttp.
 * </ul>
 */
public final class MediaCacheRequestInterceptor implements Interceptor {

    /** Path fragments of the media read endpoints served to Glide. */
    private static final String[] MEDIA_PATH_MARKERS = {
            "/attachments/",
            "/avatar",
            "/avatars/",
            "/feed/",
            "/media/",
    };

    @NonNull
    @Override
    public Response intercept(@NonNull Chain chain) throws IOException {
        Request request = chain.request();
        if (isMediaRead(request)) {
            return chain.proceed(request);
        }
        return chain.proceed(request.newBuilder()
                .header("Cache-Control", "no-store")
                .build());
    }

    /**
     * True for a same-origin GET of one of the media read endpoints. Off-origin requests
     * and anything that is not a GET keep {@code no-store}: the bearer token only rides
     * on API-origin calls, and a request body is never a cacheable media read.
     */
    static boolean isMediaRead(@NonNull Request request) {
        if (!"GET".equals(request.method())) {
            return false;
        }
        HttpUrl url = request.url();
        if (!AppConfig.isSameOrigin(url, HttpUrl.parse(AppConfig.API_BASE_URL))) {
            return false;
        }
        String path = url.encodedPath();
        for (String marker : MEDIA_PATH_MARKERS) {
            if (path.contains(marker)) {
                return true;
            }
        }
        return false;
    }
}
