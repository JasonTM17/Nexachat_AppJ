package com.nexachat.feature.notices;

import java.util.List;
import okhttp3.ResponseBody;
import retrofit2.Call;
import retrofit2.http.GET;
import retrofit2.http.POST;
import retrofit2.http.Path;

/** Retrofit endpoints for the signed-in account's moderation notices. */
public interface NoticesApi {

    @GET("api/v1/users/me/notices")
    Call<List<NoticeDto>> listNotices();

    @POST("api/v1/users/me/notices/{noticeId}/read")
    Call<ResponseBody> markRead(@Path("noticeId") String noticeId);
}
