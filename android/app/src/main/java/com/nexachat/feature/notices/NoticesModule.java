package com.nexachat.feature.notices;

import dagger.Binds;
import dagger.Module;
import dagger.Provides;
import dagger.hilt.InstallIn;
import dagger.hilt.components.SingletonComponent;
import javax.inject.Singleton;
import retrofit2.Retrofit;

@Module
@InstallIn(SingletonComponent.class)
public abstract class NoticesModule {
    @Binds
    @Singleton
    public abstract NoticesRepository bindNoticesRepository(RetrofitNoticesRepository repository);

    @Provides
    @Singleton
    public static NoticesApi provideNoticesApi(Retrofit retrofit) {
        return retrofit.create(NoticesApi.class);
    }
}
