package com.nexachat.core.network.api;

import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.network.dto.FinalizeUploadRequest;
import com.nexachat.core.network.dto.PresignUploadRequest;
import com.nexachat.core.network.dto.PresignUploadResponse;
import androidx.annotation.Nullable;
import okhttp3.MultipartBody;
import okhttp3.RequestBody;
import okhttp3.ResponseBody;
import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.GET;
import retrofit2.http.Multipart;
import retrofit2.http.POST;
import retrofit2.http.Part;
import retrofit2.http.Path;
import retrofit2.http.Tag;
import com.nexachat.core.network.client.SessionBoundRequest;
/**
 * {@code /api/v1/attachments} endpoints. Upload is multipart part name {@code file} ({@code
 * AttachmentDto}); content is authorized member-or-owner server-side, so every call must use the
 * auth-intercepted OkHttp client (the Retrofit instance already does). Same {@link Call} convention
 * as the other APIs — repositories pass each call to {@code safeApiCall(Call)}.
 */
public interface AttachmentApi {

    @Multipart
    @POST("api/v1/attachments")
    Call<AttachmentDto> upload(
            @Part MultipartBody.Part file,
            @Part("duration") @Nullable RequestBody duration,
            @Part("blurHash") @Nullable RequestBody blurHash);

    @Multipart
    @POST("api/v1/attachments")
    Call<AttachmentDto> upload(
            @Part MultipartBody.Part file,
            @Part("duration") @Nullable RequestBody duration,
            @Part("blurHash") @Nullable RequestBody blurHash,
            @Tag SessionBoundRequest session);

    /** Raw bytes; the server sets a sniffed Content-Type. */
    @GET("api/v1/attachments/{id}/content")
    Call<ResponseBody> content(@Path("id") String attachmentId);

    @POST("api/v1/attachments/presign")
    Call<PresignUploadResponse> presign(@Body PresignUploadRequest body);

    @POST("api/v1/attachments/{id}/finalize")
    Call<AttachmentDto> finalizeUpload(
            @Path("id") String uploadId,
            @Body FinalizeUploadRequest body);

    @POST("api/v1/attachments/{id}/copy")
    Call<AttachmentDto> copyAttachment(@Path("id") String attachmentId);
}
