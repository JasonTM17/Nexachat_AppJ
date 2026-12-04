package com.nexachat.summary;

import com.nexachat.core.network.SessionBoundRequest;
import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.GET;
import retrofit2.http.PATCH;
import retrofit2.http.Tag;

/** Additive client contract for the account-level summary consent setting. */
public interface AiConsentApi {
    @GET("api/v1/users/me/settings")
    Call<AiSummaryConsentResponse> getSettings(@Tag SessionBoundRequest session);

    @PATCH("api/v1/users/me/settings")
    Call<AiSummaryConsentResponse> updateSettings(
            @Body AiSummaryConsentRequest request, @Tag SessionBoundRequest session);
}
