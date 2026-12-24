package com.nexachat.feature.people.api;

import com.nexachat.core.network.client.SessionBoundRequest;
import com.nexachat.core.network.dto.FriendOverviewDto;
import retrofit2.Call;
import retrofit2.http.GET;
import retrofit2.http.POST;
import retrofit2.http.Path;
import retrofit2.http.Tag;
/** Web-parity friendship overview and mutation routes under {@code /api/v1/friends}. */
public interface FriendsApi {

    @GET("api/v1/friends/overview")
    Call<FriendOverviewDto> overview(@Tag SessionBoundRequest session);

    @POST("api/v1/friends/{userId}/request")
    Call<Void> request(@Path("userId") String userId, @Tag SessionBoundRequest session);

    @POST("api/v1/friends/{userId}/accept")
    Call<Void> accept(@Path("userId") String userId, @Tag SessionBoundRequest session);

    @POST("api/v1/friends/{userId}/decline")
    Call<Void> decline(@Path("userId") String userId, @Tag SessionBoundRequest session);

    @POST("api/v1/friends/{userId}/cancel")
    Call<Void> cancel(@Path("userId") String userId, @Tag SessionBoundRequest session);

    @POST("api/v1/friends/{userId}/hide")
    Call<Void> hide(@Path("userId") String userId, @Tag SessionBoundRequest session);
}
