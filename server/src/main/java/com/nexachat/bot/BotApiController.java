package com.nexachat.bot;

import com.nexachat.bot.dto.BotOwnerDtos;
import com.nexachat.bot.security.BotPrincipal;
import com.nexachat.common.error.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Isolated bot-API controller authenticated only by the
 * {@code X-NexaChat-Bot-Token} security chain. Every success and failure uses
 * the bot envelope {@code {ok, result}} / {@code {ok:false, error_code,
 * code, description}}. Inputs are POST JSON only and bounded before parsing.
 */
@RestController
@RequestMapping("/api/v1/bot-api")
public class BotApiController {

    private final BotOwnerService ownerService;
    private final BotRegistryRepository registry;

    public BotApiController(BotOwnerService ownerService, BotRegistryRepository registry) {
        this.ownerService = ownerService;
        this.registry = registry;
    }

    /** Empty-object request capsule: any supplied field is rejected by strict parsing. */
    private record EmptyRequest() {
    }

    @PostMapping("/getMe")
    public ResponseEntity<Map<String, Object>> getMe(@AuthenticationPrincipal BotPrincipal principal,
                                                     HttpServletRequest request) {
        if (principal == null) {
            return error(401, "BOT_TOKEN_INVALID", "Bot token is not valid");
        }
        if (!isJsonContentType(request.getContentType())) {
            return error(400, "VALIDATION_FAILED", "Only application/json requests are supported");
        }
        byte[] body;
        try {
            body = BotOwnerDtos.readBoundedBody(request, BotOwnerDtos.MAX_GENERAL_BODY_BYTES);
        } catch (BotOwnerDtos.BodyTooLargeException tooLarge) {
            return error(413, "PAYLOAD_TOO_LARGE", "Request body exceeds the maximum allowed size");
        } catch (IOException unreadable) {
            return error(400, "VALIDATION_FAILED", "Malformed or unreadable request body");
        }
        if (body.length > 0) {
            try {
                BotOwnerDtos.parseStrict(body, EmptyRequest.class);
            } catch (ApiException rejected) {
                return error(rejected.getHttpStatus(), rejected.getCode().getCode(),
                        rejected.getMessage());
            }
        }

        BotRegistryRepository.BotProfile profile;
        try {
            profile = ownerService.requireAvailableBotForApi(principal.botId());
        } catch (ApiException unavailable) {
            return error(unavailable.getHttpStatus(), unavailable.getCode().getCode(),
                    unavailable.getMessage());
        }

        List<Map<String, Object>> commands = new ArrayList<>();
        for (BotRegistryRepository.StoredCommand command : registry.commands(profile.id())) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("command", command.command());
            item.put("description", command.description());
            item.put("usage_suffix", command.usageSuffix() == null ? "" : command.usageSuffix());
            commands.add(item);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", profile.id());
        result.put("username", profile.username());
        result.put("display_name", profile.displayName());
        result.put("is_bot", true);
        result.put("commands", commands);

        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("ok", true);
        envelope.put("result", result);
        return ResponseEntity.ok(envelope);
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

    private static ResponseEntity<Map<String, Object>> error(int status, String code, String description) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", false);
        body.put("error_code", status);
        body.put("code", code);
        body.put("description", description);
        return ResponseEntity.status(status).body(body);
    }
}
