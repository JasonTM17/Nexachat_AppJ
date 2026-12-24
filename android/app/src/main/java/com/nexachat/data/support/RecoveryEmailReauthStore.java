package com.nexachat.data.support;

import androidx.annotation.Nullable;
import javax.inject.Inject;
import javax.inject.Singleton;
/**
 * Process-memory only handoff of the current password between the recovery-email
 * request step and the OTP screen's resend action.
 *
 * <p>The password is deliberately never written to {@code SavedStateHandle}, disk,
 * or logs; process death clears it and the OTP screen then asks the user to go back
 * and re-enter the password before resending.
 */
@Singleton
public final class RecoveryEmailReauthStore {
    @Nullable private volatile String password;

    @Inject
    public RecoveryEmailReauthStore() {
    }

    public void remember(@Nullable String password) {
        this.password = password == null || password.isEmpty() ? null : password;
    }

    @Nullable
    public String currentPassword() {
        return password;
    }

    public void clear() {
        password = null;
    }
}
