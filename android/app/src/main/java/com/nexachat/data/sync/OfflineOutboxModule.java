package com.nexachat.data.sync;

import dagger.Binds;
import dagger.Module;
import dagger.hilt.InstallIn;
import dagger.hilt.components.SingletonComponent;
import javax.inject.Singleton;
import com.nexachat.data.support.OfflineActionApi;
import com.nexachat.data.support.RetrofitOfflineActionApi;
@Module
@InstallIn(SingletonComponent.class)
public abstract class OfflineOutboxModule {
    @Binds
    @Singleton
    public abstract OfflineActionApi bindOfflineActionApi(RetrofitOfflineActionApi implementation);
}
