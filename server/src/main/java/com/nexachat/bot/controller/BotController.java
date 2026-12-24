package com.nexachat.bot.controller;


import com.nexachat.bot.support.BotCatalog;
import com.nexachat.bot.service.BotService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class BotController {
    private final BotService bots;
    public BotController(BotService bots) { this.bots = bots; }
    @GetMapping("/bots")
    public List<BotCatalog.BotDto> catalog(@AuthenticationPrincipal JwtPrincipal principal) {
        user(principal); return bots.catalog();
    }
    @GetMapping("/bots/discover")
    public BotService.BotPage discover(@AuthenticationPrincipal JwtPrincipal principal,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor) {
        user(principal);
        return bots.discover(q, limit, cursor);
    }
    @GetMapping("/conversations/{conversationId}/bots")
    public BotCatalog.ConversationBotsDto list(@AuthenticationPrincipal JwtPrincipal principal, @PathVariable UUID conversationId) {
        return bots.list(user(principal), conversationId);
    }
    @PutMapping("/conversations/{conversationId}/bots/{username}")
    public BotCatalog.ConversationBotsDto install(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable UUID conversationId, @PathVariable String username) {
        return bots.setInstalled(user(principal), conversationId, username, true);
    }
    @DeleteMapping("/conversations/{conversationId}/bots/{username}")
    public BotCatalog.ConversationBotsDto remove(@AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable UUID conversationId, @PathVariable String username) {
        return bots.setInstalled(user(principal), conversationId, username, false);
    }
    private static UUID user(JwtPrincipal principal) {
        if (principal == null) throw ApiException.of(ApiErrorCode.UNAUTHORIZED);
        return principal.userId();
    }
}
