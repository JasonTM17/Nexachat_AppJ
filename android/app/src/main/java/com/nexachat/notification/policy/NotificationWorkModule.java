package com.nexachat.notification.policy;

import dagger.Binds;
import dagger.Module;
import dagger.hilt.InstallIn;
import dagger.hilt.components.SingletonComponent;
import javax.inject.Singleton;
@Module
@InstallIn(SingletonComponent.class)
public abstract class NotificationWorkModule {
    @Binds
    @Singleton
    public abstract NotificationOccurrenceLedger bindNotificationOccurrenceLedger(
            NotificationOccurrenceStore store);
}
