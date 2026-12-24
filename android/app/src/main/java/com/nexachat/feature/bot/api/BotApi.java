package com.nexachat.feature.bot.api;


import com.nexachat.feature.bot.dto.BotDto;
import com.nexachat.feature.bot.dto.BotPageDto;
import com.nexachat.feature.bot.dto.ConversationBotsDto;
import androidx.annotation.Nullable;
import java.util.List;
import retrofit2.Call;
import retrofit2.http.DELETE;
import retrofit2.http.GET;
import retrofit2.http.PUT;
import retrofit2.http.Path;
import retrofit2.http.Query;

/** Authenticated built-in/external catalog, discovery and conversation installation contract. */
public interface BotApi {
    /** Legacy bounded array kept compatible for existing callers. */
    @GET("api/v1/bots")
    Call<List<BotDto>> catalog();

    /** Separate bounded username-prefix discovery page; never replaces conversation state. */
    @GET("api/v1/bots/discover")
    Call<BotPageDto> discover(@Query("q") String query, @Query("limit") int limit,
                              @Nullable @Query("cursor") String cursor);

    @GET("api/v1/conversations/{id}/bots")
    Call<ConversationBotsDto> list(@Path("id") String conversationId);

    @PUT("api/v1/conversations/{id}/bots/{username}")
    Call<ConversationBotsDto> install(@Path("id") String conversationId,
                                     @Path("username") String username);

    @DELETE("api/v1/conversations/{id}/bots/{username}")
    Call<ConversationBotsDto> remove(@Path("id") String conversationId,
                                    @Path("username") String username);
}
