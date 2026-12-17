package com.nexachat.core.network.dto;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.squareup.moshi.Moshi;
import org.junit.Test;

public final class SetRecoveryEmailRequestTest {
    private final Moshi moshi = new Moshi.Builder().build();

    @Test
    public void serializesEmailAndCurrentPassword() throws Exception {
        String json = moshi.adapter(SetRecoveryEmailRequest.class)
                .toJson(new SetRecoveryEmailRequest("user@example.com", "current-secret"));

        assertTrue(json.contains("\"email\":\"user@example.com\""));
        assertTrue(json.contains("\"password\":\"current-secret\""));
    }

    @Test
    public void omitsPasswordWhenNull() throws Exception {
        String json = moshi.adapter(SetRecoveryEmailRequest.class)
                .toJson(new SetRecoveryEmailRequest("user@example.com", null));

        assertTrue(json.contains("\"email\":\"user@example.com\""));
        assertFalse(json.contains("password"));
    }
}
