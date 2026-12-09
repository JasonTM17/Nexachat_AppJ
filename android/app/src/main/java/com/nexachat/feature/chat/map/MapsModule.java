package com.nexachat.feature.chat.map;

import androidx.annotation.NonNull;
import dagger.Module;
import dagger.Provides;
import dagger.hilt.InstallIn;
import dagger.hilt.components.SingletonComponent;
import javax.inject.Singleton;
import retrofit2.Retrofit;

/** Hilt bindings for the read-only geocoder proxy used by the map picker. */
@Module
@InstallIn(SingletonComponent.class)
public final class MapsModule {

    private MapsModule() { }

    @Provides
    @Singleton
    public static MapsApi provideMapsApi(@NonNull Retrofit retrofit) {
        return retrofit.create(MapsApi.class);
    }

    @Provides
    @Singleton
    public static MapsRepository provideMapsRepository(@NonNull MapsApi api) {
        return new RetrofitMapsRepository(api);
    }
}
