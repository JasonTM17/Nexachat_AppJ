package com.nexachat.feature.ask;

import com.nexachat.core.network.SessionBoundRequest;
import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.POST;
import retrofit2.http.Path;
import retrofit2.http.Tag;

/** Authenticated Retrofit API for questions about one conversation. */
public interface AskApi {
    @POST("api/v1/conversations/{id}/ask")
    Call<AskResponse> ask(
            @Path("id") String conversationId,
            @Body AskRequest request,
            @Tag SessionBoundRequest session);

    @POST("api/v1/conversations/{id}/ask/history/validate")
    Call<AskHistoryValidation> validateHistory(
            @Path("id") String conversationId,
            @Body AskHistoryValidation.Request request,
            @Tag SessionBoundRequest session);
}
