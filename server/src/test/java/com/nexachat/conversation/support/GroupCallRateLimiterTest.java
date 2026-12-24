package com.nexachat.conversation.support;

import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import java.lang.reflect.Constructor;
import java.lang.reflect.Parameter;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
public class GroupCallRateLimiterTest {

    private final UUID user = UUID.randomUUID();
    private final UUID peer = UUID.randomUUID();

    @Test
    public void joinPollActiveSignalAndLeaveHaveIndependentBucketsWithRetryHints() {
        GroupCallRateLimiter limiter = new GroupCallRateLimiter(
                new RateLimitService(), 2, 2, 2, 2, 5, 2);

        limiter.checkJoin(user);
        limiter.checkJoin(user);
        ApiException join = catchThrowableOfType(() -> limiter.checkJoin(user), ApiException.class);
        assertRateLimited(join);

        // Other actions for the same user are not charged by the join bucket.
        limiter.checkPoll(user);
        limiter.checkPoll(user);
        assertRateLimited(catchThrowableOfType(() -> limiter.checkPoll(user), ApiException.class));

        // Discovery has its own bucket so it never spends an in-room poll token.
        limiter.checkActive(user);
        limiter.checkActive(user);
        ApiException active = catchThrowableOfType(() -> limiter.checkActive(user), ApiException.class);
        assertRateLimited(active);
        assertThat(active.getMessage()).contains("active");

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
        limiter.checkActive(otherUser);
        limiter.checkSignal(otherUser);
        limiter.checkLeave(otherUser);
    }

    @Test
    public void signalPairBudgetIsPerSenderAndRecipientPair() {
        GroupCallRateLimiter limiter = new GroupCallRateLimiter(
                new RateLimitService(), 10, 10, 10, 10, 2, 10);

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

    @Test
    public void annotationDefaultsMatchTheDocumentedMeshBudgets() throws Exception {
        Map<String, String> expected = Map.of(
                "join-per-minute", "10",
                "poll-per-minute", "120",
                "active-per-minute", "120",
                "signal-per-minute", "300",
                "signal-pair-per-minute", "90",
                "leave-per-minute", "60");
        Constructor<?> constructor = GroupCallRateLimiter.class.getConstructors()[0];
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Parameter parameter : constructor.getParameters()) {
            Value value = parameter.getAnnotation(Value.class);
            if (value == null) {
                continue;
            }
            String expression = value.value();
            assertThat(expression)
                    .as("rate-limit default for " + parameter.getName())
                    .matches("\\$\\{nexachat\\.rate-limit\\.group-call\\.[a-z-]+:\\d+}");
            String key = expression.substring(
                    "${nexachat.rate-limit.group-call.".length(), expression.lastIndexOf(':'));
            String fallback = expression.substring(expression.lastIndexOf(':') + 1,
                    expression.length() - 1);
            assertThat(expected).containsEntry(key, fallback);
            seen.add(key);
        }
        assertThat(seen).containsExactlyInAnyOrderElementsOf(expected.keySet());
    }

    private static void assertRateLimited(ApiException failure) {
        assertThat(failure).isNotNull();
        assertThat(failure.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(failure.getDetails()).containsKey("retryAfterSeconds");
        assertThat((Long) failure.getDetails().get("retryAfterSeconds")).isPositive();
    }
}
