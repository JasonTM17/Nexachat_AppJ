package com.nexachat.call.dto;

import java.util.UUID;
import com.nexachat.call.config.CallIceConfig;
import com.nexachat.call.model.CallSignal;
public record CallOfferResponse(
        UUID callId,
        CallSignal.Sdp sdp,
        CallIceConfig iceConfig
) {
}
