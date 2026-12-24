package com.nexachat.call.service;

import java.util.UUID;
import com.nexachat.call.event.CallEvent;
public record CallDelivery(UUID recipientId, CallEvent event) {
}
