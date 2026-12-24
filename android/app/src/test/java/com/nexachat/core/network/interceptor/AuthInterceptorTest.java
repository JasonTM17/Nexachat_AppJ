package com.nexachat.core.network.interceptor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.core.common.AppConfig;
import com.nexachat.core.storage.TokenStore;
import com.squareup.moshi.Moshi;
import io.reactivex.rxjava3.core.Maybe;
import java.io.IOException;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import retrofit2.Retrofit;
import retrofit2.converter.moshi.MoshiConverterFactory;
import com.nexachat.core.network.api.AuthApi;
import com.nexachat.core.network.client.SessionBoundRequest;
public final class AuthInterceptorTest {

    @Test
    public void deferredRequestCannotUseCredentialsFromAReplacementSession() throws Exception {
        TokenStore store = mock(TokenStore.class);
        var chain = mock(okhttp3.Interceptor.Chain.class);
        Request oldUpload = new Request.Builder().url(apiUrl("/api/v1/attachments"))
                .tag(SessionBoundRequest.class, new SessionBoundRequest(1L)).build();
        when(chain.request()).thenReturn(oldUpload);
        when(store.readAccessToken()).thenReturn(Maybe.just("replacement-access"));
        when(store.readAccessTokenForSession(1L)).thenReturn(Maybe.empty());

        assertThrows(IOException.class, () -> new AuthInterceptor(store).intercept(chain));

        verify(chain, never()).proceed(any());
    }

    @Test
    public void deferredRequestUsesTheOriginatingSessionCredentials() throws Exception {
        TokenStore store = mock(TokenStore.class);
        var chain = mock(okhttp3.Interceptor.Chain.class);
        Request request = new Request.Builder().url(apiUrl("/api/v1/attachments"))
                .tag(SessionBoundRequest.class, new SessionBoundRequest(4L)).build();
        when(chain.request()).thenReturn(request);
        when(store.readAccessTokenForSession(4L))
                .thenReturn(Maybe.just("matching-access"));

        new AuthInterceptor(store).intercept(chain);

        ArgumentCaptor<Request> authenticated = ArgumentCaptor.forClass(Request.class);
        verify(chain).proceed(authenticated.capture());
        assertEquals("Bearer matching-access",
                authenticated.getValue().header(AuthInterceptor.HEADER_AUTHORIZATION));
        verify(store, never()).readAccessToken();
        verify(store, never()).readTokens();
    }

    @Test
    public void preservesAnExplicitBearerHeaderForAQueuedLogoutRequest() throws Exception {
        TokenStore tokenStore = mock(TokenStore.class);
        AuthInterceptor interceptor = new AuthInterceptor(tokenStore);
        Request request = new Request.Builder()
                .url(apiUrl("/api/v1/users/device-token"))
                .header(AuthInterceptor.HEADER_AUTHORIZATION, "Bearer explicit-fixture")
                .build();
        okhttp3.Interceptor.Chain chain = mock(okhttp3.Interceptor.Chain.class);
        when(chain.request()).thenReturn(request);
        when(chain.proceed(any())).thenReturn(new okhttp3.Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(204)
                .message("No Content")
                .build());

        interceptor.intercept(chain);

        ArgumentCaptor<Request> requestCaptor = ArgumentCaptor.forClass(Request.class);
        verify(chain).proceed(requestCaptor.capture());
        assertEquals("Bearer explicit-fixture",
                requestCaptor.getValue().header(AuthInterceptor.HEADER_AUTHORIZATION));
        verify(tokenStore, never()).readAccessToken();
        verify(tokenStore, never()).readAccessTokenForSession(anyLong());
        verify(tokenStore, never()).readTokens();
    }

