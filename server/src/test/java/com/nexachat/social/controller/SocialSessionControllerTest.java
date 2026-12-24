package com.nexachat.social.controller;

import com.nexachat.auth.service.AuthService;
import com.nexachat.auth.config.JwtProperties;
import com.nexachat.auth.dto.AuthResponse;
import com.nexachat.auth.dto.EmailRegisterRequest;
import com.nexachat.auth.dto.LoginRequest;
import com.nexachat.auth.dto.LogoutRequest;
import com.nexachat.auth.dto.RefreshRequest;
import com.nexachat.auth.dto.RegisterRequest;
import com.nexachat.auth.google.model.GoogleSignInResult;
import com.nexachat.auth.google.service.GoogleSignInService;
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
import java.util.List;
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
import com.nexachat.social.support.ProtectedSocialCookie;
public class SocialSessionControllerTest {

    private static final JwtProperties JWT_PROPERTIES =
            new JwtProperties("test-secret-012345678901234567890123456", 900, 14);

    private static AuthResponse sampleAuth(String accessToken, String refreshToken, Boolean newAccount) {
        return new AuthResponse(
                new UserResponse(UUID.fromString("11111111-1111-1111-1111-111111111111"),
                        null, "Minh Anh", null, null, false, true),
                accessToken,
                900,
                refreshToken,
                0,
                false,
                newAccount);
    }

    private static SocialSessionController createController(AuthService authService,
                                                            GoogleSignInService googleService) {
        return createController(authService, googleService, false);
    }

    private static SocialSessionController createController(AuthService authService,
                                                            GoogleSignInService googleService,
                                                            boolean protectedIssuance) {
        return new SocialSessionController(authService, googleService, JWT_PROPERTIES, new ProtectedSocialCookie(JWT_PROPERTIES),
                protectedIssuance);
    }

