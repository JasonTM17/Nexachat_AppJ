package com.nexachat.core.network.api;

import com.nexachat.core.network.dto.ConversationAiOptOutDto;
import com.nexachat.core.network.dto.ConversationUpdateDto;
import com.nexachat.core.network.dto.DisappearingRequest;
import com.nexachat.core.network.dto.MuteRequest;
import com.nexachat.core.network.dto.WallpaperRequest;
import com.nexachat.core.network.dto.WallpaperResponse;
import okhttp3.MultipartBody;
import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.DELETE;
import retrofit2.http.GET;
import retrofit2.http.Multipart;
import retrofit2.http.POST;
import retrofit2.http.PUT;
import retrofit2.http.Part;
import retrofit2.http.Path;
import retrofit2.http.Query;
/**
 * Per-member conversation preferences stored by the server: mute, archive and
 * the caller's own AI opt-out. All operations are idempotent.
 */
public interface ConversationSettingsApi {

    @PUT("api/v1/conversations/{id}/mute")
    Call<Void> mute(@Path("id") String conversationId, @Body MuteRequest body);

    @DELETE("api/v1/conversations/{id}/mute")
    Call<Void> unmute(@Path("id") String conversationId);

    @PUT("api/v1/conversations/{id}/archive")
    Call<Void> archive(@Path("id") String conversationId);

    @DELETE("api/v1/conversations/{id}/archive")
    Call<Void> unarchive(@Path("id") String conversationId);

    /** Caller-only unread bookmark. Empty 204; peers are not notified. */
    @PUT("api/v1/conversations/{id}/unread")
    Call<Void> markUnread(@Path("id") String conversationId);

    @GET("api/v1/conversations/{id}/ai-opt-out")
    Call<ConversationAiOptOutDto> getAiOptOut(@Path("id") String conversationId);

    @PUT("api/v1/conversations/{id}/ai-opt-out")
    Call<ConversationAiOptOutDto> optOutOfAi(@Path("id") String conversationId);

    @DELETE("api/v1/conversations/{id}/ai-opt-out")
    Call<ConversationAiOptOutDto> clearAiOptOut(@Path("id") String conversationId);

    /** Sets or clears the conversation's disappearing-message timer (seconds; 0 = off). */
    @PUT("api/v1/conversations/{id}/disappearing")
    Call<ConversationUpdateDto> setDisappearing(@Path("id") String conversationId,
                                                @Body DisappearingRequest body);

    /**
     * Sets the shared conversation chat wallpaper (V66): a preset key or active
     * {@code photo:<token>} key with 0..100 scrim strength. Null/blank resets to default.
     */
    @PUT("api/v1/conversations/{id}/wallpaper")
    Call<Void> setWallpaper(@Path("id") String conversationId,
                            @Body WallpaperRequest body);

    /** Uploads a shared custom still image wallpaper for all conversation members (V66). */
    @Multipart
    @POST("api/v1/conversations/{id}/wallpaper/photo")
    Call<WallpaperResponse> uploadWallpaperPhoto(@Path("id") String conversationId,
                                                 @Part MultipartBody.Part file,
                                                 @Query("dim") Integer dim);

    /** Resets the shared conversation wallpaper to the default theme. */
    @DELETE("api/v1/conversations/{id}/wallpaper")
    Call<Void> clearWallpaper(@Path("id") String conversationId);
}
