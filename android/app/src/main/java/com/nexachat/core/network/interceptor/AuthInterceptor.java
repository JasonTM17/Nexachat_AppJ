package com.nexachat.core.network.interceptor;

import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import com.nexachat.core.common.AppConfig;
import com.nexachat.core.storage.TokenStore;
import java.io.IOException;
import javax.inject.Inject;
import javax.inject.Singleton;
import okhttp3.HttpUrl;
import okhttp3.Interceptor;
import okhttp3.Request;
import okhttp3.Response;
import com.nexachat.core.network.api.AuthApi;
import com.nexachat.core.network.client.SessionBoundRequest;
/**
 * Adds the stored bearer token only to requests on the configured API origin, after skipping
 * public auth paths. Off-origin requests proceed untouched so a future dynamically built URL
 * (media, downloads, remote config) can never receive app credentials. Authenticated requests
 * read the access token through TokenStore's session-epoch-keyed memory cache so repeated calls
 * avoid a DataStore read and AndroidKeyStore decrypt while the encrypted store stays authoritative.
 */
@Singleton
public final class AuthInterceptor implements Interceptor {

    public static final String HEADER_AUTHORIZATION = "Authorization";
    public static final String BEARER_PREFIX = "Bearer ";

    private final TokenStore tokenStore;
    private final HttpUrl apiOrigin;

    @Inject
    public AuthInterceptor(TokenStore tokenStore) {
        this(tokenStore, HttpUrl.get(AppConfig.API_BASE_URL));
    }

    @VisibleForTesting
    public AuthInterceptor(TokenStore tokenStore, @NonNull HttpUrl apiOrigin) {
        this.tokenStore = tokenStore;
        this.apiOrigin = apiOrigin;
    }

    @Override
    public Response intercept(Interceptor.Chain chain) throws IOException {
        Request request = chain.request();
        HttpUrl url = request.url();
        if (!isCredentialOrigin(url) || AuthApi.isPublicAuthPath(url.encodedPath())) {
            return chain.proceed(request);
        }
        SessionBoundRequest bound = request.tag(SessionBoundRequest.class);
        if (bound == null && request.header(HEADER_AUTHORIZATION) != null) {
            return chain.proceed(request);
        }

        final String accessToken;
        try {
            accessToken = (bound == null ? tokenStore.readAccessToken()
                    : tokenStore.readAccessTokenForSession(bound.epoch())).blockingGet();
        } catch (RuntimeException ex) {
            if (ex.getCause() instanceof InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("token read interrupted", interrupted);
            }
            throw ex;
        }
        if (bound != null && accessToken == null) {
            throw new IOException("The originating session is no longer active");
        }
        Request authenticated = accessToken == null
                ? request
                : request.newBuilder()
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + accessToken)
                        .build();
        return chain.proceed(authenticated);
    }

    /**
     * True only for the compiled API origin (same scheme, host and port) without URL user-info.
     * Relative Retrofit paths resolve against the same API base, so they follow this rule too.
     */
    private boolean isCredentialOrigin(@NonNull HttpUrl url) {
        return url.username().isEmpty()
                && url.password().isEmpty()
                && AppConfig.isSameOrigin(url, apiOrigin);
    }
}
