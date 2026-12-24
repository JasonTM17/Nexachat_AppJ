package com.nexachat.bot.service;


import com.nexachat.bot.repository.BotDeliveryRepository;
import com.nexachat.bot.service.BotPollingService;
import com.nexachat.bot.service.BotSourceAdmission;
import com.nexachat.bot.service.BotUpdateMaterializer;
import com.nexachat.bot.repository.BotUpdateRepository;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.bot.dto.BotApiDtos.GetUpdatesRequest;
import com.nexachat.bot.dto.BotApiDtos.SendMessageRequest;
import com.nexachat.bot.dto.BotApiDtos.SetMyCommandsRequest;
import com.nexachat.bot.dto.BotOwnerDtos;
import com.nexachat.bot.security.BotPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.context.request.async.DeferredResult;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Focused unit evidence for plan 03-07 Task 1: exact snake_case DTO parsing,
 * bounded timeout/limit/offset validation, exclusive lease acquisition even
 * at timeout 0, immediate selection without implicit ACK, bounded 100 waiters,
 * prelocked current-state rechecks, release on completion/error/timeout,
 * AFTER_COMMIT wakeup plus scheduled DB refresh, and bounded TTL cleanup.
 */
class BotPollingServiceTest {

    private final UUID botId = UUID.randomUUID();
    private final UUID ownerId = UUID.randomUUID();
    private final UUID senderId = UUID.randomUUID();
    private final UUID chatId = UUID.randomUUID();
    private final UUID sourceMessageId = UUID.randomUUID();
    private final BotPrincipal principal = new BotPrincipal(botId, 4L);

    private BotDeliveryRepository delivery;
    private BotUpdateRepository updates;
    private BotUpdateMaterializer materializer;
    private BotSourceAdmission admission;
    private UserRepository users;
    private PlatformTransactionManager txManager;
    private RateLimitService rateLimits;
    private BotPollingService service;

