package com.nexachat.feature.bot.di;


import com.nexachat.feature.bot.api.BotApi;
import com.nexachat.feature.bot.repository.BotRepository;
import com.nexachat.feature.bot.repository.RetrofitBotRepository;
import com.nexachat.feature.bot.owner.api.MyBotsApi;
import com.nexachat.feature.bot.owner.repository.MyBotsRepository;
import com.nexachat.feature.bot.owner.repository.RetrofitMyBotsRepository;
import com.squareup.moshi.Moshi;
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
    @Provides @Singleton public static MyBotsApi provideMyBotsApi(Retrofit retrofit) {
        return retrofit.create(MyBotsApi.class);
    }
    @Provides @Singleton public static MyBotsRepository provideMyBotsRepository(
            MyBotsApi api, Moshi moshi) {
        return new RetrofitMyBotsRepository(api, moshi);
    }
}
