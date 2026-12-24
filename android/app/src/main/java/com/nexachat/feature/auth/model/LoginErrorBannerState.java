package com.nexachat.feature.auth.model;

import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import com.nexachat.R;
import com.nexachat.core.common.ApiError;
/** Pure login-banner presentation state for form errors and session expiry. */
public final class LoginErrorBannerState {

    private final boolean visible;
    @StringRes private final int messageRes;

    private LoginErrorBannerState(boolean visible, @StringRes int messageRes) {
        this.visible = visible;
        this.messageRes = messageRes;
    }

    public static LoginErrorBannerState resolve(boolean sessionExpired, @Nullable ApiError error) {
        return resolve(sessionExpired, error, false);
    }

    public static LoginErrorBannerState resolve(
            boolean sessionExpired, @Nullable ApiError error, boolean serverStarting) {
        return resolve(sessionExpired, error, serverStarting, false);
    }

    /**
     * Error and loading are mutually exclusive: while the loading overlay owns
     * the screen the banner stays hidden, and the wake message rides on the
     * overlay label instead.
     */
    public static LoginErrorBannerState resolve(
            boolean sessionExpired, @Nullable ApiError error,
            boolean serverStarting, boolean loading) {
        if (loading) {
            return new LoginErrorBannerState(false, 0);
        }
        if (serverStarting) {
            return new LoginErrorBannerState(true, R.string.server_starting);
        }
        if (error != null && !GoogleAuthErrors.isGoogleEmailInUse(error)) {
            return new LoginErrorBannerState(true, ApiErrorText.resource(error));
        }
        return sessionExpired
                ? new LoginErrorBannerState(true, R.string.session_expired_sign_in_again)
                : new LoginErrorBannerState(false, 0);
    }

    public boolean isVisible() {
        return visible;
    }

    @StringRes
    public int getMessageRes() {
        return messageRes;
    }
}
