package com.nexachat.feature.chat.live;

import androidx.annotation.NonNull;
import dagger.Module;
import dagger.Provides;
import dagger.hilt.InstallIn;
import dagger.hilt.components.SingletonComponent;
import javax.inject.Singleton;
import retrofit2.Retrofit;

/** Hilt bindings for ephemeral live-location sharing. */
@Module
@InstallIn(SingletonComponent.class)
public final class LiveLocationModule {

    private LiveLocationModule() { }

    @Provides
    @Singleton
    public static LiveLocationApi provideLiveLocationApi(@NonNull Retrofit retrofit) {
        return retrofit.create(LiveLocationApi.class);
    }

    @Provides
    @Singleton
    public static LiveLocationRepository provideLiveLocationRepository(@NonNull LiveLocationApi api) {
        return new RetrofitLiveLocationRepository(api);
    }

    @Provides
    @Singleton
    public static LiveLocationTracker provideLiveLocationTracker(
            @NonNull LiveLocationEventSource source) {
        return source.tracker();
    }
}
