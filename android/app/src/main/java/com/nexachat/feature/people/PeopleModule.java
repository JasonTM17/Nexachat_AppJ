package com.nexachat.feature.people;

import dagger.Module;
import dagger.Provides;
import dagger.hilt.InstallIn;
import dagger.hilt.components.SingletonComponent;
import javax.inject.Singleton;
import retrofit2.Retrofit;

@Module
@InstallIn(SingletonComponent.class)
public final class PeopleModule {

    private PeopleModule() { }

    @Provides
    @Singleton
    public static FriendsApi provideFriendsApi(Retrofit retrofit) {
        return retrofit.create(FriendsApi.class);
    }
}
