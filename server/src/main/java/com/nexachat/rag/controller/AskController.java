package com.nexachat.rag.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import com.nexachat.rag.dto.AskRequest;
import com.nexachat.rag.model.AskExecution;
import com.nexachat.rag.service.AskHistoryService;
import com.nexachat.rag.service.AskResponseWriter;
import com.nexachat.rag.service.AskService;
import com.nexachat.rag.support.AskHistoryReceiptCodec;
@RestController
@Profile("!test")
@RequestMapping("/api/v1/conversations")
public class AskController {

    private final AskService askService;
    private final AskResponseWriter responseWriter;
    private final AskHistoryService history;

    public AskController(AskService askService, AskResponseWriter responseWriter, AskHistoryService history) {
        this.askService = askService;
        this.responseWriter = responseWriter;
        this.history = history;
    }

    @PostMapping("/{conversationId}/ask")
    public void ask(
            @AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable UUID conversationId,
            @Valid @RequestBody AskRequest request,
            @RequestHeader(value = "Accept-Language", required = false) String acceptLanguage,
            HttpServletResponse response) throws IOException {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        AskExecution execution = askService.askForResponse(
                conversationId, principal.userId(), request, resolveLocale(acceptLanguage));
        responseWriter.write(principal.userId(), execution, response);
    }

    private static Locale resolveLocale(String acceptLanguage) {
        if (acceptLanguage == null || acceptLanguage.isBlank()) {
            return null;
        }
        try {
            List<Locale.LanguageRange> ranges = Locale.LanguageRange.parse(acceptLanguage);
            return ranges.isEmpty() ? null : Locale.forLanguageTag(ranges.getFirst().getRange());
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    @PostMapping("/{conversationId}/ask/history/validate")
    public ResponseEntity<HistoryValidation> validateHistory(
            @AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable UUID conversationId,
            @Valid @RequestBody HistoryRequest request) {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        var results = history.validate(principal.userId(), conversationId, request.receipts());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                new HistoryValidation(
                        results.stream().map(AskHistoryService.ValidationResult::valid).toList(),
                        results.stream().map(AskHistoryService.ValidationResult::reason).toList()));
    }

    public record HistoryRequest(
            @NotNull @Size(min = 1, max = 8)
            List<@NotBlank @Size(max = AskHistoryReceiptCodec.MAX_TOKEN_LENGTH) String> receipts) {
    }

    public record HistoryValidation(
            List<Boolean> valid,
            List<AskHistoryService.ValidationReason> reasons) {
    }
}
