package com.nexachat.notification.service;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.work.BackoffPolicy;
import androidx.work.Constraints;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.OutOfQuotaPolicy;
import androidx.work.WorkManager;
import com.nexachat.core.config.HardeningFlags;
import dagger.hilt.android.qualifiers.ApplicationContext;
import java.util.concurrent.TimeUnit;
import javax.inject.Inject;
import javax.inject.Singleton;
import com.nexachat.notification.policy.NotificationWorkRequest;
/** Enqueues account/epoch-scoped notification work durably and coalesces duplicate pushes. */
@Singleton
public final class NotificationWorkScheduler {
    private final Context appContext;

    @Inject
    public NotificationWorkScheduler(@ApplicationContext @NonNull Context context) {
        this.appContext = context.getApplicationContext();
    }

    public void enqueue(@NonNull NotificationWorkRequest request) {
        enqueue(WorkManager.getInstance(appContext), request);
    }

    @VisibleForTesting
    public static void enqueue(@NonNull WorkManager manager, @NonNull NotificationWorkRequest request) {
        if (!request.isValid()
                || NotificationWorkRequest.TYPE_SHORTCUT.equals(request.getType())) {
            return;
        }
        OneTimeWorkRequest.Builder builder = new OneTimeWorkRequest.Builder(MessageNotificationWorker.class)
                .setInputData(request.toData())
                .setConstraints(new Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10L, TimeUnit.SECONDS);
        if (HardeningFlags.expeditedPushEnabled()) {
            // Expedited lanes require MessageNotificationWorker.getForegroundInfo()
            // on API 26-30 so WorkManager never throws IllegalStateException.
            builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST);
        }
        OneTimeWorkRequest work = builder.build();
        manager.enqueueUniqueWork(request.uniqueWorkName(), ExistingWorkPolicy.KEEP, work);
    }
}
