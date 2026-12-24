package com.nexachat.core.network.interceptor;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
public final class AiRequestTimeoutInterceptorTest {

    @Test
    public void summaryAndAskPostsWaitForTheServer() {
        assertTrue(AiRequestTimeoutInterceptor.isAiRequest("POST",
                "/api/v1/conversations/7b0c1f5e-1111-2222-3333-444455556666/summary"));
        assertTrue(AiRequestTimeoutInterceptor.isAiRequest("POST",
                "/api/v1/conversations/7b0c1f5e-1111-2222-3333-444455556666/summary/local"));
        assertTrue(AiRequestTimeoutInterceptor.isAiRequest("POST",
                "/api/v1/conversations/7b0c1f5e-1111-2222-3333-444455556666/ask"));
        assertTrue(AiRequestTimeoutInterceptor.isAiRequest("POST",
                "/api/v1/conversations/7b0c1f5e-1111-2222-3333-444455556666/translate-batch"));
        assertTrue(AiRequestTimeoutInterceptor.isAiRequest("POST",
                "/api/v1/messages/7b0c1f5e-1111-2222-3333-444455556666/translate"));
    }

    @Test
    public void otherCallsKeepTheDefaultTimeout() {
        assertFalse(AiRequestTimeoutInterceptor.isAiRequest("GET",
                "/api/v1/conversations/7b0c1f5e-1111-2222-3333-444455556666/summary"));
        assertFalse(AiRequestTimeoutInterceptor.isAiRequest("POST",
                "/api/v1/conversations/7b0c1f5e-1111-2222-3333-444455556666/messages"));
        assertFalse(AiRequestTimeoutInterceptor.isAiRequest("POST", "/api/v1/auth/login"));
    }
}