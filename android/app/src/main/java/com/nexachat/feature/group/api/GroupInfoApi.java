package com.nexachat.feature.group.api;

import com.nexachat.feature.groupcall.dto.GroupCallActiveDto;
import java.util.Map;
import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.GET;
import retrofit2.http.PATCH;
import retrofit2.http.Path;
import com.nexachat.feature.group.dto.GroupInfoDto;
public interface GroupInfoApi {
    @GET("api/v1/conversations/{id}/group-info")
    Call<GroupInfoDto> load(@Path("id") String id);

    @PATCH("api/v1/conversations/{id}/group-info")
    Call<GroupInfoDto> update(@Path("id") String id, @Body Map<String, String> changes);

    @GET("api/v1/conversations/{id}/group-call/active")
    Call<GroupCallActiveDto> activeCall(@Path("id") String id);
}
