package com.nexachat.notification.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.ServiceInfo;
import android.os.Build;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.core.app.NotificationCompat;
import androidx.work.Data;
import androidx.work.ForegroundInfo;
import androidx.work.WorkerParameters;
import androidx.work.rxjava3.RxWorker;
import com.nexachat.R;
import com.nexachat.core.common.AppLocaleManager;
import dagger.hilt.EntryPoint;
import dagger.hilt.InstallIn;
import dagger.hilt.android.EntryPointAccessors;
import dagger.hilt.components.SingletonComponent;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import com.nexachat.notification.policy.NotificationWorkRequest;
/** Durable WorkManager boundary for NEW_MESSAGE and REMINDER occurrences. */
public final class MessageNotificationWorker extends RxWorker {
    @VisibleForTesting
    public static final int NOTIF_ID_PUSH_SYNC = 4799;
    @VisibleForTesting
    public static final String PUSH_SYNC_CHANNEL_ID = "push_sync";

    @EntryPoint
    @InstallIn(SingletonComponent.class)
    public interface WorkerEntryPoint {
        NotificationWorkExecutor notificationWorkExecutor();
    }

    @Nullable private final NotificationWorkExecutor executor;

    public MessageNotificationWorker(
            @NonNull Context appContext, @NonNull WorkerParameters workerParams) {
        this(appContext, workerParams, resolveExecutor(appContext));
    }

    @VisibleForTesting
    public MessageNotificationWorker(
            @NonNull Context appContext,
            @NonNull WorkerParameters workerParams,
            @Nullable NotificationWorkExecutor executor) {
        super(appContext, workerParams);
        this.executor = executor;
    }

    @Nullable
    private static NotificationWorkExecutor resolveExecutor(Context context) {
        try {
            WorkerEntryPoint entryPoint = EntryPointAccessors.fromApplication(
                    context.getApplicationContext(), WorkerEntryPoint.class);
            return entryPoint.notificationWorkExecutor();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    /**
     * Durable alerts are the only closed-app lane once an inline attempt times
     * out or fails, so they keep the same 12-attempt budget as direct message
     * work. Retry outcomes and synchronous/error returns share this cap.
     */
    private static final int MAX_RETRY_ATTEMPTS = 12;

    @NonNull
    @Override
    public Single<Result> createWork() {
        Data data = getInputData();
        NotificationWorkRequest request = NotificationWorkRequest.fromData(data);
        if (request == null) return Single.just(Result.failure());
        if (executor == null) return Single.just(retryOrFail());
        return executor.execute(request)
                .subscribeOn(Schedulers.io())
                .map(outcome -> switch (outcome) {
                    case SUCCESS -> Result.success();
                    case RETRY -> retryOrFail();
                    case FAILURE -> Result.failure();
                })
                .onErrorReturn(ignored -> retryOrFail());
    }

    private Result retryOrFail() {
        return getRunAttemptCount() >= MAX_RETRY_ATTEMPTS ? Result.failure() : Result.retry();
    }

    @NonNull
    @Override
    public Single<ForegroundInfo> getForegroundInfo() {
        return Single.fromCallable(this::createForegroundInfo);
    }

    @VisibleForTesting
    @NonNull
    public ForegroundInfo createForegroundInfo() {
        Context appContext = getApplicationContext();
        Context ctx = AppLocaleManager.wrapContext(appContext);
        if (ctx == null) {
            ctx = appContext;
        }
        ensureSyncChannel(ctx);
        Notification notification = new NotificationCompat.Builder(ctx, PUSH_SYNC_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_chat_bubble_outline)
                .setContentTitle(ctx.getString(R.string.app_name))
                .setContentText(ctx.getString(R.string.push_sync_notification_text))
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setSilent(true)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return new ForegroundInfo(
                    NOTIF_ID_PUSH_SYNC,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        }
        return new ForegroundInfo(NOTIF_ID_PUSH_SYNC, notification);
    }

    private static void ensureSyncChannel(@NonNull Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null || manager.getNotificationChannel(PUSH_SYNC_CHANNEL_ID) != null) return;
        NotificationChannel channel = new NotificationChannel(
                PUSH_SYNC_CHANNEL_ID,
                context.getString(R.string.push_sync_notification_channel),
                NotificationManager.IMPORTANCE_MIN);
        channel.setShowBadge(false);
        channel.enableVibration(false);
        channel.setSound(null, null);
        manager.createNotificationChannel(channel);
    }
}
