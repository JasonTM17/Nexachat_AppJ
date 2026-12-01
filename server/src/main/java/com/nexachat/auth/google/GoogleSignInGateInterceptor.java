package com.nexachat.auth.google;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Feature gate for the Google auth surface. Running before controller method
 * validation keeps a disabled deployment indistinguishable from an unmapped
 * route even when the request body is malformed.
 */
@Component
public class GoogleSignInGateInterceptor implements HandlerInterceptor {

    private final GoogleSignInService googleSignInService;

    public GoogleSignInGateInterceptor(GoogleSignInService googleSignInService) {
        this.googleSignInService = googleSignInService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        googleSignInService.requireEnabled();
        return true;
    }
}
