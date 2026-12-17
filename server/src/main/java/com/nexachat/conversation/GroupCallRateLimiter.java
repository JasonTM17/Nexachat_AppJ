package com.nexachat.conversation;

import com.nexachat.auth.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

/**
 * Per-user token-bucket limits for the group-call signaling surface. Group calls are
 * ephemeral, hot-path polling: every join, poll, signal and leave carries the caller's
 * identity and must not be left to the general message interceptor (which does not
 * match {@code /group-call/**}).
 *
 * <p>Polling runs every 1-2 seconds per participant (30-60/min), so the poll budget
 * keeps headroom at 120/min. Signals are tens per call setup; 60/min per user plus a
 * 20/min per-sender-to-recipient budget keeps one member from flooding a peer's
 * mailbox. Retries are rejected with {@code 429 RATE_LIMITED} and
 * {@code details.retryAfterSeconds}, which {@code GlobalExceptionHandler} mirrors into
 * the {@code Retry-After} header.
 */
@Component
public class GroupCallRateLimiter {

    private static final Duration WINDOW = Duration.ofMinutes(1);

    private final RateLimitService rateLimitService;
    private final long joinPerMinute;
    private final long pollPerMinute;
    private final long signalPerMinute;
    private final long signalPairPerMinute;
    private final long leavePerMinute;

    public GroupCallRateLimiter(
            RateLimitService rateLimitService,
            @Value("${nexachat.rate-limit.group-call.join-per-minute:10}") long joinPerMinute,
            @Value("${nexachat.rate-limit.group-call.poll-per-minute:120}") long pollPerMinute,
            @Value("${nexachat.rate-limit.group-call.signal-per-minute:60}") long signalPerMinute,
            @Value("${nexachat.rate-limit.group-call.signal-pair-per-minute:20}") long signalPairPerMinute,
            @Value("${nexachat.rate-limit.group-call.leave-per-minute:60}") long leavePerMinute) {
        this.rateLimitService = rateLimitService;
        this.joinPerMinute = Math.max(1, joinPerMinute);
        this.pollPerMinute = Math.max(1, pollPerMinute);
        this.signalPerMinute = Math.max(1, signalPerMinute);
        this.signalPairPerMinute = Math.max(1, signalPairPerMinute);
        this.leavePerMinute = Math.max(1, leavePerMinute);
    }

    public void checkJoin(UUID userId) {
        check("group-call:join|user:" + userId, joinPerMinute,
                "Too many group call join attempts, try again later");
    }

    public void checkPoll(UUID userId) {
        check("group-call:poll|user:" + userId, pollPerMinute,
                "Too many group call poll requests, try again later");
    }

    public void checkLeave(UUID userId) {
        check("group-call:leave|user:" + userId, leavePerMinute,
                "Too many group call leave requests, try again later");
    }

    /** Per-user signal budget, charged before any signaling query runs. */
    public void checkSignal(UUID userId) {
        check("group-call:signal|user:" + userId, signalPerMinute,
                "Too many group call signals, try again later");
    }

    /**
     * Per-pair budget: one member can spend at most {@code signal-pair-per-minute}
     * signals per minute toward a single peer, independently of the other peers.
     */
    public void checkSignalPair(UUID senderId, UUID recipientId) {
        check("group-call:signal-pair|" + senderId + "->" + recipientId, signalPairPerMinute,
                "Too many group call signals to this participant, try again later");
    }

    private void check(String bucketKey, long capacity, String message) {
        RateLimitService.Consumption consumption =
                rateLimitService.tryConsume(bucketKey, capacity, WINDOW);
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, message,
                    Map.of("retryAfterSeconds", Math.max(1L, consumption.retryAfterSeconds())));
        }
    }
}
