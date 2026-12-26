package com.nexachat.notification.webpush;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface WebPushSubscriptionRepository extends JpaRepository<WebPushSubscription, UUID> {

    List<WebPushSubscription> findByUserIdOrderByUpdatedAtDesc(UUID userId);

    List<WebPushSubscription> findByUserIdIn(Collection<UUID> userIds);

    Optional<WebPushSubscription> findByUserIdAndEndpoint(UUID userId, String endpoint);

    long deleteByUserIdAndEndpoint(UUID userId, String endpoint);

    long deleteByEndpoint(String endpoint);
}