    @Test
    public void crossOriginRequestNeverReceivesTheBearerToken() throws Exception {
        HttpUrl apiOrigin = HttpUrl.get("https://api.example.test");
        String[] untrustedUrls = {
                "https://evil.example.test/api/v1/users/me",
                "http://api.example.test/api/v1/users/me",
                "https://api.example.test:8443/api/v1/users/me",
                "https://api.example.test.evil.test/api/v1/users/me",
                "https://user:pass@api.example.test/api/v1/users/me",
                "https://evil.example.test/ws"
        };
        for (String url : untrustedUrls) {
            TokenStore store = mock(TokenStore.class);
            okhttp3.Interceptor.Chain chain = mock(okhttp3.Interceptor.Chain.class);
            Request request = new Request.Builder().url(url).build();
            when(chain.request()).thenReturn(request);

            new AuthInterceptor(store, apiOrigin).intercept(chain);

            ArgumentCaptor<Request> passed = ArgumentCaptor.forClass(Request.class);
            verify(chain).proceed(passed.capture());
            assertNull("off-origin request must stay unauthenticated: " + url,
                    passed.getValue().header(AuthInterceptor.HEADER_AUTHORIZATION));
            verify(store, never()).readAccessToken();
            verify(store, never()).readAccessTokenForSession(anyLong());
            verify(store, never()).readTokens();
        }
    }

    @Test
    public void sameOriginApiMediaAndWebSocketRequestsReceiveTheBearerToken() throws Exception {
        String[] sameOriginPaths = {
                "/api/v1/users/me",
                "/api/v1/files/attachments/a/content",
                "/ws"
        };
        for (String path : sameOriginPaths) {
            TokenStore store = mock(TokenStore.class);
            when(store.readAccessToken())
                    .thenReturn(Maybe.just("access-token"));
            okhttp3.Interceptor.Chain chain = mock(okhttp3.Interceptor.Chain.class);
            Request request = new Request.Builder().url(apiUrl(path)).build();
            when(chain.request()).thenReturn(request);

            new AuthInterceptor(store).intercept(chain);

            ArgumentCaptor<Request> authenticated = ArgumentCaptor.forClass(Request.class);
            verify(chain).proceed(authenticated.capture());
            assertEquals("Bearer access-token",
                    authenticated.getValue().header(AuthInterceptor.HEADER_AUTHORIZATION));
            assertEquals(path, authenticated.getValue().url().encodedPath());
        }
    }

    @Test
    public void publicAuthEndpointOnTheApiOriginStaysUnauthenticated() throws Exception {
        TokenStore store = mock(TokenStore.class);
        okhttp3.Interceptor.Chain chain = mock(okhttp3.Interceptor.Chain.class);
        Request request = new Request.Builder().url(apiUrl("/api/v1/auth/login")).build();
        when(chain.request()).thenReturn(request);

        new AuthInterceptor(store).intercept(chain);

        ArgumentCaptor<Request> passed = ArgumentCaptor.forClass(Request.class);
        verify(chain).proceed(passed.capture());
        assertNull(passed.getValue().header(AuthInterceptor.HEADER_AUTHORIZATION));
        verify(store, never()).readAccessToken();
        verify(store, never()).readTokens();
    }

    @Test
    public void retrofitRelativeApiCallsCarryBearerOnlyForAuthenticatedPaths() throws Exception {
        TokenStore store = mock(TokenStore.class);
        when(store.readAccessToken()).thenReturn(Maybe.just("api-access"));
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            HttpUrl base = server.url("/");
            OkHttpClient client = new OkHttpClient.Builder()
                    .addInterceptor(new AuthInterceptor(store, base))
                    .build();
            AuthApi api = new Retrofit.Builder()
                    .baseUrl(base)
                    .client(client)
                    .addConverterFactory(MoshiConverterFactory.create(new Moshi.Builder().build()))
                    .build()
                    .create(AuthApi.class);

            server.enqueue(new MockResponse().setResponseCode(200)
                    .setBody("{\"nonce\":\"n-1\",\"expiresInSeconds\":300}"));
            api.googleLinkNonce().execute();
            RecordedRequest authenticated = server.takeRequest();
            assertEquals("/api/v1/auth/identities/google/nonce", authenticated.getPath());
            assertEquals("Bearer api-access", authenticated.getHeader("Authorization"));

            server.enqueue(new MockResponse().setResponseCode(200)
                    .setBody("{\"nonce\":\"n-2\",\"expiresInSeconds\":300}"));
            api.googleNonce().execute();
            RecordedRequest publicRequest = server.takeRequest();
            assertEquals("/api/v1/auth/google/nonce", publicRequest.getPath());
            assertNull(publicRequest.getHeader("Authorization"));
        }
    }

    private static String apiUrl(String path) {
        return HttpUrl.get(AppConfig.API_BASE_URL)
                .newBuilder()
                .encodedPath(path)
                .build()
                .toString();
    }
}
