package com.nexachat.core.network.client;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
public final class TokenRefreshRulesTest {

    @Test
    public void suspendedAccountRefreshIsDefinitive() {
        assertTrue(TokenRefreshRules.isDefinitiveRejection(403, "ACCOUNT_SUSPENDED"));
        assertFalse(TokenRefreshRules.isTransientStatus(403, "ACCOUNT_SUSPENDED"));
    }

    @Test
    public void genericForbiddenAndOtherClientErrorsStayNonDefinitive() {
        assertTrue(TokenRefreshRules.isDefinitiveRejection(403, "FORBIDDEN"));
        assertFalse(TokenRefreshRules.isDefinitiveRejection(400, "VALIDATION_ERROR"));
        assertFalse(TokenRefreshRules.isDefinitiveRejection(403, "ACCOUNT_SUSPENDED_OTHER"));
        assertFalse(TokenRefreshRules.isDefinitiveRejection(503, "REFRESH_SERVICE_UNAVAILABLE"));
    }
}
