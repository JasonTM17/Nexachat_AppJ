package com.nexachat.notification.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import androidx.work.NetworkType;
import androidx.work.PeriodicWorkRequest;
import org.junit.Test;
public final class DeviceTokenWorkSchedulerTest {

    @Test
    public void periodicSyncIsDurableAndRequiresNetwork() {
        PeriodicWorkRequest request = DeviceTokenWorkScheduler.periodicRequest();

        assertEquals(NetworkType.CONNECTED,
                request.getWorkSpec().constraints.getRequiredNetworkType());
        assertTrue(request.getWorkSpec().intervalDuration
                >= DeviceTokenWorkScheduler.PERIODIC_INTERVAL_HOURS * 60L * 60L * 1000L);
    }
}
