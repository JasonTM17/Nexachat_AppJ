package com.nexachat.feature.label.di;

import dagger.Binds;
import dagger.Module;
import dagger.Provides;
import dagger.hilt.InstallIn;
import dagger.hilt.components.SingletonComponent;
import javax.inject.Singleton;
import retrofit2.Retrofit;
import com.nexachat.feature.label.api.LabelApi;
import com.nexachat.feature.label.repository.LabelRepository;
import com.nexachat.feature.label.repository.RetrofitLabelRepository;
@Module
@InstallIn(SingletonComponent.class)
public abstract class LabelModule {
    @Binds
    @Singleton
    public abstract LabelRepository bindLabelRepository(RetrofitLabelRepository repository);

    @Provides
    @Singleton
    public static LabelApi provideLabelApi(Retrofit retrofit) {
        return retrofit.create(LabelApi.class);
    }
}
