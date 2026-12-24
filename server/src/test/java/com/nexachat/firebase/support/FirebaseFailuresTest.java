package com.nexachat.firebase.support;

import com.nexachat.firebase.client.exception.FirebaseProviderException;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
public class FirebaseFailuresTest {

    @Test
    public void providerExceptionIncludesItsSanitizedMessage() {
        assertThat(FirebaseFailures.describe(
                new FirebaseProviderException("Firebase Realtime Database returned HTTP 400")))
                .isEqualTo("FirebaseProviderException: Firebase Realtime Database returned HTTP 400");
    }

    @Test
    public void otherExceptionsKeepClassNameOnly() {
        assertThat(FirebaseFailures.describe(new IllegalStateException("provider response secret")))
                .isEqualTo("IllegalStateException")
                .doesNotContain("provider response secret");
    }

    @Test
    public void providerExceptionWithoutMessageKeepsClassNameOnly() {
        assertThat(FirebaseFailures.describe(new FirebaseProviderException(null)))
                .isEqualTo("FirebaseProviderException");
    }
}
