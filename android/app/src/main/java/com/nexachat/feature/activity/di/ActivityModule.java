package com.nexachat.feature.activity.di;

import dagger.Module;
import dagger.Provides;
import dagger.hilt.InstallIn;
import dagger.hilt.components.SingletonComponent;
import javax.inject.Singleton;
import retrofit2.Retrofit;
import com.nexachat.feature.activity.api.ActivityApi;
@Module
@InstallIn(SingletonComponent.class)
public final class ActivityModule {

    private ActivityModule() {
    }

    @Provides
    @Singleton
    public static ActivityApi provideActivityApi(Retrofit retrofit) {
        return retrofit.create(ActivityApi.class);
    }
}
