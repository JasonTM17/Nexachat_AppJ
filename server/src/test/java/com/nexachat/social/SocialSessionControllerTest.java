package com.nexachat.social;

import com.nexachat.auth.AuthService;
import com.nexachat.auth.JwtProperties;
import com.nexachat.auth.dto.AuthResponse;
import com.nexachat.auth.dto.EmailRegisterRequest;
import com.nexachat.auth.dto.LoginRequest;
import com.nexachat.auth.dto.LogoutRequest;
import com.nexachat.auth.dto.RefreshRequest;
import com.nexachat.auth.dto.RegisterRequest;
import com.nexachat.auth.google.GoogleSignInResult;
import com.nexachat.auth.google.GoogleSignInService;
import com.nexachat.auth.google.dto.GoogleSignInRequest;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.dto.UserResponse;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SocialSessionControllerTest {

    private static AuthResponse sampleAuth(String accessToken, String refreshToken, Boolean newAccount) {
        return new AuthResponse(
                new UserResponse(UUID.fromString("11111111-1111-1111-1111-111111111111"),
                        null, "Minh Anh", null, false, true),
                accessToken,
                900,
                refreshToken,
                0,
                false,
                newAccount);
    }

    private static SocialSessionController createController(AuthService authService,
                                                            GoogleSignInService googleService) {
        JwtProperties jwtProperties = new JwtProperties("test-secret-012345678901234567890123456", 900, 14);
        return new SocialSessionController(authService, googleService, jwtProperties);
    }

    private static MockHttpServletRequest httpsRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Forwarded-Proto", "https");
        request.addHeader(SocialSessionController.CLIENT_HEADER, SocialSessionController.CLIENT_HEADER_VALUE);
        return request;
    }

    @Test
    void loginRegisterAndGoogleSetHttpOnlySameSiteStrictCookie() {
        AuthService authService = mock(AuthService.class);
        GoogleSignInService googleService = mock(GoogleSignInService.class);
        when(authService.login(any(), any())).thenReturn(sampleAuth("acc-1", "rt-login", null));
        when(authService.register(any(), any())).thenReturn(sampleAuth("acc-2", "rt-phone", true));
        when(authService.registerWithEmail(any(), any())).thenReturn(sampleAuth("acc-3", "rt-email", true));
        when(googleService.signIn(any(), any())).thenReturn(
                new GoogleSignInResult(sampleAuth("acc-4", "rt-google", false), false));
        SocialSessionController controller = createController(authService, googleService);

        ResponseEntity<AuthResponse> loginRes = controller.login(
                new LoginRequest("one@example.com", "pw"), "UA", httpsRequest());
        assertThat(loginRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        String loginCookie = loginRes.getHeaders().getFirst(HttpHeaders.SET_COOKIE);
        assertThat(loginCookie)
                .contains("nexachat_social_rt=rt-login")
                .contains("Path=/api/social/v1/session")
                .contains("HttpOnly")
                .contains("Secure")
                .contains("SameSite=Strict")
                .contains("Max-Age=1209600");

        MockHttpServletRequest plainHttp = new MockHttpServletRequest();
        ResponseEntity<AuthResponse> regPhone = controller.register(
                new RegisterRequest("+84912345678", "Minh Anh", "Password!1"), "UA", plainHttp);
        assertThat(regPhone.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(regPhone.getHeaders().getFirst(HttpHeaders.SET_COOKIE))
                .contains("nexachat_social_rt=rt-phone")
                .contains("HttpOnly")
                .contains("SameSite=Strict")
                .doesNotContain("Secure");

        ResponseEntity<AuthResponse> regEmail = controller.registerWithEmail(
                new EmailRegisterRequest("Minh Anh", "one@example.com", "123456", "Password!1"),
                "UA", httpsRequest());
        assertThat(regEmail.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(regEmail.getHeaders().getFirst(HttpHeaders.SET_COOKIE))
                .contains("nexachat_social_rt=rt-email");

        ResponseEntity<AuthResponse> googleRes = controller.googleSignIn(
                new GoogleSignInRequest("id-token", "nonce-1"), "UA", httpsRequest());
        assertThat(googleRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(googleRes.getHeaders().getFirst(HttpHeaders.SET_COOKIE))
                .contains("nexachat_social_rt=rt-google");
    }

    @Test
    void restoreRequiresClientHeaderAndHandlesAbsentValidAndStaleCookies() {
        AuthService authService = mock(AuthService.class);
        GoogleSignInService googleService = mock(GoogleSignInService.class);
        SocialSessionController controller = createController(authService, googleService);

        MockHttpServletRequest missingHeaderReq = new MockHttpServletRequest();
        assertThatThrownBy(() -> controller.restore("UA", null, missingHeaderReq))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.FORBIDDEN);

        ResponseEntity<AuthResponse> noCookieRes = controller.restore("UA", null, httpsRequest());
        assertThat(noCookieRes.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(noCookieRes.getHeaders().getFirst(HttpHeaders.SET_COOKIE)).isNull();
        verifyNoInteractions(authService);

        MockHttpServletRequest validCookieReq = httpsRequest();
        validCookieReq.setCookies(new Cookie(SocialSessionController.REFRESH_COOKIE_NAME, "rt-cookie-1"));
        String key = UUID.randomUUID().toString();
        when(authService.refresh(eq(new RefreshRequest("rt-cookie-1")), eq("UA"), eq(UUID.fromString(key))))
                .thenReturn(sampleAuth("acc-restored", "rt-rotated", null));

        ResponseEntity<AuthResponse> restored = controller.restore("UA", key, validCookieReq);
        assertThat(restored.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(restored.getBody()).isNotNull();
        assertThat(restored.getBody().accessToken()).isEqualTo("acc-restored");
        assertThat(restored.getHeaders().getFirst(HttpHeaders.SET_COOKIE))
                .contains("nexachat_social_rt=rt-rotated")
                .contains("HttpOnly")
                .contains("SameSite=Strict");

        MockHttpServletRequest staleCookieReq = httpsRequest();
        staleCookieReq.setCookies(new Cookie(SocialSessionController.REFRESH_COOKIE_NAME, "rt-stale"));
        when(authService.refresh(eq(new RefreshRequest("rt-stale")), eq("UA"), isNull()))
                .thenThrow(ApiException.of(ApiErrorCode.TOKEN_REUSED, "reused"));

        ResponseEntity<AuthResponse> staleRes = controller.restore("UA", null, staleCookieReq);
        assertThat(staleRes.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(staleRes.getHeaders().getFirst(HttpHeaders.SET_COOKIE))
                .contains("nexachat_social_rt=")
                .contains("Max-Age=0");
    }

    @Test
    void refreshRotatesCookieAndClearsOnInvalidToken() {
        AuthService authService = mock(AuthService.class);
        SocialSessionController controller = createController(authService, mock(GoogleSignInService.class));

        MockHttpServletRequest req = httpsRequest();
        req.setCookies(new Cookie(SocialSessionController.REFRESH_COOKIE_NAME, "rt-cookie-2"));
        MockHttpServletResponse res = new MockHttpServletResponse();
        when(authService.refresh(eq(new RefreshRequest("rt-cookie-2")), eq("UA"), isNull()))
                .thenReturn(sampleAuth("acc-new", "rt-new", null));

        AuthResponse response = controller.refresh(null, "UA", null, req, res);
        assertThat(response.accessToken()).isEqualTo("acc-new");
        assertThat(res.getHeader(HttpHeaders.SET_COOKIE)).contains("nexachat_social_rt=rt-new");

        MockHttpServletResponse failRes = new MockHttpServletResponse();
        when(authService.refresh(eq(new RefreshRequest("rt-bad")), eq("UA"), isNull()))
                .thenThrow(ApiException.of(ApiErrorCode.TOKEN_EXPIRED, "expired"));

        assertThatThrownBy(() -> controller.refresh(new RefreshRequest("rt-bad"), "UA", null, httpsRequest(), failRes))
                .isInstanceOf(ApiException.class);
        assertThat(failRes.getHeader(HttpHeaders.SET_COOKIE)).contains("Max-Age=0");
    }

    @Test
    void refreshWithClientHeaderAndEmptyBodyUsesCookie() {
        AuthService authService = mock(AuthService.class);
        SocialSessionController controller = createController(authService, mock(GoogleSignInService.class));
        MockHttpServletRequest request = httpsRequest();
        request.setCookies(new Cookie(SocialSessionController.REFRESH_COOKIE_NAME, "rt-empty-body"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        when(authService.refresh(eq(new RefreshRequest("rt-empty-body")), eq("UA"), isNull()))
                .thenReturn(sampleAuth("acc-empty-body", "rt-empty-rotated", null));

        AuthResponse refreshed = controller.refresh(null, "UA", null, request, response);

        assertThat(refreshed.accessToken()).isEqualTo("acc-empty-body");
        assertThat(response.getHeader(HttpHeaders.SET_COOKIE)).contains("nexachat_social_rt=rt-empty-rotated");
        verify(authService).refresh(eq(new RefreshRequest("rt-empty-body")), eq("UA"), isNull());
    }

    @Test
    void logoutClearsCookieAndRevokesSession() {
        AuthService authService = mock(AuthService.class);
        SocialSessionController controller = createController(authService, mock(GoogleSignInService.class));
        UUID userId = UUID.fromString("11111111-1111-1111-1111-111111111111");

        MockHttpServletResponse unauthRes = new MockHttpServletResponse();
        assertThatThrownBy(() -> controller.logout(null, new LogoutRequest("rt-x"), httpsRequest(), unauthRes))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.UNAUTHORIZED);
        assertThat(unauthRes.getHeader(HttpHeaders.SET_COOKIE)).isNull();

        MockHttpServletResponse okRes = new MockHttpServletResponse();
        MockHttpServletRequest cookieReq = httpsRequest();
        cookieReq.setCookies(new Cookie(SocialSessionController.REFRESH_COOKIE_NAME, "rt-logout"));
        when(authService.logoutSocialSession(userId, "rt-logout")).thenReturn(true);
        controller.logout(new JwtPrincipal(userId), null, cookieReq, okRes);
        assertThat(okRes.getHeader(HttpHeaders.SET_COOKIE)).contains("Max-Age=0");
        verify(authService).logoutSocialSession(userId, "rt-logout");
    }
}
