package com.nexachat.bot.controller;


import com.nexachat.bot.repository.BotDeliveryRepository;
import com.nexachat.bot.service.BotOwnerService;
import com.nexachat.bot.service.BotPollingService;
import com.nexachat.bot.repository.BotRegistryRepository;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.bot.dto.BotApiDtos;
import com.nexachat.bot.dto.BotApiDtos.DeleteWebhookRequest;
import com.nexachat.bot.dto.BotApiDtos.EmptyRequest;
import com.nexachat.bot.dto.BotApiDtos.GetUpdatesRequest;
import com.nexachat.bot.dto.BotApiDtos.SendMessageRequest;
import com.nexachat.bot.dto.BotApiDtos.SetMyCommandsRequest;
import com.nexachat.bot.dto.BotApiDtos.SetWebhookRequest;
import com.nexachat.bot.dto.BotOwnerDtos;
import com.nexachat.bot.dto.BotOwnerDtos.CommandsRequest;
import com.nexachat.bot.dto.BotOwnerDtos.DeliveryDto;
import com.nexachat.bot.dto.BotOwnerDtos.OwnerCommandRequest;
import com.nexachat.bot.delivery.BotWebhookService;
import com.nexachat.bot.security.BotPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.message.service.MessageService;
import com.nexachat.message.dto.MessageResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Isolated bot-API controller authenticated only by the
 * {@code X-NexaChat-Bot-Token} security chain. Every success and failure uses
 * the snake_case bot envelope {@code {ok, result}} / {@code {ok:false,
 * error_code, code, description, parameters?}} and no-store caching. Inputs
 * are POST JSON only and bounded before parsing (64 KiB general, 512 KiB only
 * for the command-only setMyCommands body).
 */
@RestController
@RequestMapping("/api/v1/bot-api")
public class BotApiController {

    private static final long MUTATION_RATE_CAPACITY = 60;

    private final BotOwnerService ownerService;
    private final BotRegistryRepository registry;
    private final BotPollingService pollingService;
    private final MessageService messageService;
    private final BotDeliveryRepository delivery;
    private final RateLimitService rateLimitService;
    private final BotWebhookService webhookService;

    public BotApiController(BotOwnerService ownerService, BotRegistryRepository registry,
                            BotPollingService pollingService, MessageService messageService,
                            BotDeliveryRepository delivery, RateLimitService rateLimitService,
                            BotWebhookService webhookService) {
        this.ownerService = ownerService;
        this.registry = registry;
        this.pollingService = pollingService;
        this.messageService = messageService;
        this.delivery = delivery;
        this.rateLimitService = rateLimitService;
        this.webhookService = webhookService;
    }

    @PostMapping("/getMe")
    public ResponseEntity<Map<String, Object>> getMe(@AuthenticationPrincipal BotPrincipal principal,
                                                     HttpServletRequest request) {
        requirePrincipal(principal);
        readRequest(request, EmptyRequest.class, BotOwnerDtos.MAX_GENERAL_BODY_BYTES,
                new EmptyRequest(), false);

        BotRegistryRepository.BotProfile profile =
                ownerService.requireAvailableBotForApi(principal.botId());
        List<Map<String, Object>> commands = new ArrayList<>();
        for (BotRegistryRepository.StoredCommand command : registry.commands(profile.id())) {
            commands.add(commandMap(command));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", profile.id());
        result.put("username", profile.username());
        result.put("display_name", profile.displayName());
        result.put("is_bot", true);
        result.put("commands", commands);
        return BotApiDtos.success(result);
    }

    @PostMapping("/getUpdates")
    public Object getUpdates(@AuthenticationPrincipal BotPrincipal principal,
                             HttpServletRequest request) {
        requirePrincipal(principal);
        GetUpdatesRequest body = readRequest(request, GetUpdatesRequest.class,
                BotOwnerDtos.MAX_GENERAL_BODY_BYTES, new GetUpdatesRequest(null, null, null), false);
        BotPollingService.PollResponse response = pollingService.startPoll(principal,
                body.offset(), body.limit(), body.timeout());
        return switch (response) {
            case BotPollingService.PollResponse.Immediate immediate -> immediate.response();
            case BotPollingService.PollResponse.Pending pending -> pending.deferred();
        };
    }

    @PostMapping("/sendMessage")
    public ResponseEntity<Map<String, Object>> sendMessage(
            @AuthenticationPrincipal BotPrincipal principal, HttpServletRequest request) {
        requirePrincipal(principal);
        SendMessageRequest body = readRequest(request, SendMessageRequest.class,
                BotOwnerDtos.MAX_GENERAL_BODY_BYTES, null, true);
        if (body.chatId() == null || body.text() == null || body.sourceUpdateId() == null
                || body.replyToMessageId() == null || body.clientMessageId() == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "chat_id, text, source_update_id, reply_to_message_id and client_message_id are required");
        }
        // Verify availability before committing the send (and re-checked under
        // lock inside MessageService.sendExternalBotMessage); read the profile
        // non-failing after commit so a concurrent disable cannot turn a
        // committed message send into a spurious 403.
        BotRegistryRepository.BotProfile preProfile =
                ownerService.requireAvailableBotForApi(principal.botId());
        enforceMutationLimit(principal);
        MessageService.SendResult sent = messageService.sendExternalBotMessage(
                new MessageService.ExternalBotSend(principal.botId(),
                        principal.credentialGeneration(), body.chatId(), body.clientMessageId(),
                        body.text(), body.replyToMessageId(), body.sourceUpdateId()));
        BotRegistryRepository.BotProfile profile =
                registry.findById(principal.botId()).orElse(preProfile);
        MessageResponse message = sent.message();

        Map<String, Object> chat = new LinkedHashMap<>();
        chat.put("id", message.conversationId());
        chat.put("type", delivery.chatType(message.conversationId()));

        Map<String, Object> from = new LinkedHashMap<>();
        from.put("id", profile.id());
        from.put("is_bot", true);
        from.put("username", profile.username());
        from.put("display_name", profile.displayName());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("message_id", message.id());
        result.put("chat", chat);
        result.put("from", from);
        result.put("date", message.createdAt() == null ? 0L : message.createdAt().getEpochSecond());
        result.put("text", message.content());
        result.put("reply_to_message_id", message.replyToId());
        result.put("seq", message.seq());
        return BotApiDtos.success(result);
    }

