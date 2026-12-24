package com.nexachat.notification.service;

import android.content.Context;
import android.os.PowerManager;
import androidx.annotation.NonNull;
import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;
import dagger.hilt.EntryPoint;
import dagger.hilt.InstallIn;
import dagger.hilt.android.EntryPointAccessors;
import dagger.hilt.components.SingletonComponent;
import java.util.concurrent.TimeUnit;
import com.nexachat.notification.policy.DeviceTokenDiagnostics;
/**
 * Firebase Cloud Messaging service handling incoming lightweight push notifications.
 * Processes pointers (&lt;500B), acquires a 15-second partial wake lock to keep the CPU awake,
 * and delegates processing to {@link FcmMessageProcessor}.
 */
public class NexaFirebaseMessagingService extends FirebaseMessagingService {

    private static final String WAKE_LOCK_TAG = "nexachat:fcm_wake_lock";
    private static final long WAKE_LOCK_TIMEOUT_MS = 15_000L;
    private static final long PROCESSING_TIMEOUT_MS = 12_000L;

    @EntryPoint
    @InstallIn(SingletonComponent.class)
    public interface FcmServiceEntryPoint {
        FcmMessageProcessor fcmMessageProcessor();
        DeviceTokenRegistrationManager deviceTokenRegistrationManager();
    }

    @Override
    public void onMessageReceived(@NonNull RemoteMessage remoteMessage) {
        super.onMessageReceived(remoteMessage);
        withWakeLock(() -> {
            FcmMessageProcessor processor = resolveProcessor(this);
            if (processor != null && remoteMessage.getData() != null) {
                processor.processDataPayloadCompletable(remoteMessage.getData())
                        .timeout(PROCESSING_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                        .onErrorComplete()
                        .blockingAwait();
            }
        });
    }

    @Override
    public void onNewToken(@NonNull String token) {
        super.onNewToken(token);
        withWakeLock(() -> {
            try {
                DeviceTokenRegistrationManager manager = resolveRegistrationManager(this);
                if (manager != null) {
                    manager.onNewToken(token)
                            .doOnError(error -> DeviceTokenDiagnostics.warnError(error.getClass()))
                            .timeout(PROCESSING_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                            .onErrorComplete()
                            .blockingAwait();
                } else {
                    DeviceTokenDiagnostics.warn(DeviceTokenDiagnostics.TOKEN_CALLBACK_FAILED);
                }
            } catch (RuntimeException failed) {
                // A token callback must not crash if the app graph is not ready.
                DeviceTokenDiagnostics.warnError(failed.getClass());
            }
        });
    }

    private void withWakeLock(@NonNull Runnable work) {
        PowerManager powerManager = (PowerManager) getSystemService(Context.POWER_SERVICE);
        PowerManager.WakeLock wakeLock = null;
        if (powerManager != null) {
            wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG);
            wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS);
        }
        try {
            work.run();
        } finally {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        }
    }

    private static FcmMessageProcessor resolveProcessor(Context context) {
        try {
            FcmServiceEntryPoint entryPoint = EntryPointAccessors.fromApplication(
                    context.getApplicationContext(), FcmServiceEntryPoint.class);
            return entryPoint.fcmMessageProcessor();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static DeviceTokenRegistrationManager resolveRegistrationManager(Context context) {
        try {
            FcmServiceEntryPoint entryPoint = EntryPointAccessors.fromApplication(
                    context.getApplicationContext(), FcmServiceEntryPoint.class);
            return entryPoint.deviceTokenRegistrationManager();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
