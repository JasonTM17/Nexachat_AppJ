package com.nexachat.summary;

import com.nexachat.core.network.SessionBoundRequest;
import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.POST;
import retrofit2.http.Path;
import retrofit2.http.Tag;

/** Authenticated Retrofit API for on-demand conversation summaries. */
public interface SummaryApi {
    @POST("api/v1/conversations/{id}/summary")
    Call<SummaryResponse> summarize(
            @Path("id") String conversationId,
            @Body SummaryRequest request,
            @Tag SessionBoundRequest session);

    @POST("api/v1/conversations/{id}/summary/local")
    Call<SummaryResponse> summarizeLocally(
            @Path("id") String conversationId,
            @Body SummaryRequest request,
            @Tag SessionBoundRequest session);
}