    @PostMapping("/setMyCommands")
    public ResponseEntity<Map<String, Object>> setMyCommands(
            @AuthenticationPrincipal BotPrincipal principal, HttpServletRequest request) {
        requirePrincipal(principal);
        SetMyCommandsRequest body = readRequest(request, SetMyCommandsRequest.class,
                BotOwnerDtos.MAX_COMMAND_BODY_BYTES, null, true);
        enforceMutationLimit(principal);
        List<OwnerCommandRequest> commands = null;
        if (body.commands() != null) {
            commands = new ArrayList<>(body.commands().size());
            for (BotApiDtos.ApiCommand command : body.commands()) {
                commands.add(command == null ? null : new OwnerCommandRequest(
                        command.command(), command.description(), command.usageSuffix()));
            }
        }
        ownerService.replaceCommandsForBot(principal.botId(), principal.credentialGeneration(),
                new CommandsRequest(commands));
        return BotApiDtos.success(true);
    }

    @PostMapping("/getMyCommands")
    public ResponseEntity<Map<String, Object>> getMyCommands(
            @AuthenticationPrincipal BotPrincipal principal, HttpServletRequest request) {
        requirePrincipal(principal);
        readRequest(request, EmptyRequest.class, BotOwnerDtos.MAX_GENERAL_BODY_BYTES,
                new EmptyRequest(), false);
        List<BotRegistryRepository.StoredCommand> stored =
                ownerService.commandsForBot(principal.botId(), principal.credentialGeneration());
        List<Map<String, Object>> result = new ArrayList<>(stored.size());
        for (BotRegistryRepository.StoredCommand command : stored) {
            result.add(commandMap(command));
        }
        return BotApiDtos.success(result);
    }

    @PostMapping("/deleteMyCommands")
    public ResponseEntity<Map<String, Object>> deleteMyCommands(
            @AuthenticationPrincipal BotPrincipal principal, HttpServletRequest request) {
        requirePrincipal(principal);
        readRequest(request, EmptyRequest.class, BotOwnerDtos.MAX_GENERAL_BODY_BYTES,
                new EmptyRequest(), false);
        enforceMutationLimit(principal);
        ownerService.deleteCommandsForBot(principal.botId(), principal.credentialGeneration());
        return BotApiDtos.success(true);
    }

    @PostMapping("/setWebhook")
    public ResponseEntity<Map<String, Object>> setWebhook(
            @AuthenticationPrincipal BotPrincipal principal, HttpServletRequest request) {
        requirePrincipal(principal);
        SetWebhookRequest body = readRequest(request, SetWebhookRequest.class,
                BotOwnerDtos.MAX_GENERAL_BODY_BYTES, null, true);
        enforceMutationLimit(principal);
        webhookService.setBotWebhook(principal.botId(), principal.credentialGeneration(),
                new BotWebhookService.BotWebhookInput(body.url(), body.secretToken(),
                        Boolean.TRUE.equals(body.dropPendingUpdates())));
        return BotApiDtos.success(true);
    }

    @PostMapping("/deleteWebhook")
    public ResponseEntity<Map<String, Object>> deleteWebhook(
            @AuthenticationPrincipal BotPrincipal principal, HttpServletRequest request) {
        requirePrincipal(principal);
        DeleteWebhookRequest body = readRequest(request, DeleteWebhookRequest.class,
                BotOwnerDtos.MAX_GENERAL_BODY_BYTES, new DeleteWebhookRequest(null), false);
        enforceMutationLimit(principal);
        webhookService.deleteBotWebhook(principal.botId(), principal.credentialGeneration(),
                Boolean.TRUE.equals(body.dropPendingUpdates()));
        return BotApiDtos.success(true);
    }

