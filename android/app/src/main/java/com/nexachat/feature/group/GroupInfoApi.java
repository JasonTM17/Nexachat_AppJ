package com.nexachat.feature.group;

import com.nexachat.feature.groupcall.GroupCallActiveDto;
import java.util.Map;
import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.GET;
import retrofit2.http.PATCH;
import retrofit2.http.Path;

interface GroupInfoApi {
    @GET("api/v1/conversations/{id}/group-info")
    Call<GroupInfoDto> load(@Path("id") String id);

    @PATCH("api/v1/conversations/{id}/group-info")
    Call<GroupInfoDto> update(@Path("id") String id, @Body Map<String, String> changes);

    @GET("api/v1/conversations/{id}/group-call/active")
    Call<GroupCallActiveDto> activeCall(@Path("id") String id);
}
