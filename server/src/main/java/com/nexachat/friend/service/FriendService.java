package com.nexachat.friend.service;

import com.nexachat.activity.dto.ActivityModels.ActivityCreatedEvent;
import com.nexachat.activity.dto.ActivityModels.ActivityKind;
import com.nexachat.activity.service.ActivityService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.friend.dto.FriendOverview;
import com.nexachat.presence.support.PresenceSessionState;
import com.nexachat.user.event.UserBlockChangedEvent;
import com.nexachat.user.repository.UserBlockRepository;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import com.nexachat.friend.repository.FriendRepository;
@Service
public class FriendService {
    private final FriendRepository repository;
    private final UserBlockRepository blocks;
    private final ActivityService activity;

    private final PresenceSessionState presence;

    public FriendService(FriendRepository repository, UserBlockRepository blocks, ActivityService activity,
                         PresenceSessionState presence) {
        this.presence = presence;
        this.repository = repository;
        this.blocks = blocks;
        this.activity = activity;
    }

    public record ActiveFriends(List<FriendOverview.Person> online, int incomingCount,
                                List<FriendOverview.Person> offline) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ActiveFriends active(UUID me) {
        // Check each visible friend once, even if their connection changes during this read.
        var groups = repository.presenceCandidates(me).stream()
                .collect(Collectors.partitioningBy(person -> presence.isOnline(person.userId()),
                        Collectors.toUnmodifiableList()));
        return new ActiveFriends(groups.get(true), repository.incoming(me).size(), groups.get(false));
    }

    // One snapshot prevents the same profile appearing in two lists during acceptance.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public FriendOverview overview(UUID me) {
        return new FriendOverview(repository.suggestions(me), repository.incoming(me),
                repository.outgoing(me), repository.friends(me));
    }

    @Transactional
    public void request(UUID me, UUID peer) {
        requireEligiblePair(me, peer);
        if (repository.mutual(me, peer)) throw ApiException.of(ApiErrorCode.ALREADY_CONTACT);
        switch (repository.state(me, peer)) {
            case SENT -> { return; } // Retrying a successful send must not notify twice.
            case RECEIVED -> throw ApiException.of(ApiErrorCode.FRIEND_REQUEST_PENDING);
            case COOLDOWN -> throw rateLimited(
                    "Friend request paused for 24 hours after a previous request was closed",
                    repository.cooldownRetryAfterSeconds(me, peer));
            case AVAILABLE -> {
                if (!repository.hasCapacity(me)) {
                    throw rateLimited("Friend request limit reached, try again later",
                            repository.capacityRetryAfterSeconds(me));
                }
                repository.send(me, peer);
                activity.record(peer, me, ActivityKind.FRIEND_REQUEST, me, null, null);
            }
        }
    }

    @Transactional
    public void accept(UUID me, UUID sender) {
        requireEligiblePair(me, sender);
        // Retry after an accept committed: mutual contacts are the target state, so
        // answer 204 without posting a second FRIEND_ACCEPTED or touching contacts.
        if (repository.mutual(me, sender)) {
            return;
        }
        if (!close(sender, me)) throw ApiException.of(ApiErrorCode.NOT_FOUND);
        repository.connect(me, sender);
        activity.record(sender, me, ActivityKind.FRIEND_ACCEPTED, me, null, null);
    }

    @Transactional
    public void decline(UUID me, UUID sender) {
        requireEligiblePair(me, sender);
        // First call closes + clears the notification; a replay sees the closed row
        // and is a no-op 204. A missing inbound request is still 404.
        if (close(sender, me) || repository.closed(sender, me)) return;
        throw ApiException.of(ApiErrorCode.NOT_FOUND);
    }

    @Transactional
    public void cancel(UUID me, UUID recipient) {
        requireEligiblePair(me, recipient);
        if (close(me, recipient) || repository.closed(me, recipient)) return;
        throw ApiException.of(ApiErrorCode.NOT_FOUND);
    }

    @Transactional
    public void hide(UUID me, UUID peer) {
        requireEligiblePair(me, peer);
        repository.hide(me, peer);
    }

    // Synchronous listeners participate in the initiating transaction. Never restore an
    // old invitation after unblocking or removing a legacy reciprocal contact.
    @EventListener
    public void onBlock(UserBlockChangedEvent event) {
        if (event.blocked()) closeEitherWay(event.blockerId(), event.blockedId());
    }

    @EventListener
    public void onContactAdded(ActivityCreatedEvent event) {
        if (event.kind() == ActivityKind.CONTACT_ADDED && repository.mutual(event.actorId(), event.recipientId())) {
            closeEitherWay(event.actorId(), event.recipientId());
        }
    }

    private void closeEitherWay(UUID a, UUID b) {
        if (!close(a, b)) close(b, a);
    }

    private boolean close(UUID sender, UUID recipient) {
        if (!repository.close(sender, recipient)) return false;
        activity.removeFriendRequest(recipient, sender);
        return true;
    }

    private static ApiException rateLimited(String message, long retryAfterSeconds) {
        return ApiException.of(ApiErrorCode.RATE_LIMITED, message,
                Map.of("retryAfterSeconds", Math.max(1L, retryAfterSeconds)));
    }

    private void requireEligiblePair(UUID me, UUID peer) {
        if (me.equals(peer)) throw ApiException.of(ApiErrorCode.VALIDATION_FAILED);
        if (!repository.lockActivePair(me, peer) || blocks.existsBetweenEitherDirection(me, peer)) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND);
        }
    }
}
