package com.nexachat.auth.google.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import com.nexachat.auth.google.service.GoogleSignInService;
/**
 * Feature gate for the Google auth surface. Running before controller method
 * validation keeps a disabled deployment indistinguishable from an unmapped
 * route even when the request body is malformed.
 */
@Component
public class GoogleSignInGateInterceptor implements HandlerInterceptor {

    private final ObjectProvider<GoogleSignInService> googleSignInService;

    public GoogleSignInGateInterceptor(ObjectProvider<GoogleSignInService> googleSignInService) {
        this.googleSignInService = googleSignInService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        googleSignInService.getObject().requireEnabled();
        return true;
    }
}
