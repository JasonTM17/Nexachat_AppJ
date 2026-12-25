package com.nexachat.notification.policy;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import dagger.hilt.android.qualifiers.ApplicationContext;
import javax.inject.Inject;
import javax.inject.Singleton;
/**
 * Fetches the current FCM token only when the default Firebase app is configured.
 * Failures propagate so the caller can retry through the device-token WorkManager job.
 */
@Singleton
public final class FirebaseTokenProvider {

    /** Seam so JVM tests can exercise the configured/absent paths without Play Services. */
    @FunctionalInterface
    public interface FirebaseConfigProbe {
        boolean isDefaultAppConfigured();
    }

    /** Seam so JVM tests can supply a token or a failure without the Firebase runtime. */
    @FunctionalInterface
    public interface TokenSource {
        @Nullable
        String fetchToken() throws Exception;
    }

    /** Seam so JVM tests can model devices without Google Play Services. */
    @FunctionalInterface
    public interface PlayServicesProbe {
        boolean isAvailable();
    }

    private final FirebaseConfigProbe configProbe;
    private final TokenSource tokenSource;
    private final PlayServicesProbe playServicesProbe;

    @Inject
    public FirebaseTokenProvider(@ApplicationContext @NonNull Context context) {
        this(() -> FirebaseConfigDetector.isDefaultAppConfigured(context),
                new FirebaseTokenSource(), () -> PlayServicesAvailability.isAvailable(context));
    }

    @VisibleForTesting
    public FirebaseTokenProvider(
            @NonNull FirebaseConfigProbe configProbe,
            @NonNull TokenSource tokenSource) {
        this(configProbe, tokenSource, () -> true);
    }

    @VisibleForTesting
    public FirebaseTokenProvider(
            @NonNull FirebaseConfigProbe configProbe,
            @NonNull TokenSource tokenSource,
            @NonNull PlayServicesProbe playServicesProbe) {
        this.configProbe = configProbe;
        this.tokenSource = tokenSource;
        this.playServicesProbe = playServicesProbe;
    }

    /** True only when a default Firebase app is initialized, so a token fetch is safe to attempt. */
    public boolean isConfigured() {
        return configProbe.isDefaultAppConfigured();
    }

    /** False on de-Googled/Huawei devices even when google-services resources exist. */
    public boolean isPlayServicesAvailable() {
        return playServicesProbe.isAvailable();
    }

    /**
     * Resolves Google Play Services availability without a hard compile-time
     * dependency. Missing runtime classes mean the device cannot use FCM.
     */
    private static final class PlayServicesAvailability {
        private PlayServicesAvailability() { }

        static boolean isAvailable(@NonNull Context context) {
            try {
                Class<?> availability = Class.forName(
                        "com.google.android.gms.common.GoogleApiAvailability");
                Object instance = availability.getMethod("getInstance").invoke(null);
                int status = (Integer) availability
                        .getMethod("isGooglePlayServicesAvailable", Context.class)
                        .invoke(instance, context.getApplicationContext());
                int success = Class.forName("com.google.android.gms.common.ConnectionResult")
                        .getField("SUCCESS").getInt(null);
                return status == success;
            } catch (Throwable unavailable) {
                return false;
            }
        }
    }

    /** Returns null when this build has no Firebase options; retrieval failures propagate for retry. */
    @Nullable
    public String getTokenIfConfigured() throws Exception {
        if (!isConfigured()) {
            return null;
        }
        String token = tokenSource.fetchToken();
        return token == null || token.isBlank() ? null : token;
    }
}
