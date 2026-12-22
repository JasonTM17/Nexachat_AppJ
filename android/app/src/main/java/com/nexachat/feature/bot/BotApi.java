package com.nexachat.feature.bot;

import java.util.List;
import retrofit2.Call;
import retrofit2.http.DELETE;
import retrofit2.http.GET;
import retrofit2.http.PUT;
import retrofit2.http.Path;

/** Authenticated built-in bot catalog and conversation installation contract. */
public interface BotApi {
    @GET("api/v1/bots")
    Call<List<BotDto>> catalog();

    @GET("api/v1/conversations/{id}/bots")
    Call<ConversationBotsDto> list(@Path("id") String conversationId);

    @PUT("api/v1/conversations/{id}/bots/{username}")
    Call<ConversationBotsDto> install(@Path("id") String conversationId,
                                     @Path("username") String username);

    @DELETE("api/v1/conversations/{id}/bots/{username}")
    Call<ConversationBotsDto> remove(@Path("id") String conversationId,
                                    @Path("username") String username);
}
