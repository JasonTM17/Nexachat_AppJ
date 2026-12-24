package com.nexachat.notification.policy;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import javax.inject.Inject;
import javax.inject.Singleton;
/**
 * Counts visible screens on the main thread. FCM and WorkManager read the latest count
 * without waiting for the delayed process stop event. Starting a service in a cold
 * process never marks the app visible.
 */
@Singleton
public final class NotificationAppVisibility implements Application.ActivityLifecycleCallbacks {
    private volatile int startedActivities;

    @Inject
    public NotificationAppVisibility() { }

    public boolean isVisible() {
        return startedActivities > 0;
    }

    @Override public void onActivityStarted(@NonNull Activity activity) {
        startedActivities++;
    }

    @Override public void onActivityStopped(@NonNull Activity activity) {
        startedActivities--;
    }

    @Override public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle state) { }
    @Override public void onActivityResumed(@NonNull Activity activity) { }
    @Override public void onActivityPaused(@NonNull Activity activity) { }
    @Override public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle state) { }
    @Override public void onActivityDestroyed(@NonNull Activity activity) { }
}
