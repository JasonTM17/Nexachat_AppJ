package com.nexachat.summary.api;

import com.nexachat.core.network.client.SessionBoundRequest;
import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.GET;
import retrofit2.http.PATCH;
import retrofit2.http.Tag;
import com.nexachat.summary.dto.AiSummaryConsentRequest;
import com.nexachat.summary.dto.AiSummaryConsentResponse;
/** Additive client contract for the account-level summary consent setting. */
public interface AiConsentApi {
    @GET("api/v1/users/me/settings")
    Call<AiSummaryConsentResponse> getSettings(@Tag SessionBoundRequest session);

    @PATCH("api/v1/users/me/settings")
    Call<AiSummaryConsentResponse> updateSettings(
            @Body AiSummaryConsentRequest request, @Tag SessionBoundRequest session);
}
