package com.nexachat.feature.activity.api;

import androidx.annotation.Nullable;
import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.GET;
import retrofit2.http.POST;
import retrofit2.http.Query;
import retrofit2.http.Path;
import com.nexachat.feature.activity.dto.ActivityDto;
public interface ActivityApi {

    @GET("api/v1/activity")
    Call<ActivityDto.ActivityPage> list(
            @Query("limit") int limit,
            @Query("cursor") @Nullable String cursor);

    @GET("api/v1/activity/unread-count")
    Call<ActivityDto.UnreadCount> unreadCount();

    @POST("api/v1/friends/{userId}/accept")
    Call<Void> acceptFriend(@Path("userId") String userId);

    @POST("api/v1/friends/{userId}/decline")
    Call<Void> declineFriend(@Path("userId") String userId);

    @POST("api/v1/activity/read")
    Call<ActivityDto.UnreadCount> markRead(@Body ActivityDto.MarkReadRequest body);
}
