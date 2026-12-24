package com.nexachat.core.network.api;

import com.squareup.moshi.Json;
import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.DELETE;
import retrofit2.http.POST;
/**
 * Retrofit endpoints for the server's active-conversation focus reporting:
 * the push admission gate suppresses a {@code NEW_MESSAGE} push only while a
 * fresh report names that exact conversation, so a backgrounded or
 * elsewhere-in-app device keeps receiving notifications.
 */
public interface PresenceApi {

    @POST("api/v1/presence/active-conversation")
    Call<Void> report(@Body ActiveConversationRequest body);

    @DELETE("api/v1/presence/active-conversation")
    Call<Void> clear();

    /** Request shape shared with the server's {@code ActiveConversationRequest}. */
    final class ActiveConversationRequest {
        @Json(name = "conversationId")
        private final String conversationId;

        public ActiveConversationRequest(String conversationId) {
            this.conversationId = conversationId;
        }

        public String getConversationId() {
            return conversationId;
        }
    }
}
