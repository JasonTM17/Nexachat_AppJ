package com.nexachat.feature.safety.di;

import dagger.Binds;
import dagger.Module;
import dagger.Provides;
import dagger.hilt.InstallIn;
import dagger.hilt.components.SingletonComponent;
import javax.inject.Singleton;
import retrofit2.Retrofit;
import com.nexachat.feature.safety.api.SafetyApi;
import com.nexachat.feature.safety.repository.RetrofitSafetyRepository;
import com.nexachat.feature.safety.repository.SafetyRepository;
@Module
@InstallIn(SingletonComponent.class)
public abstract class SafetyModule {
    @Binds
    @Singleton
    public abstract SafetyRepository bindSafetyRepository(RetrofitSafetyRepository repository);

    @Provides
    @Singleton
    public static SafetyApi provideSafetyApi(Retrofit retrofit) {
        return retrofit.create(SafetyApi.class);
    }
}