    @PostMapping("/getWebhookInfo")
    public ResponseEntity<Map<String, Object>> getWebhookInfo(
            @AuthenticationPrincipal BotPrincipal principal, HttpServletRequest request) {
        requirePrincipal(principal);
        readRequest(request, EmptyRequest.class, BotOwnerDtos.MAX_GENERAL_BODY_BYTES,
                new EmptyRequest(), false);
        DeliveryDto deliveryState = webhookService.getBotWebhookInfo(
                principal.botId(), principal.credentialGeneration());
        Map<String, Object> result = new LinkedHashMap<>();
        boolean webhook = "WEBHOOK".equals(deliveryState.mode());
        result.put("url", webhook && deliveryState.url() != null ? deliveryState.url() : "");
        result.put("pending_update_count", deliveryState.pendingUpdateCount());
        result.put("max_connections", 1);
        if (deliveryState.lastErrorAt() != null) {
            result.put("last_error_date", deliveryState.lastErrorAt().getEpochSecond());
        }
        if (deliveryState.lastErrorCode() != null) {
            result.put("last_error_message", deliveryState.lastErrorCode());
        }
        result.put("secret_configured", deliveryState.secretConfigured());
        result.put("generation", deliveryState.generation());
        return BotApiDtos.success(result);
    }

    /**
     * Exact method rejection: every Bot API method is POST-only. Non-POST
     * requests to known paths get the bot envelope instead of the human error
     * shape.
     */
    @RequestMapping(value = {"/getMe", "/getUpdates", "/sendMessage", "/setMyCommands",
            "/getMyCommands", "/deleteMyCommands", "/setWebhook", "/deleteWebhook",
            "/getWebhookInfo"},
            method = {RequestMethod.GET, RequestMethod.HEAD, RequestMethod.PUT,
                    RequestMethod.PATCH, RequestMethod.DELETE, RequestMethod.OPTIONS,
                    RequestMethod.TRACE})
    public ResponseEntity<Map<String, Object>> rejectMethod() {
        return BotApiDtos.errorResponse(405, "METHOD_NOT_ALLOWED", "Method not allowed");
    }

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Map<String, Object>> handleApi(ApiException exception) {
        return BotApiDtos.errorResponse(exception);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<Map<String, Object>> handleMethodNotSupported(
            HttpRequestMethodNotSupportedException exception) {
        return BotApiDtos.errorResponse(405, "METHOD_NOT_ALLOWED", "Method not allowed");
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<Map<String, Object>> handleMediaTypeNotSupported(
            HttpMediaTypeNotSupportedException exception) {
        return BotApiDtos.errorResponse(415, "UNSUPPORTED_MEDIA_TYPE", "Unsupported media type");
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> handleUnreadable(
            HttpMessageNotReadableException exception) {
        return BotApiDtos.errorResponse(400, "VALIDATION_FAILED",
                "Malformed or unreadable request body");
    }

    private void enforceMutationLimit(BotPrincipal principal) {
        RateLimitService.Consumption consumption = rateLimitService.tryConsume(
                "bot-api:mutation:" + principal.botId(), MUTATION_RATE_CAPACITY,
                Duration.ofMinutes(1));
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Too many bot requests",
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
    }

    private static void requirePrincipal(BotPrincipal principal) {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.BOT_TOKEN_INVALID, "Bot token is not valid");
        }
    }

    private static Map<String, Object> commandMap(BotRegistryRepository.StoredCommand command) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("command", command.command());
        item.put("description", command.description());
        item.put("usage_suffix", command.usageSuffix() == null ? "" : command.usageSuffix());
        return item;
    }

    private static <T> T readRequest(HttpServletRequest request, Class<T> type, int maxBytes,
                                     T emptyValue, boolean bodyRequired) {
        if (!isJsonContentType(request.getContentType())) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Only application/json requests are supported");
        }
        byte[] body;
        try {
            body = BotOwnerDtos.readBoundedBody(request, maxBytes);
        } catch (BotOwnerDtos.BodyTooLargeException tooLarge) {
            throw ApiException.of(ApiErrorCode.PAYLOAD_TOO_LARGE,
                    "Request body exceeds the maximum allowed size");
        } catch (IOException unreadable) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Malformed or unreadable request body");
        }
        if (body.length == 0) {
            if (bodyRequired) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Request body is required",
                        Map.of("field", "body"));
            }
            return emptyValue;
        }
        return BotOwnerDtos.parseStrict(body, type);
    }

    private static boolean isJsonContentType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return true;
        }
        String base = contentType.toLowerCase(Locale.ROOT);
        int semicolon = base.indexOf(';');
        if (semicolon >= 0) {
            base = base.substring(0, semicolon).trim();
        }
        return base.equals("application/json") || base.endsWith("+json");
    }
}
