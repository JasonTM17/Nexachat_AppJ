package com.nexachat.feature.bot;

import dagger.Module;
import dagger.Provides;
import dagger.hilt.InstallIn;
import dagger.hilt.components.SingletonComponent;
import javax.inject.Singleton;
import retrofit2.Retrofit;

@Module
@InstallIn(SingletonComponent.class)
public final class BotModule {
    private BotModule() { }
    @Provides @Singleton public static BotApi provideBotApi(Retrofit retrofit) {
        return retrofit.create(BotApi.class);
    }
    @Provides @Singleton public static BotRepository provideBotRepository(BotApi api) {
        return new RetrofitBotRepository(api);
    }
}