    @BeforeEach
    void setUp() {
        delivery = mock(BotDeliveryRepository.class);
        updates = mock(BotUpdateRepository.class);
        materializer = mock(BotUpdateMaterializer.class);
        admission = mock(BotSourceAdmission.class);
        users = mock(UserRepository.class);
        txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any(TransactionDefinition.class)))
                .thenReturn(new SimpleTransactionStatus());
        rateLimits = new RateLimitService();

        when(delivery.ownerIdForBot(botId)).thenReturn(ownerId);
        when(delivery.captureCandidates(any(), anyLong(), anyInt())).thenReturn(List.of());
        when(delivery.finalCheck(any(), anyLong(), anyLong(), any()))
                .thenReturn(new BotDeliveryRepository.FinalPollState(9L, "POLLING"));
        when(delivery.releasePollLease(any(), any())).thenReturn(true);
        when(delivery.acquirePollLease(any(), anyLong(), any(), anyInt()))
                .thenAnswer(invocation -> new BotDeliveryRepository.PollLease(
                        invocation.getArgument(0), UUID.randomUUID(), invocation.getArgument(1),
                        9L, 0L, 0L));
        when(users.lockForShareSorted(anyList())).thenReturn(List.of());
        when(updates.cleanupExpired(anyInt())).thenReturn(0);

        service = new BotPollingService(delivery, updates, materializer, admission, users,
                txManager, rateLimits, 50L, 1000L);
    }

    @AfterEach
    void tearDown() {
        if (service != null) {
            service.shutdown();
        }
    }

    private BotUpdateMaterializer.MaterializedUpdate update(long updateId) {
        return new BotUpdateMaterializer.MaterializedUpdate(
                updateId, botId, sourceMessageId, chatId, "direct", senderId, "Alice",
                "/ping@" + "test_bot" + " hello arg",
                Instant.parse("2026-12-22T10:00:00Z"), "ping", "test_bot", "hello arg",
                Instant.parse("2026-12-23T10:00:00Z"), UUID.randomUUID(), UUID.randomUUID(), 3L);
    }

    private void stubSelected(BotUpdateMaterializer.MaterializedUpdate update) {
        BotDeliveryRepository.PollCandidate candidate = new BotDeliveryRepository.PollCandidate(
                update.updateId(), chatId, senderId, "DIRECT", senderId + ":" + ownerId);
        when(delivery.captureCandidates(eq(botId), anyLong(), anyInt()))
                .thenReturn(List.of(candidate));
        when(materializer.materialize(botId, update.updateId()))
                .thenReturn(new BotUpdateMaterializer.MaterializeResult(update, null, null));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> body(ResponseEntity<Map<String, Object>> response) {
        return (Map<String, Object>) response.getBody();
    }

    private BotPollingService.PollResponse.Immediate immediate(
            BotPollingService.PollResponse response) {
        assertThat(response).isInstanceOf(BotPollingService.PollResponse.Immediate.class);
        return (BotPollingService.PollResponse.Immediate) response;
    }

    private DeferredResult<ResponseEntity<Map<String, Object>>> pending(
            BotPollingService.PollResponse response) {
        assertThat(response).isInstanceOf(BotPollingService.PollResponse.Pending.class);
        return ((BotPollingService.PollResponse.Pending) response).deferred();
    }

    // ------------------------------------------------------- bounds / DTOs

    @Test
    void requestBoundsRejectBeforeLeaseAndDefaultsAreBounded() {
        assertThatThrownBy(() -> service.startPoll(principal, null, 0, 0))
                .isInstanceOfSatisfying(ApiException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
                    assertThat(exception.getDetails()).containsEntry("field", "limit");
                });
        assertThatThrownBy(() -> service.startPoll(principal, null, 101, 0))
                .isInstanceOfSatisfying(ApiException.class, exception ->
                        assertThat(exception.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED));
        assertThatThrownBy(() -> service.startPoll(principal, null, 10, -1))
                .isInstanceOfSatisfying(ApiException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
                    assertThat(exception.getDetails()).containsEntry("field", "timeout");
                });
        assertThatThrownBy(() -> service.startPoll(principal, null, 10, 31))
                .isInstanceOfSatisfying(ApiException.class, exception ->
                        assertThat(exception.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED));
        assertThatThrownBy(() -> service.startPoll(principal, -1L, 10, 0))
                .isInstanceOfSatisfying(ApiException.class, exception ->
                        assertThat(exception.getCode()).isEqualTo(ApiErrorCode.BOT_OFFSET_INVALID));
        verify(delivery, never()).acquirePollLease(any(), anyLong(), any(), anyInt());

        BotPollingService.PollResponse.Immediate response = immediate(
                service.startPoll(principal, null, null, null));
        assertThat(response.response().getStatusCode().value()).isEqualTo(200);
        assertThat(body(response.response())).containsEntry("ok", true);
        assertThat(response.response().getHeaders().getFirst(HttpHeaders.CACHE_CONTROL))
                .isEqualTo("no-store");
        verify(delivery).acquirePollLease(botId, 4L, null, 0);
        verify(delivery).captureCandidates(botId, 0L, 100);
        verify(delivery).releasePollLease(eq(botId), any());
    }

    @Test
    void snakeCaseDtosParseExactFieldsAndRejectUnsupportedAliases() throws Exception {
        UUID chat = UUID.randomUUID();
        UUID reply = UUID.randomUUID();
        UUID client = UUID.randomUUID();
        String send = "{\"chat_id\":\"" + chat + "\",\"text\":\"hi\","
                + "\"source_update_id\":12,\"reply_to_message_id\":\"" + reply + "\","
                + "\"client_message_id\":\"" + client + "\"}";
        SendMessageRequest parsed = BotOwnerDtos.parseStrict(
                send.getBytes(java.nio.charset.StandardCharsets.UTF_8), SendMessageRequest.class);
        assertThat(parsed.chatId()).isEqualTo(chat);
        assertThat(parsed.text()).isEqualTo("hi");
        assertThat(parsed.sourceUpdateId()).isEqualTo(12L);
        assertThat(parsed.replyToMessageId()).isEqualTo(reply);
        assertThat(parsed.clientMessageId()).isEqualTo(client);

        assertThatThrownBy(() -> BotOwnerDtos.parseStrict(
                ("{\"chat_id\":\"" + chat + "\",\"text\":\"hi\",\"source_update_id\":12,"
                        + "\"reply_to_message_id\":\"" + reply + "\","
                        + "\"client_message_id\":\"" + client + "\",\"parse_mode\":\"Markdown\"}")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8),
                SendMessageRequest.class))
                .isInstanceOfSatisfying(ApiException.class, exception ->
                        assertThat(exception.getCode()).isEqualTo(ApiErrorCode.UNSUPPORTED_FIELD));
        assertThatThrownBy(() -> BotOwnerDtos.parseStrict(
                ("{\"chatId\":\"" + chat + "\"}").getBytes(java.nio.charset.StandardCharsets.UTF_8),
                SendMessageRequest.class))
                .isInstanceOfSatisfying(ApiException.class, exception ->
                        assertThat(exception.getCode()).isEqualTo(ApiErrorCode.UNSUPPORTED_FIELD));

        GetUpdatesRequest getUpdates = BotOwnerDtos.parseStrict(
                "{\"offset\":5,\"limit\":7,\"timeout\":2}"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8),
                GetUpdatesRequest.class);
        assertThat(getUpdates.offset()).isEqualTo(5L);
        assertThat(getUpdates.limit()).isEqualTo(7);
        assertThat(getUpdates.timeout()).isEqualTo(2);
        assertThatThrownBy(() -> BotOwnerDtos.parseStrict(
                "{\"offset\":5,\"allowed_updates\":[\"message\"]}"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8),
                GetUpdatesRequest.class))
                .isInstanceOfSatisfying(ApiException.class, exception ->
                        assertThat(exception.getCode()).isEqualTo(ApiErrorCode.UNSUPPORTED_FIELD));

        SetMyCommandsRequest commands = BotOwnerDtos.parseStrict(
                "{\"commands\":[{\"command\":\"ping\",\"description\":\"Ping\",\"usage_suffix\":\" <arg>\"}]}"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8),
                SetMyCommandsRequest.class);
        assertThat(commands.commands().getFirst().usageSuffix()).isEqualTo(" <arg>");
        assertThatThrownBy(() -> BotOwnerDtos.parseStrict(
                "{\"commands\":[{\"command\":\"ping\",\"description\":\"Ping\",\"usageSuffix\":\" x\"}]}"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8),
                SetMyCommandsRequest.class))
                .isInstanceOfSatisfying(ApiException.class, exception ->
                        assertThat(exception.getCode()).isEqualTo(ApiErrorCode.UNSUPPORTED_FIELD));
    }

    // ---------------------------------------------------- selection / ACK

    @Test
    void timeoutZeroSelectionReturnsExactSnakeCaseUpdatesAndNeverAutoAcks() {
        when(delivery.acquirePollLease(botId, 4L, 3L, 0))
                .thenReturn(new BotDeliveryRepository.PollLease(
                        botId, UUID.randomUUID(), 4L, 7L, 3L, 5L));
        BotUpdateMaterializer.MaterializedUpdate update = update(5L);
        stubSelected(update);

        BotPollingService.PollResponse.Immediate response =
                immediate(service.startPoll(principal, 3L, 5, 0));

        assertThat(response.response().getStatusCode().value()).isEqualTo(200);
        assertThat(response.response().getHeaders().getFirst(HttpHeaders.CACHE_CONTROL))
                .isEqualTo("no-store");
        Map<String, Object> body = body(response.response());
        assertThat(body).containsEntry("ok", true);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> result = (List<Map<String, Object>>) body.get("result");
        assertThat(result).hasSize(1);
        Map<String, Object> wire = result.getFirst();
        assertThat(wire).containsEntry("update_id", 5L);
        @SuppressWarnings("unchecked")
        Map<String, Object> message = (Map<String, Object>) wire.get("message");
        assertThat(message).containsEntry("message_id", sourceMessageId);
        assertThat(message).containsEntry("text", update.text());
        assertThat(message).containsEntry("date", update.date().getEpochSecond());
        @SuppressWarnings("unchecked")
        Map<String, Object> chat = (Map<String, Object>) message.get("chat");
        assertThat(chat).containsEntry("id", chatId).containsEntry("type", "direct");
        @SuppressWarnings("unchecked")
        Map<String, Object> from = (Map<String, Object>) message.get("from");
        assertThat(from).containsEntry("id", senderId).containsEntry("display_name", "Alice");
        @SuppressWarnings("unchecked")
        Map<String, Object> command = (Map<String, Object>) message.get("command");
        assertThat(command).containsEntry("name", "ping")
                .containsEntry("target_username", "test_bot")
                .containsEntry("arguments", "hello arg");

        // Offset ACK is only the explicit initial transaction argument; selection
        // itself never ACKs returned data.
        verify(delivery).acquirePollLease(botId, 4L, 3L, 0);
        verify(delivery, times(2)).captureCandidates(botId, 3L, 5);
        verify(delivery).releasePollLease(eq(botId), any());
    }

    @Test
    void exclusiveLeaseConflictAndStaleFinalStateMapToTypedErrors() {
        when(delivery.acquirePollLease(botId, 4L, null, 0))
                .thenThrow(ApiException.of(ApiErrorCode.BOT_POLL_CONFLICT,
                        "Another poll is already active for this bot"));
        assertThatThrownBy(() -> service.startPoll(principal, null, null, 0))
                .isInstanceOfSatisfying(ApiException.class, exception ->
                        assertThat(exception.getCode()).isEqualTo(ApiErrorCode.BOT_POLL_CONFLICT));
        verify(delivery).acquirePollLease(botId, 4L, null, 0);

        doReturn(new BotDeliveryRepository.PollLease(
                botId, UUID.randomUUID(), 4L, 7L, 0L, 0L))
                .when(delivery).acquirePollLease(botId, 4L, null, 0);
        doThrow(ApiException.of(ApiErrorCode.BOT_TOKEN_INVALID,
                "Bot token is not valid"))
                .when(delivery).finalCheck(eq(botId), eq(4L), eq(7L), any());
        BotPollingService.PollResponse.Immediate tokenStale =
                immediate(service.startPoll(principal, null, null, 0));
        assertThat(tokenStale.response().getStatusCode().value()).isEqualTo(401);
        assertThat(body(tokenStale.response()))
                .containsEntry("ok", false)
                .containsEntry("error_code", 401)
                .containsEntry("code", "BOT_TOKEN_INVALID");
        verify(delivery, times(1)).releasePollLease(eq(botId), any());

        doThrow(ApiException.of(ApiErrorCode.BOT_WEBHOOK_ACTIVE,
                "Bot is in webhook mode; polling is not available"))
                .when(delivery).finalCheck(eq(botId), eq(4L), eq(7L), any());
        BotPollingService.PollResponse.Immediate modeChanged =
                immediate(service.startPoll(principal, null, null, 0));
        assertThat(modeChanged.response().getStatusCode().value()).isEqualTo(409);
        assertThat(body(modeChanged.response())).containsEntry("code", "BOT_WEBHOOK_ACTIVE");
        verify(delivery, times(2)).releasePollLease(eq(botId), any());
    }

    // ------------------------------------------------------ waiting bounds

    @Test
    void waiterCapIsBoundedAtOneHundredAndReleasesRejectedLease() {
        when(delivery.acquirePollLease(any(), anyLong(), any(), anyInt()))
                .thenAnswer(invocation -> new BotDeliveryRepository.PollLease(
                        invocation.getArgument(0), UUID.randomUUID(),
                        invocation.getArgument(1), 0L, 0L, 0L));

        List<BotPollingService.PollResponse> responses = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            UUID otherBot = UUID.randomUUID();
            responses.add(service.startPoll(new BotPrincipal(otherBot, 1L),
                    null, null, 30));
        }
        assertThat(responses).allMatch(response ->
                response instanceof BotPollingService.PollResponse.Pending);
        assertThat(service.activeWaiters()).isEqualTo(100);

        BotPollingService.PollResponse.Immediate rejected = immediate(
                service.startPoll(principal, null, null, 30));
        assertThat(rejected.response().getStatusCode().value()).isEqualTo(503);
        assertThat(body(rejected.response()))
                .containsEntry("ok", false)
                .containsEntry("error_code", 503)
                .containsEntry("code", "BOT_DELIVERY_CAPACITY");
        verify(delivery).releasePollLease(eq(botId), any());
        assertThat(service.activeWaiters()).isEqualTo(100);
    }

    @Test
    void waiterWakesOnAfterCommitNotifierWithPrelockedMaterializationOrder() {
        BotDeliveryRepository.PollLease lease = new BotDeliveryRepository.PollLease(
                botId, UUID.randomUUID(), 4L, 9L, 0L, 0L);
        when(delivery.acquirePollLease(botId, 4L, null, 5)).thenReturn(lease);
        DeferredResult<ResponseEntity<Map<String, Object>>> deferred =
                pending(service.startPoll(principal, null, null, 5));
        assertThat(deferred.hasResult()).isFalse();

        BotUpdateMaterializer.MaterializedUpdate update = update(1L);
        stubSelected(update);
        service.notifyWaiters();

        await().atMost(Duration.ofSeconds(5)).until(deferred::hasResult);
        @SuppressWarnings("unchecked")
        ResponseEntity<Map<String, Object>> response =
                (ResponseEntity<Map<String, Object>>) deferred.getResult();
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(body(response)).containsEntry("ok", true);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> result =
                (List<Map<String, Object>>) body(response).get("result");
        assertThat(result).hasSize(1);
        assertThat(result.getFirst()).containsEntry("update_id", 1L);
        verify(delivery).releasePollLease(botId, lease.leaseId());

        var order = inOrder(users, admission, delivery, materializer);
        order.verify(users).lockForShareSorted(anyList());
        order.verify(admission).lockBotForShare(botId);
        order.verify(delivery).finalCheck(botId, 4L, 9L, lease.leaseId());
        order.verify(delivery).lockConversationsForShare(any());
        order.verify(materializer).materialize(botId, 1L);
    }

    @Test
    void scheduledDbRefreshCompletesWaiterWithoutNotifierAndTimeoutReleases() {
        when(delivery.acquirePollLease(botId, 4L, null, 5))
                .thenReturn(new BotDeliveryRepository.PollLease(
                        botId, UUID.randomUUID(), 4L, 9L, 0L, 0L));
        DeferredResult<ResponseEntity<Map<String, Object>>> deferred =
                pending(service.startPoll(principal, null, null, 5));

        BotUpdateMaterializer.MaterializedUpdate update = update(2L);
        stubSelected(update);
        await().atMost(Duration.ofSeconds(5)).until(deferred::hasResult);
        @SuppressWarnings("unchecked")
        ResponseEntity<Map<String, Object>> response =
                (ResponseEntity<Map<String, Object>>) deferred.getResult();
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        verify(delivery).releasePollLease(eq(botId), any());

        when(delivery.captureCandidates(eq(botId), anyLong(), anyInt())).thenReturn(List.of());
        when(delivery.acquirePollLease(botId, 4L, null, 1))
                .thenReturn(new BotDeliveryRepository.PollLease(
                        botId, UUID.randomUUID(), 4L, 9L, 0L, 0L));
        DeferredResult<ResponseEntity<Map<String, Object>>> timedOut =
                pending(service.startPoll(principal, null, null, 1));
        await().atMost(Duration.ofSeconds(5)).until(timedOut::hasResult);
        @SuppressWarnings("unchecked")
        ResponseEntity<Map<String, Object>> empty =
                (ResponseEntity<Map<String, Object>>) timedOut.getResult();
        assertThat(empty.getStatusCode().value()).isEqualTo(200);
        assertThat(body(empty)).containsEntry("ok", true);
        assertThat((List<?>) body(empty).get("result")).isEmpty();
        verify(delivery, times(2)).releasePollLease(eq(botId), any());
    }

    @Test
    void midWaitCredentialAndModeChangesCompleteWithTypedErrorAndRelease() {
        when(delivery.acquirePollLease(botId, 4L, null, 5))
                .thenReturn(new BotDeliveryRepository.PollLease(
                        botId, UUID.randomUUID(), 4L, 9L, 0L, 0L));
        DeferredResult<ResponseEntity<Map<String, Object>>> tokenWaiter =
                pending(service.startPoll(principal, null, null, 5));
        doThrow(ApiException.of(ApiErrorCode.BOT_TOKEN_INVALID,
                "Bot token is not valid"))
                .when(delivery).finalCheck(eq(botId), eq(4L), eq(9L), any());
        service.notifyWaiters();
        await().atMost(Duration.ofSeconds(5)).until(tokenWaiter::hasResult);
        @SuppressWarnings("unchecked")
        ResponseEntity<Map<String, Object>> unauthorized =
                (ResponseEntity<Map<String, Object>>) tokenWaiter.getResult();
        assertThat(unauthorized.getStatusCode().value()).isEqualTo(401);
        assertThat(body(unauthorized)).containsEntry("code", "BOT_TOKEN_INVALID");

        doReturn(new BotDeliveryRepository.FinalPollState(9L, "POLLING"))
                .when(delivery).finalCheck(eq(botId), eq(4L), eq(9L), any());
        doReturn(new BotDeliveryRepository.PollLease(
                botId, UUID.randomUUID(), 4L, 9L, 0L, 0L))
                .when(delivery).acquirePollLease(botId, 4L, null, 5);
        DeferredResult<ResponseEntity<Map<String, Object>>> modeWaiter =
                pending(service.startPoll(principal, null, null, 5));
        doThrow(ApiException.of(ApiErrorCode.BOT_DELIVERY_CHANGED,
                "Bot delivery configuration changed while polling"))
                .when(delivery).finalCheck(eq(botId), eq(4L), eq(9L), any());
        service.notifyWaiters();
        await().atMost(Duration.ofSeconds(5)).until(modeWaiter::hasResult);
        @SuppressWarnings("unchecked")
        ResponseEntity<Map<String, Object>> conflict =
                (ResponseEntity<Map<String, Object>>) modeWaiter.getResult();
        assertThat(conflict.getStatusCode().value()).isEqualTo(409);
        assertThat(body(conflict)).containsEntry("code", "BOT_DELIVERY_CHANGED");
        verify(delivery, times(2)).releasePollLease(eq(botId), any());
    }

    @Test
    void cleanupUsesBoundedTwoHundredLimitAndPollAdmissionRateLimitsAt120() {
        when(updates.cleanupExpired(200)).thenReturn(3);
        assertThat(service.cleanupExpiredUpdates()).isEqualTo(3);
        verify(updates).cleanupExpired(200);

        AtomicInteger allowed = new AtomicInteger();
        when(delivery.acquirePollLease(eq(botId), anyLong(), any(), anyInt()))
                .thenAnswer(invocation -> new BotDeliveryRepository.PollLease(
                        botId, UUID.randomUUID(), 4L, 9L, 0L, 0L));
        for (int i = 0; i < 120; i++) {
            BotPollingService.PollResponse.Immediate response =
                    immediate(service.startPoll(principal, null, null, 0));
            if (response.response().getStatusCode().value() == 200) {
                allowed.incrementAndGet();
            }
        }
        assertThat(allowed.get()).isEqualTo(120);
        assertThatThrownBy(() -> service.startPoll(principal, null, null, 0))
                .isInstanceOfSatisfying(ApiException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
                    assertThat(exception.getDetails()).containsKey("retryAfterSeconds");
                });
    }

    @Test
    void permanentlyIneligibleUpdatesAreDroppedWhileTransientErrorsStayPending() {
        when(delivery.acquirePollLease(botId, 4L, null, 0))
                .thenReturn(new BotDeliveryRepository.PollLease(
                        botId, UUID.randomUUID(), 4L, 9L, 0L, 0L));
        BotDeliveryRepository.PollCandidate deadSource = new BotDeliveryRepository.PollCandidate(
                10L, UUID.randomUUID(), UUID.randomUUID(), "GROUP", null);
        BotDeliveryRepository.PollCandidate deadChat = new BotDeliveryRepository.PollCandidate(
                11L, UUID.randomUUID(), UUID.randomUUID(), "GROUP", null);
        BotDeliveryRepository.PollCandidate transientUnavailable = new BotDeliveryRepository.PollCandidate(
                12L, UUID.randomUUID(), UUID.randomUUID(), "GROUP", null);
        BotDeliveryRepository.PollCandidate live = new BotDeliveryRepository.PollCandidate(
                13L, UUID.randomUUID(), UUID.randomUUID(), "GROUP", null);
        when(delivery.captureCandidates(eq(botId), anyLong(), anyInt()))
                .thenReturn(List.of(deadSource, deadChat, transientUnavailable, live));
        when(materializer.materialize(botId, 10L))
                .thenReturn(new BotUpdateMaterializer.MaterializeResult(
                        null, ApiErrorCode.BOT_SOURCE_NOT_FOUND, "missing"));
        when(materializer.materialize(botId, 11L))
                .thenReturn(new BotUpdateMaterializer.MaterializeResult(
                        null, ApiErrorCode.BOT_CHAT_UNAVAILABLE, "gone"));
        when(materializer.materialize(botId, 12L))
                .thenReturn(new BotUpdateMaterializer.MaterializeResult(
                        null, ApiErrorCode.BOT_UNAVAILABLE, "paused"));
        when(materializer.materialize(botId, 13L))
                .thenReturn(new BotUpdateMaterializer.MaterializeResult(
                        update(13L), null, null));

        BotPollingService.PollResponse.Immediate response =
                immediate(service.startPoll(principal, null, 10, 0));
        assertThat(response.response().getStatusCode().value()).isEqualTo(200);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> result = (List<Map<String, Object>>) body(response.response()).get("result");
        assertThat(result).hasSize(1);
        assertThat(result.getFirst()).containsEntry("update_id", 13L);

        verify(updates).dropReady(botId, 10L, "source_ineligible");
        verify(updates).dropReady(botId, 11L, "chat_unavailable");
        verify(updates, never()).dropReady(eq(botId), eq(12L), any());
        verify(updates, never()).dropReady(eq(botId), eq(13L), any());
    }

    @Test
    void deferredResultSetsExplicitTimeoutAndCompletesWithEmptyList() {
        when(delivery.acquirePollLease(botId, 4L, null, 10))
                .thenReturn(new BotDeliveryRepository.PollLease(
                        botId, UUID.randomUUID(), 4L, 9L, 0L, 0L));
        when(delivery.captureCandidates(eq(botId), anyLong(), anyInt())).thenReturn(List.of());
        DeferredResult<ResponseEntity<Map<String, Object>>> deferred =
                pending(service.startPoll(principal, null, null, 10));

        assertThat(deferred.getResult()).isNull();
        // Trigger Spring's registered timeout callback directly.
        Object timeoutHandler = org.springframework.test.util.ReflectionTestUtils.getField(
                deferred, "timeoutCallback");
        assertThat(timeoutHandler).isInstanceOf(Runnable.class);
        ((Runnable) timeoutHandler).run();

        assertThat(deferred.hasResult()).isTrue();
        @SuppressWarnings("unchecked")
        ResponseEntity<Map<String, Object>> empty =
                (ResponseEntity<Map<String, Object>>) deferred.getResult();
        assertThat(empty.getStatusCode().value()).isEqualTo(200);
        assertThat(body(empty)).containsEntry("ok", true);
        assertThat((List<?>) body(empty).get("result")).isEmpty();
        verify(delivery).releasePollLease(eq(botId), any());
    }
}
