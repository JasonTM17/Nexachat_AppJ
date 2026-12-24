package com.nexachat.notification.service;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.work.BackoffPolicy;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import dagger.hilt.android.qualifiers.ApplicationContext;
import java.util.concurrent.TimeUnit;
import javax.inject.Inject;
import javax.inject.Singleton;
import com.nexachat.notification.policy.DeviceTokenDiagnostics;
/** Schedules idempotent device-token reconciliation after login, foreground or token rotation. */
@Singleton
public final class DeviceTokenWorkScheduler {
    public static final String WORK_NAME = "com.nexachat.device-token.sync";
    public static final String PERIODIC_WORK_NAME = "com.nexachat.device-token.periodic";
    static final long PERIODIC_INTERVAL_HOURS = 12L;
    static final long PERIODIC_FLEX_HOURS = 1L;
    private static final long INITIAL_BACKOFF_SECONDS = 30L;

    private final Context appContext;

    @Inject
    public DeviceTokenWorkScheduler(@ApplicationContext @NonNull Context context) {
        this.appContext = context.getApplicationContext();
    }

    public void enqueueSync() {
        Constraints constraints = new Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build();
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(DeviceTokenSyncWorker.class)
                .setConstraints(constraints)
                .setBackoffCriteria(
                        BackoffPolicy.EXPONENTIAL,
                        INITIAL_BACKOFF_SECONDS,
                        TimeUnit.SECONDS)
                .build();
        try {
            WorkManager manager = WorkManager.getInstance(appContext);
            manager.enqueueUniqueWork(
                    WORK_NAME,
                    ExistingWorkPolicy.REPLACE,
                    request);
            // Reconcile periodically as well: a token registration that exhausted its
            // immediate retries (or a server-side eviction) must not silence push while
            // the app stays closed. KEEP preserves an existing periodic schedule.
            manager.enqueueUniquePeriodicWork(
                    PERIODIC_WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    periodicRequest());
        } catch (IllegalStateException unavailable) {
            // Keep token callbacks safe in test and pre-initialization contexts.
            DeviceTokenDiagnostics.warn(DeviceTokenDiagnostics.SCHEDULE_FAILED);
        }
    }

    @VisibleForTesting
    @NonNull
    static PeriodicWorkRequest periodicRequest() {
        Constraints constraints = new Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build();
        return new PeriodicWorkRequest.Builder(
                DeviceTokenSyncWorker.class,
                PERIODIC_INTERVAL_HOURS,
                TimeUnit.HOURS,
                PERIODIC_FLEX_HOURS,
                TimeUnit.HOURS)
                .setConstraints(constraints)
                .setBackoffCriteria(
                        BackoffPolicy.EXPONENTIAL,
                        INITIAL_BACKOFF_SECONDS,
                        TimeUnit.SECONDS)
                .build();
    }
}
