package com.nexachat.notification;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

public interface FcmGateway {

    CompletableFuture<PushResult> sendDataPush(
            String targetToken,
            Map<String, String> data,
            String priority,
            long ttlSeconds
    );

    default CompletableFuture<PushResult> sendTopicDataPush(
            String topic,
            Map<String, String> data,
            String priority,
            long ttlSeconds
    ) {
        return CompletableFuture.completedFuture(PushResult.failure("TOPICS_UNSUPPORTED", false));
    }
}