    private static MockHttpServletRequest httpsRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Forwarded-Proto", "https");
        request.addHeader(SocialSessionController.CLIENT_HEADER, SocialSessionController.CLIENT_HEADER_VALUE);
        return request;
    }

    private static MockHttpServletRequest protectedModeRequest() {
        MockHttpServletRequest request = httpsRequest();
        request.addHeader(SocialSessionController.SESSION_MODE_HEADER, SocialSessionController.PROTECTED_MODE_VALUE);
        return request;
    }

    @Test
    public void loginRegisterAndGoogleSetHttpOnlySameSiteStrictCookie() {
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
    public void protectedIssuanceDefaultsToLegacyAndRejectsAnUntrustedOptInWhenEnabled() {
        AuthService authService = mock(AuthService.class);
        GoogleSignInService googleService = mock(GoogleSignInService.class);
        LoginRequest credentials = new LoginRequest("fixture@example.test", "sample-password");
        SocialSessionController enabled = createController(authService, googleService, true);
        MockHttpServletRequest insecure = protectedModeRequest();
        insecure.removeHeader("X-Forwarded-Proto");
        MockHttpServletRequest missingClient = protectedModeRequest();
        missingClient.removeHeader(SocialSessionController.CLIENT_HEADER);

        for (MockHttpServletRequest request : List.of(insecure, missingClient)) {
            assertThatThrownBy(() -> enabled.login(credentials, "UA", request))
                    .isInstanceOfSatisfying(ApiException.class,
                            error -> assertThat(error.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN));
        }
        verifyNoInteractions(authService);

        when(authService.login(credentials, "UA")).thenReturn(sampleAuth("access-default", "legacy-default", null));
        var legacy = createController(authService, googleService).login(credentials, "UA", protectedModeRequest());
        assertThat(legacy.getBody().refreshToken()).isEqualTo("legacy-default");
        assertThat(legacy.getHeaders().get(HttpHeaders.SET_COOKIE)).satisfiesExactly(
                cookie -> assertThat(cookie).startsWith("nexachat_social_rt=legacy-default;"));
    }

    @Test
    public void protectedFreshCredentialsKeepStatusAndAccountPolicyWhileRemovingRefreshJson() {
        AuthService authService = mock(AuthService.class);
        GoogleSignInService googleService = mock(GoogleSignInService.class);
        AuthResponse sample = sampleAuth("access-new", "A".repeat(64), true);
        AuthResponse issued = new AuthResponse(sample.user(), sample.accessToken(), sample.accessTokenExpiresIn(),
                sample.refreshToken(), 7200, true, sample.newAccount());
        when(authService.register(any(), any())).thenReturn(issued);
        when(authService.registerWithEmail(any(), any())).thenReturn(issued);
        when(googleService.signIn(any(), any())).thenReturn(new GoogleSignInResult(issued, true));
        SocialSessionController controller = createController(authService, googleService, true);

        var phone = controller.register(new RegisterRequest("+84912345678", "Fixture", "sample-password"),
                "UA", protectedModeRequest());
        var email = controller.registerWithEmail(new EmailRegisterRequest("Fixture", "fixture@example.test", "123456",
                "sample-password"), "UA", protectedModeRequest());
        var google = controller.googleSignIn(new GoogleSignInRequest("id-token", "nonce"), "UA", protectedModeRequest());
        for (var response : List.of(phone, email, google)) {
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertThat(response.getBody()).isEqualTo(new AuthResponse(issued.user(), issued.accessToken(),
                    issued.accessTokenExpiresIn(), null, 7200, true, true));
            assertThat(response.getHeaders().getFirst(SocialSessionController.LOGOUT_PROOF_HEADER))
                    .matches("[A-Za-z0-9_-]{43}");
            assertThat(response.getHeaders().get(HttpHeaders.SET_COOKIE)).satisfiesExactly(
                    protectedCookie -> assertThat(protectedCookie).startsWith("__Secure-nexachat_social_rt_v2=v1." + "A".repeat(64) + ".")
                            .contains("Secure", "HttpOnly", "SameSite=Strict", "Path=/api/social/v1/session")
                            .doesNotContain("Domain="),
                    expiredLegacy -> assertThat(expiredLegacy).startsWith("nexachat_social_rt=;").contains("Max-Age=0"));
        }
    }

    @Test
    public void protectedRotationSurvivesIssuanceDisableAndPreservesCookiesOnRecoveryFailure() {
        AuthService authService = mock(AuthService.class);
        SocialSessionController controller = createController(authService, mock(GoogleSignInService.class));
        ProtectedSocialCookie codec = new ProtectedSocialCookie(JWT_PROPERTIES);
        String original = "A".repeat(64);
        String successor = "B".repeat(64);
        String proof = codec.newProof();
        MockHttpServletRequest request = httpsRequest();
        request.addHeader(SocialSessionController.LOGOUT_PROOF_HEADER, proof);
        request.setCookies(new Cookie(SocialSessionController.PROTECTED_COOKIE_NAME, codec.encode(original, proof)),
                new Cookie(SocialSessionController.REFRESH_COOKIE_NAME, "legacy-other"));
        when(authService.refresh(eq(new RefreshRequest(original)), eq("UA"), isNull()))
                .thenReturn(sampleAuth("access-updated", successor, null))
                .thenThrow(ApiException.of(ApiErrorCode.REFRESH_SERVICE_UNAVAILABLE, "Try again"));

        var response = new MockHttpServletResponse();
        assertThat(controller.refresh(null, "UA", null, request, response).refreshToken()).isNull();
        assertThat(response.getHeader(SocialSessionController.LOGOUT_PROOF_HEADER)).isEqualTo(proof);
        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).satisfiesExactly(
                protectedCookie -> assertThat(protectedCookie).startsWith("__Secure-nexachat_social_rt_v2=" + codec.encode(successor, proof) + ";"),
                expiredLegacy -> assertThat(expiredLegacy).startsWith("nexachat_social_rt=;").contains("Max-Age=0"));

        var failed = new MockHttpServletResponse();
        assertThatThrownBy(() -> controller.refresh(null, "UA", null, request, failed))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> assertThat(error.getCode()).isEqualTo(ApiErrorCode.REFRESH_SERVICE_UNAVAILABLE));
        assertThat(failed.getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
    }

    @Test
    public void restoreRequiresClientHeaderAndHandlesAbsentValidAndStaleCookies() {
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
    public void refreshRotatesCookieAndClearsOnInvalidToken() {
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
    public void refreshWithClientHeaderAndEmptyBodyUsesCookie() {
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
    public void logoutClearsCookieAndRevokesSession() {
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
