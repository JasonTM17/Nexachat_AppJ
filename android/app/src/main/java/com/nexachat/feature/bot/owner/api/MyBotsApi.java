package com.nexachat.feature.bot.owner.api;


import com.nexachat.feature.bot.owner.dto.FreshBotCredentialDto;
import androidx.annotation.Nullable;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandsDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandsRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CreateBotRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.DeliveryDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.OwnerBotDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.OwnerBotPageDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.PatchBotRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.WebhookRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.WebhookTestResultDto;
import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.DELETE;
import retrofit2.http.GET;
import retrofit2.http.Header;
import retrofit2.http.PATCH;
import retrofit2.http.POST;
import retrofit2.http.PUT;
import retrofit2.http.Path;
import retrofit2.http.Query;

/** Exact camelCase owner JWT routes under {@code /api/v1/bots/me}. */
public interface MyBotsApi {
    @GET("api/v1/bots/me")
    Call<OwnerBotPageDto> list(@Query("limit") int limit,
                               @Nullable @Query("cursor") String cursor);

    @POST("api/v1/bots/me")
    Call<FreshBotCredentialDto> create(@Header("Idempotency-Key") String idempotencyKey,
                                       @Body CreateBotRequest body);

    @GET("api/v1/bots/me/{id}")
    Call<OwnerBotDto> get(@Path("id") String botId);

    @PATCH("api/v1/bots/me/{id}")
    Call<OwnerBotDto> update(@Path("id") String botId,
                             @Body PatchBotRequest body);

    @PUT("api/v1/bots/me/{id}/commands")
    Call<CommandsDto> replaceCommands(@Path("id") String botId,
                                      @Body CommandsRequest body);

    @POST("api/v1/bots/me/{id}/token/rotate")
    Call<FreshBotCredentialDto> rotateToken(@Path("id") String botId,
                                            @Header("Idempotency-Key") String idempotencyKey);

    @DELETE("api/v1/bots/me/{id}/token")
    Call<OwnerBotDto> revokeToken(@Path("id") String botId);

    @DELETE("api/v1/bots/me/{id}")
    Call<Void> delete(@Path("id") String botId);

    @PUT("api/v1/bots/me/{id}/webhook")
    Call<DeliveryDto> putWebhook(@Path("id") String botId,
                                 @Body WebhookRequest body);

    @DELETE("api/v1/bots/me/{id}/webhook")
    Call<DeliveryDto> deleteWebhook(@Path("id") String botId,
                                    @Query("dropPendingUpdates") boolean dropPendingUpdates);

    @GET("api/v1/bots/me/{id}/delivery")
    Call<DeliveryDto> delivery(@Path("id") String botId);

    @POST("api/v1/bots/me/{id}/webhook/test")
    Call<WebhookTestResultDto> testWebhook(@Path("id") String botId);
}
