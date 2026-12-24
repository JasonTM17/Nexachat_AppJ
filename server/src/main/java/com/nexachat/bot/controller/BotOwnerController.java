package com.nexachat.bot.controller;


import com.nexachat.bot.service.BotOwnerService;
import com.nexachat.bot.dto.BotOwnerDtos;
import com.nexachat.bot.dto.BotOwnerDtos.CommandsDto;
import com.nexachat.bot.dto.BotOwnerDtos.CommandsRequest;
import com.nexachat.bot.dto.BotOwnerDtos.CreateBotRequest;
import com.nexachat.bot.dto.BotOwnerDtos.DeliveryDto;
import com.nexachat.bot.dto.BotOwnerDtos.FreshBotCredential;
import com.nexachat.bot.dto.BotOwnerDtos.OwnerBotDto;
import com.nexachat.bot.dto.BotOwnerDtos.OwnerBotPage;
import com.nexachat.bot.dto.BotOwnerDtos.PatchBotRequest;
import com.nexachat.bot.dto.BotOwnerDtos.WebhookRequest;
import com.nexachat.bot.dto.BotOwnerDtos.WebhookTestResultDto;
import com.nexachat.bot.delivery.BotWebhookService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;

/**
 * Owner-JWT bot management routes under {@code /api/v1/bots/me}. Responses are
 * no-store through {@code SecurityHeadersFilter}; only create/rotate return a
 * fresh raw token, and only as the first successful operation response.
 */
@RestController
@RequestMapping("/api/v1/bots/me")
public class BotOwnerController {

    private static final String IDEMPOTENCY_HEADER = "Idempotency-Key";

    private final BotOwnerService ownerService;
    private final BotWebhookService webhookService;

    public BotOwnerController(BotOwnerService ownerService, BotWebhookService webhookService) {
        this.ownerService = ownerService;
        this.webhookService = webhookService;
    }

    @GetMapping
    public OwnerBotPage list(@AuthenticationPrincipal JwtPrincipal principal,
                             @RequestParam(defaultValue = "20") int limit,
                             @RequestParam(required = false) String cursor) {
        return ownerService.listOwnBots(user(principal), limit, cursor);
    }

    @PostMapping
    public ResponseEntity<FreshBotCredential> create(
            @AuthenticationPrincipal JwtPrincipal principal,
            @RequestHeader(value = IDEMPOTENCY_HEADER, required = false) String idempotencyKey,
            HttpServletRequest request) {
        UUID operationId = parseOperationId(idempotencyKey);
        byte[] raw = readBody(request, BotOwnerDtos.MAX_GENERAL_BODY_BYTES);
        requireBody(raw);
        CreateBotRequest body = BotOwnerDtos.parseStrict(raw, CreateBotRequest.class);
        FreshBotCredential created = ownerService.createBot(user(principal), operationId, body);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @GetMapping("/{id}")
    public OwnerBotDto get(@AuthenticationPrincipal JwtPrincipal principal,
                           @PathVariable UUID id) {
        return ownerService.getOwnBot(user(principal), id);
    }

    @PatchMapping("/{id}")
    public OwnerBotDto update(@AuthenticationPrincipal JwtPrincipal principal,
                              @PathVariable UUID id,
                              HttpServletRequest request) {
        byte[] raw = readBody(request, BotOwnerDtos.MAX_GENERAL_BODY_BYTES);
        requireBody(raw);
        PatchBotRequest body = BotOwnerDtos.parseStrict(raw, PatchBotRequest.class);
        return ownerService.updateBot(user(principal), id, body);
    }

    @PutMapping("/{id}/commands")
    public CommandsDto replaceCommands(@AuthenticationPrincipal JwtPrincipal principal,
                                       @PathVariable UUID id,
                                       HttpServletRequest request) {
        byte[] raw = readBody(request, BotOwnerDtos.MAX_COMMAND_BODY_BYTES);
        requireBody(raw);
        CommandsRequest body = BotOwnerDtos.parseStrict(raw, CommandsRequest.class);
        return ownerService.replaceCommands(user(principal), id, body);
    }

    @PostMapping("/{id}/token/rotate")
    public FreshBotCredential rotateToken(
            @AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable UUID id,
            @RequestHeader(value = IDEMPOTENCY_HEADER, required = false) String idempotencyKey) {
        UUID operationId = parseOperationId(idempotencyKey);
        return ownerService.rotateToken(user(principal), id, operationId);
    }

    @DeleteMapping("/{id}/token")
    public OwnerBotDto revokeToken(@AuthenticationPrincipal JwtPrincipal principal,
                                   @PathVariable UUID id) {
        return ownerService.revokeToken(user(principal), id);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteBot(@AuthenticationPrincipal JwtPrincipal principal,
                                          @PathVariable UUID id) {
        ownerService.deleteBot(user(principal), id);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/{id}/webhook")
    public DeliveryDto putWebhook(@AuthenticationPrincipal JwtPrincipal principal,
                                  @PathVariable UUID id,
                                  HttpServletRequest request) {
        byte[] raw = readBody(request, BotOwnerDtos.MAX_GENERAL_BODY_BYTES);
        requireBody(raw);
        WebhookRequest body = BotOwnerDtos.parseStrict(raw, WebhookRequest.class);
        return webhookService.setOwnerWebhook(user(principal), id,
                new BotWebhookService.OwnerWebhookInput(body.url(), body.secretAction(),
                        body.secretToken(), Boolean.TRUE.equals(body.dropPendingUpdates())));
    }

    @DeleteMapping("/{id}/webhook")
    public DeliveryDto deleteWebhook(
            @AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable UUID id,
            @RequestParam(name = "dropPendingUpdates", defaultValue = "false")
            boolean dropPendingUpdates) {
        return webhookService.deleteOwnerWebhook(user(principal), id, dropPendingUpdates);
    }

    @GetMapping("/{id}/delivery")
    public DeliveryDto delivery(@AuthenticationPrincipal JwtPrincipal principal,
                                @PathVariable UUID id) {
        return webhookService.getOwnerDelivery(user(principal), id);
    }

    @PostMapping("/{id}/webhook/test")
    public WebhookTestResultDto testWebhook(@AuthenticationPrincipal JwtPrincipal principal,
                                            @PathVariable UUID id) {
        return webhookService.testOwnerWebhook(user(principal), id);
    }

    private static UUID user(JwtPrincipal principal) {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED);
        }
        return principal.userId();
    }

    private static UUID parseOperationId(String header) {
        if (header == null || header.isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Idempotency-Key header is required",
                    Map.of("field", IDEMPOTENCY_HEADER));
        }
        try {
            return UUID.fromString(header.trim());
        } catch (IllegalArgumentException invalid) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Idempotency-Key must be a UUID",
                    Map.of("field", IDEMPOTENCY_HEADER));
        }
    }

    private static byte[] readBody(HttpServletRequest request, int maxBytes) {
        try {
            return BotOwnerDtos.readBoundedBody(request, maxBytes);
        } catch (BotOwnerDtos.BodyTooLargeException tooLarge) {
            throw ApiException.of(ApiErrorCode.PAYLOAD_TOO_LARGE,
                    "Request body exceeds the maximum allowed size");
        } catch (IOException unreadable) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Malformed or unreadable request body");
        }
    }

    private static void requireBody(byte[] body) {
        if (body == null || body.length == 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Request body is required",
                    Map.of("field", "body"));
        }
    }
}
