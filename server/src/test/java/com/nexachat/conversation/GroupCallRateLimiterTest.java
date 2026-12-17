package com.nexachat.conversation;

import com.nexachat.auth.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class GroupCallRateLimiterTest {

    private final UUID user = UUID.randomUUID();
    private final UUID peer = UUID.randomUUID();

    @Test
    void joinPollSignalAndLeaveHaveIndependentBucketsWithRetryHints() {
        GroupCallRateLimiter limiter = new GroupCallRateLimiter(
                new RateLimitService(), 2, 2, 2, 5, 2);

        limiter.checkJoin(user);
        limiter.checkJoin(user);
        ApiException join = catchThrowableOfType(() -> limiter.checkJoin(user), ApiException.class);
        assertRateLimited(join);

        // Other actions for the same user are not charged by the join bucket.
        limiter.checkPoll(user);
        limiter.checkPoll(user);
        assertRateLimited(catchThrowableOfType(() -> limiter.checkPoll(user), ApiException.class));

        limiter.checkSignal(user);
        limiter.checkSignal(user);
        assertRateLimited(catchThrowableOfType(() -> limiter.checkSignal(user), ApiException.class));

        limiter.checkLeave(user);
        limiter.checkLeave(user);
        assertRateLimited(catchThrowableOfType(() -> limiter.checkLeave(user), ApiException.class));

        // A different account starts with a full budget.
        UUID otherUser = UUID.randomUUID();
        limiter.checkJoin(otherUser);
        limiter.checkPoll(otherUser);
        limiter.checkSignal(otherUser);
        limiter.checkLeave(otherUser);
    }

    @Test
    void signalPairBudgetIsPerSenderAndRecipientPair() {
        GroupCallRateLimiter limiter = new GroupCallRateLimiter(
                new RateLimitService(), 10, 10, 10, 2, 10);

        limiter.checkSignalPair(user, peer);
        limiter.checkSignalPair(user, peer);
        ApiException pair = catchThrowableOfType(
                () -> limiter.checkSignalPair(user, peer), ApiException.class);
        assertRateLimited(pair);

        // Another recipient is a different pair and still has its own budget.
        UUID otherPeer = UUID.randomUUID();
        limiter.checkSignalPair(user, otherPeer);

        // The reverse direction is its own pair too.
        limiter.checkSignalPair(peer, user);
    }

    private static void assertRateLimited(ApiException failure) {
        assertThat(failure).isNotNull();
        assertThat(failure.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(failure.getDetails()).containsKey("retryAfterSeconds");
        assertThat((Long) failure.getDetails().get("retryAfterSeconds")).isPositive();
    }
}
