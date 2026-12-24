package com.nexachat.auth;

import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
/**
 * B-L2: the social Google session endpoint {@code POST /api/social/v1/session/google}
 * is registered on the {@code GoogleSignInGateInterceptor}, so while Google
 * sign-in is disabled it answers 404 NOT_FOUND exactly like the
 * {@code /api/v1/auth/google} family — indistinguishable from an unmapped route.
 */
public class SocialSessionGoogleGateIT extends SecurityITBase {

    @Test
    public void socialGoogleSessionAnswers404WhileGoogleSignInIsDisabled() throws Exception {
        postJson("/api/social/v1/session/google",
                Map.of("idToken", "irrelevant", "nonce", "irrelevant"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"));

        postJson("/api/social/v1/session/google", Map.of())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
    }
}
