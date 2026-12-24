package com.nexachat.feature.chat.live.di;

import androidx.annotation.NonNull;
import dagger.Module;
import dagger.Provides;
import dagger.hilt.InstallIn;
import dagger.hilt.components.SingletonComponent;
import javax.inject.Singleton;
import retrofit2.Retrofit;
import com.nexachat.feature.chat.live.api.LiveLocationApi;
import com.nexachat.feature.chat.live.repository.LiveLocationEventSource;
import com.nexachat.feature.chat.live.repository.LiveLocationRepository;
import com.nexachat.feature.chat.live.repository.RetrofitLiveLocationRepository;
import com.nexachat.feature.chat.live.service.LiveLocationTracker;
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
