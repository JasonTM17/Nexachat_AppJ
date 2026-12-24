package com.nexachat.core.network.api;

import androidx.annotation.Nullable;
import com.nexachat.core.network.dto.AddContactRequest;
import com.nexachat.core.network.dto.AvatarResponse;
import com.nexachat.core.network.dto.ConfirmPasswordRequest;
import com.nexachat.core.network.dto.ContactDto;
import com.nexachat.core.network.dto.ContactEnvelopeDto;
import com.nexachat.core.network.dto.DeleteAccountRequest;
import com.nexachat.core.network.dto.DirectConversationRequest;
import com.nexachat.core.network.dto.DirectConversationResponse;
import com.nexachat.core.network.dto.GoogleNonceResponse;
import com.nexachat.core.network.dto.LinkPhoneRequest;
import com.nexachat.core.network.dto.UpdateContactRequest;
import com.nexachat.core.network.dto.SetRecoveryEmailRequest;
import com.nexachat.core.network.dto.UpdateProfileRequest;
import com.nexachat.core.network.dto.UpdateUserSettingsRequest;
import com.nexachat.core.network.dto.UserDto;
import com.nexachat.core.network.dto.PersonalWallpaperDto;
import com.nexachat.core.network.dto.UserSettingsDto;
import com.nexachat.core.network.dto.VerifyRecoveryEmailRequest;
import com.nexachat.core.network.dto.VerifyRecoveryEmailResponse;
import java.util.List;
import okhttp3.MultipartBody;
import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.DELETE;
import retrofit2.http.GET;
import retrofit2.http.HTTP;
import retrofit2.http.Multipart;
import retrofit2.http.POST;
import retrofit2.http.PATCH;
import retrofit2.http.Part;
import retrofit2.http.Path;
import retrofit2.http.PUT;
import retrofit2.http.Query;
import retrofit2.http.Tag;
import com.nexachat.core.network.client.SessionBoundRequest;
/**
 * '/api/v1/users', '/api/v1/contacts' and '/api/v1/conversations/direct'
 * endpoints. Returns {@link Call}; repositories pass each call to
 * {@code ApiResult.safeApiCall(Call)}. All routes require the Bearer token
 * added by AuthInterceptor.
 */
public interface UserApi {

    /**
     * User discovery (rate-limited on the server). Exactly one of phone/q is
     * sent — Retrofit drops null query params.
     */
  @GET("api/v1/users/search")
    Call<List<UserDto>> searchUsers(
            @Nullable @Query("phone") String phone,
            @Nullable @Query("q") String q,
            @Nullable @Query("email") String email);

    /** Public peer profile used by direct-chat/QR sheets; phone is server-redacted for non-contacts. */
    @GET("api/v1/users/{userId}")
    Call<UserDto> getUserById(@Path("userId") String userId);

    @GET("api/v1/users/me")
    Call<UserDto> getMe();

    @GET("api/v1/users/me/wallpaper")
    Call<PersonalWallpaperDto> getWallpaper(@Tag SessionBoundRequest session);

    @PUT("api/v1/users/me/wallpaper")
    Call<PersonalWallpaperDto> setWallpaper(@Tag SessionBoundRequest session, @Body PersonalWallpaperDto choice);

    @GET("api/v1/users/me/settings")
    Call<UserSettingsDto> getSettings(@Tag SessionBoundRequest session);

    @PATCH("api/v1/users/me/settings")
    Call<UserSettingsDto> updateSettings(@Body UpdateUserSettingsRequest body, @Tag SessionBoundRequest session);

    @PATCH("api/v1/users/me")
    Call<UserDto> updateMe(@Body UpdateProfileRequest body);

    @HTTP(method = "DELETE", path = "api/v1/users/me", hasBody = true)
    Call<Void> deleteMe(@Body DeleteAccountRequest body);

    @POST("api/v1/auth/identities/google/nonce")
    Call<GoogleNonceResponse> googleRecoveryNonce(@Body java.util.Map<String, String> target);

    @POST("api/v1/users/me/deletion-code")
    Call<Void> requestAccountDeletionCode();

    @Multipart
    @POST("api/v1/users/me/avatar")
    Call<AvatarResponse> uploadAvatar(@Part MultipartBody.Part file);

    @Multipart
    @POST("api/v1/users/me/cover")
    Call<com.nexachat.core.network.dto.CoverResponse> uploadCover(@Tag SessionBoundRequest session, @Part MultipartBody.Part file);

    @DELETE("api/v1/users/me/cover")
    Call<Void> removeCover(@Tag SessionBoundRequest session);

    @PUT("api/v1/users/me/email")
    Call<Void> requestRecoveryEmailVerification(@Body SetRecoveryEmailRequest body);

    @POST("api/v1/users/me/email/verify")
    Call<VerifyRecoveryEmailResponse> verifyRecoveryEmail(@Body VerifyRecoveryEmailRequest body);

    @HTTP(method = "DELETE", path = "api/v1/users/me/email", hasBody = true)
    Call<Void> removeRecoveryEmail(@Body ConfirmPasswordRequest body);

    /** Adds or replaces the account phone; the number is not verified by SMS. */
    @PUT("api/v1/users/me/phone")
    Call<UserDto> linkPhone(@Body LinkPhoneRequest body);

    /** Removes the account phone after password confirmation when a password exists. */
    @HTTP(method = "DELETE", path = "api/v1/users/me/phone", hasBody = true)
    Call<UserDto> removePhone(@Body ConfirmPasswordRequest body);

    @GET("api/v1/contacts")
    Call<List<ContactDto>> getContacts(@Tag SessionBoundRequest session);

    @POST("api/v1/contacts")
    Call<ContactEnvelopeDto> addContact(@Body AddContactRequest body, @Tag SessionBoundRequest session);

    @PATCH("api/v1/contacts/{userId}")
    Call<ContactEnvelopeDto> updateContact(@Path("userId") String userId, @Body UpdateContactRequest body,
            @Tag SessionBoundRequest session);

    @DELETE("api/v1/contacts/{userId}")
    Call<Void> removeContact(@Path("userId") String userId, @Tag SessionBoundRequest session);

    @POST("api/v1/conversations/direct")
    Call<DirectConversationResponse> openDirectConversation(@Body DirectConversationRequest body);
}
