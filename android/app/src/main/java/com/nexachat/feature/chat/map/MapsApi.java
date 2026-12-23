package com.nexachat.feature.chat.map;

import retrofit2.Call;
import retrofit2.http.GET;
import retrofit2.http.Query;

/** Read-only geocoder access through our own proxy; never the upstream host. */
public interface MapsApi {

    @GET("api/v1/maps/search")
    Call<MapSearchResponse> search(@Query("q") String query, @Query("limit") Integer limit);

    @GET("api/v1/maps/reverse")
    Call<MapReverseResponse> reverse(@Query("lat") Double lat, @Query("lon") Double lon);
}
