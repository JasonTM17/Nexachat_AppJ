package com.nexachat.feature.notices.di;

import dagger.Binds;
import dagger.Module;
import dagger.Provides;
import dagger.hilt.InstallIn;
import dagger.hilt.components.SingletonComponent;
import javax.inject.Singleton;
import retrofit2.Retrofit;
import com.nexachat.feature.notices.api.NoticesApi;
import com.nexachat.feature.notices.repository.NoticesRepository;
import com.nexachat.feature.notices.repository.RetrofitNoticesRepository;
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
