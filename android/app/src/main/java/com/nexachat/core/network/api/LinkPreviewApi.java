package com.nexachat.core.network.api;

import com.nexachat.core.network.dto.LinkPreviewDto;
import com.nexachat.core.network.dto.LinkPreviewRequest;
import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.POST;
/** Server-proxied OpenGraph link preview endpoint. */
public interface LinkPreviewApi {

    @POST("api/v1/links/preview")
    Call<LinkPreviewDto> preview(@Body LinkPreviewRequest body);
}
