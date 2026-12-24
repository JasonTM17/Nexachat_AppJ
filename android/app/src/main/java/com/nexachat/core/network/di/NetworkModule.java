package com.nexachat.core.network.di;

import android.content.Context;
import androidx.annotation.NonNull;
import com.nexachat.core.media.MediaCacheRequestInterceptor;
import com.nexachat.BuildConfig;
import com.nexachat.core.common.AppConfig;
import com.squareup.moshi.Moshi;
import dagger.Module;
import dagger.Provides;
import dagger.hilt.InstallIn;
import dagger.hilt.android.qualifiers.ApplicationContext;
import dagger.hilt.components.SingletonComponent;
import java.util.concurrent.TimeUnit;
import javax.inject.Singleton;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.logging.HttpLoggingInterceptor;
import retrofit2.Retrofit;
import retrofit2.converter.moshi.MoshiConverterFactory;
import com.nexachat.core.network.api.AttachmentApi;
import com.nexachat.core.network.api.AuthApi;
import com.nexachat.core.network.api.ConversationSettingsApi;
import com.nexachat.core.network.api.DeviceTokenApi;
import com.nexachat.core.network.api.E2eeApi;
import com.nexachat.core.network.api.FirebaseRealtimeApi;
import com.nexachat.core.network.api.GroupApi;
import com.nexachat.core.network.api.HealthApi;
import com.nexachat.core.network.api.LinkPreviewApi;
import com.nexachat.core.network.api.MessageApi;
import com.nexachat.core.network.api.TranslateApi;
import com.nexachat.core.network.api.UserApi;
import com.nexachat.core.network.client.AppForegroundState;
import com.nexachat.core.network.client.ProcessForegroundState;
import com.nexachat.core.network.client.UploadOkHttpClient;
import com.nexachat.core.network.interceptor.AcceptLanguageInterceptor;
import com.nexachat.core.network.interceptor.AiRequestTimeoutInterceptor;
import com.nexachat.core.network.interceptor.AuthInterceptor;
import com.nexachat.core.network.interceptor.TokenAuthenticator;
@Module
@InstallIn(SingletonComponent.class)
public final class NetworkModule {
    private NetworkModule() { }

    @Provides
    @Singleton
    public static Moshi provideMoshi() {
        // REST and STOMP DTOs use Moshi's reflective Java bean adapters.
        return new Moshi.Builder()
                .add(new com.nexachat.core.network.dto.AttachmentDtoJsonAdapterFactory())
                .build();
    }

    @Provides
    @Singleton
    public static OkHttpClient provideOkHttpClient(
            @ApplicationContext @NonNull Context context,
            AuthInterceptor authInterceptor,
            TokenAuthenticator tokenAuthenticator) {
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                // 60s write window: attachment uploads may stream up to 25 MB.
                .writeTimeout(60, TimeUnit.SECONDS)
                // No OkHttp disk cache on purpose: it stored decrypted attachment
                // bytes unencrypted (audit F-02) and OkHttp's cache format cannot
                // be encrypted. MediaCacheRequestInterceptor forces no-store so
                // nothing is ever written even if a cache is re-added later.
                .addInterceptor(new MediaCacheRequestInterceptor())
                .addInterceptor(new AcceptLanguageInterceptor())
                .addInterceptor(authInterceptor)
                .addInterceptor(new AiRequestTimeoutInterceptor())
                .authenticator(tokenAuthenticator);
        if (BuildConfig.DEBUG) {
            // BASIC only: never log auth bodies/headers (plan §13 "Sensitive log").
            HttpLoggingInterceptor loggingInterceptor = new HttpLoggingInterceptor();
            loggingInterceptor.setLevel(HttpLoggingInterceptor.Level.BASIC);
            loggingInterceptor.redactHeader(AuthInterceptor.HEADER_AUTHORIZATION);
            builder.addInterceptor(loggingInterceptor);
        }
        return builder.build();
    }

    /**
     * Dedicated high-timeout HTTP client for direct presigned S3 PUT uploads.
     * Deliberately excludes AuthInterceptor, AcceptLanguageInterceptor, and
     * TokenAuthenticator so neither app credentials nor extra headers leak to S3.
     */
    @Provides
    @Singleton
    @UploadOkHttpClient
    public static OkHttpClient provideUploadOkHttpClient() {
        return new OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(90, TimeUnit.SECONDS)
                .addInterceptor(new MediaCacheRequestInterceptor())
                .build();
    }

    /** Foreground signal the reconnect loop uses to bound its parked re-arm. */
    @Provides
    @Singleton
    public static AppForegroundState provideAppForegroundState(ProcessForegroundState state) {
        return state;
    }

    @Provides
    @Singleton
    public static Retrofit provideRetrofit(OkHttpClient okHttpClient, Moshi moshi) {
        return new Retrofit.Builder()
                .baseUrl(HttpUrl.get(AppConfig.API_BASE_URL))
                .client(okHttpClient)
                .addConverterFactory(MoshiConverterFactory.create(moshi))
                .build();
    }

    @Provides
    @Singleton
    public static AuthApi provideAuthApi(Retrofit retrofit) {
        return retrofit.create(AuthApi.class);
    }

    @Provides
    @Singleton
    public static HealthApi provideHealthApi() {
        // Readiness polling must not depend on TokenAuthenticator -> TokenRefresher
        // -> ServerWakeGate, and must not rotate credentials on a health response.
        OkHttpClient healthClient = new OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build();
        Retrofit healthRetrofit = new Retrofit.Builder()
                .baseUrl(HttpUrl.get(AppConfig.API_BASE_URL))
                .client(healthClient)
                .build();
        return healthRetrofit.create(HealthApi.class);
    }

    @Provides
    @Singleton
    public static UserApi provideUserApi(Retrofit retrofit) {
        return retrofit.create(UserApi.class);
    }

    @Provides
    @Singleton
    public static MessageApi provideMessageApi(Retrofit retrofit) {
        return retrofit.create(MessageApi.class);
    }

    @Provides
    @Singleton
    public static GroupApi provideGroupApi(Retrofit retrofit) {
        return retrofit.create(GroupApi.class);
    }

    @Provides
    @Singleton
    public static DeviceTokenApi provideDeviceTokenApi(Retrofit retrofit) {
        return retrofit.create(DeviceTokenApi.class);
    }

    @Provides
    @Singleton
    public static com.nexachat.core.network.api.PresenceApi providePresenceApi(Retrofit retrofit) {
        return retrofit.create(com.nexachat.core.network.api.PresenceApi.class);
    }

    @Provides
    @Singleton
    public static AttachmentApi provideAttachmentApi(Retrofit retrofit) {
        return retrofit.create(AttachmentApi.class);
    }

    @Provides
    @Singleton
    public static ConversationSettingsApi provideConversationSettingsApi(Retrofit retrofit) {
        return retrofit.create(ConversationSettingsApi.class);
    }

    @Provides
    @Singleton
    public static TranslateApi provideTranslateApi(Retrofit retrofit) {
        return retrofit.create(TranslateApi.class);
    }

    @Provides
    @Singleton
    public static FirebaseRealtimeApi provideFirebaseRealtimeApi(Retrofit retrofit) {
        return retrofit.create(FirebaseRealtimeApi.class);
    }

    @Provides
    @Singleton
    public static E2eeApi provideE2eeApi(Retrofit retrofit) {
        return retrofit.create(E2eeApi.class);
    }

    @Provides
    @Singleton
    public static LinkPreviewApi provideLinkPreviewApi(Retrofit retrofit) {
        return retrofit.create(LinkPreviewApi.class);
    }
}
