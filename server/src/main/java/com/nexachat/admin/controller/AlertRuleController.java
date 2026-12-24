package com.nexachat.admin.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.config.support.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.nexachat.admin.dto.AlertRuleRow;
import com.nexachat.admin.service.AlertRuleService;
import com.nexachat.admin.support.AdminGuard;
/** Alert-rule administration ({@code /api/v1/admin/rules**}). */
@RestController
@RequestMapping("/api/v1/admin/rules")
public class AlertRuleController {

    private final AlertRuleService service;
    private final ClientIpResolver clientIpResolver;
    private final ObjectMapper objectMapper;

    public AlertRuleController(AlertRuleService service, ClientIpResolver clientIpResolver) {
        this.service = service;
        this.clientIpResolver = clientIpResolver;
        this.objectMapper = new ObjectMapper();
    }

    public record RuleRequest(@NotBlank @Size(max = 200) String name,
                              @NotBlank String category,
                              @NotBlank String severity,
                              @NotBlank String patternType,
                              @Size(max = 200) String pattern,
                              @Size(max = 8) String locale,
                              @Size(max = 500) String description,
                              Boolean enabled,
                              @Size(max = 500) String reason) {
    }

    public record RulePatch(@Size(max = 200) String name,
                            String category,
                            String severity,
                            String patternType,
                            @Size(max = 200) String pattern,
                            @Size(max = 8) String locale,
                            @Size(max = 500) String description,
                            Boolean enabled,
                            @Size(max = 500) String reason) {
    }

    /**
     * Optional DELETE justification. The front-end rule console requires a
     * reason on every delete; {@code required = false} keeps body-less
     * deletes (curl, older clients) working exactly as before.
     */
    public record RuleDeleteRequest(@Size(max = 500) String reason) {
    }

    public record TestRequest(@NotBlank String patternType,
                              @Size(max = 200) String pattern,
                              @Size(max = 4000) String sampleText) {
    }

    @GetMapping
    public List<AlertRuleRow> list() {
        AdminGuard.requireStaff();
        return service.list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AlertRuleRow create(@Valid @RequestBody RuleRequest body,
                               HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        return service.create(body.name(), body.category(), body.severity(), body.patternType(),
                body.pattern(), body.locale(), body.description(), body.enabled(),
                body.reason(),
                actor.userId(), AdminGuard.role(), clientIp(request));
    }

    @PatchMapping("/{ruleId}")
    public AlertRuleRow update(@PathVariable UUID ruleId,
                               @Valid @RequestBody RulePatch body,
                               HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        return service.update(ruleId, body.name(), body.category(), body.severity(),
                body.patternType(), body.pattern(), body.locale(), body.description(),
                body.enabled(), body.reason(),
                actor.userId(), AdminGuard.role(), clientIp(request));
    }

    /**
     * The DELETE body is parsed inside the handler (not via {@code @RequestBody}):
     * Spring would resolve the optional body during argument resolution and a
     * malformed {@code Content-Type} would surface as an unhandled
     * {@code InvalidMediaTypeException} (500) before this method ever runs.
     * Here a body shipped with a non-JSON — or unparseable — content type fails
     * fast with the shared advice's 415.
     */
    @DeleteMapping("/{ruleId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID ruleId,
                       HttpServletRequest request) throws HttpMediaTypeNotSupportedException {
        RuleDeleteRequest body = readOptionalDeleteBody(request);
        JwtPrincipal actor = AdminGuard.requireStaff();
        service.delete(ruleId, body == null ? null : body.reason(),
                actor.userId(), AdminGuard.role(), clientIp(request));
    }

    /** Live pattern preview for the rule editor; staff-scoped, no writes. */
    @PostMapping("/test")
    public Map<String, Object> test(@Valid @RequestBody TestRequest body) {
        AdminGuard.requireStaff();
        return service.test(body.patternType(), body.pattern(), body.sampleText());
    }

    private String clientIp(HttpServletRequest request) {
        return clientIpResolver.rateLimitClientIp(request);
    }

    private static final int MAX_DELETE_BODY_CHARS = 65_536;

    /**
     * The DELETE body is optional, so Spring does not reject a body sent with a
     * non-JSON content type on its own (an unreadable optional body resolves to
     * {@code null}). A client that shipped a reason with the wrong content type
     * would get a silent {@code reason=null} delete, so fail fast with the same
     * {@link HttpMediaTypeNotSupportedException} the shared advice maps to 415.
     * A syntactically invalid {@code Content-Type} value itself throws
     * {@link InvalidMediaTypeException} while parsing — mapped to the same 415.
     */
    private static void requireJsonContentType(HttpServletRequest request)
            throws HttpMediaTypeNotSupportedException {
        String contentType = request.getContentType();
        final boolean json;
        try {
            json = contentType != null
                    && MediaType.parseMediaType(contentType)
                            .isCompatibleWith(MediaType.APPLICATION_JSON);
        } catch (InvalidMediaTypeException invalidMediaType) {
            throw new HttpMediaTypeNotSupportedException(
                    contentType, List.of(MediaType.APPLICATION_JSON));
        }
        if (!json) {
            throw new HttpMediaTypeNotSupportedException(contentType, List.of(MediaType.APPLICATION_JSON));
        }
    }

    private static String readBoundedBody(HttpServletRequest request) throws IOException {
        var reader = request.getReader();
        StringBuilder sb = new StringBuilder();
        char[] buf = new char[4096];
        int total = 0;
        int read;
        while ((read = reader.read(buf)) != -1) {
            total += read;
            if (total > MAX_DELETE_BODY_CHARS) {
                throw new ApiException(ApiErrorCode.VALIDATION_FAILED, "Request body too large");
            }
            sb.append(buf, 0, read);
        }
        return sb.toString();
    }

    /** Reads and validates the optional JSON delete body (including chunked requests); {@code null} when absent/blank. */
    private RuleDeleteRequest readOptionalDeleteBody(HttpServletRequest request)
            throws HttpMediaTypeNotSupportedException {
        if (request.getContentLengthLong() == 0) {
            return null;
        }
        final String raw;
        try {
            raw = readBoundedBody(request);
        } catch (IOException failure) {
            throw new ApiException(ApiErrorCode.VALIDATION_FAILED, "Could not read the request body");
        }
        if (raw.isBlank()) {
            if (request.getContentLengthLong() > 0) {
                requireJsonContentType(request);
            }
            return null;
        }
        requireJsonContentType(request);
        final RuleDeleteRequest parsed;
        try {
            parsed = objectMapper.readValue(raw, RuleDeleteRequest.class);
        } catch (JsonProcessingException malformed) {
            throw new ApiException(ApiErrorCode.VALIDATION_FAILED, "Malformed or unreadable request body");
        }
        if (parsed != null && parsed.reason() != null && parsed.reason().length() > 500) {
            throw new ApiException(ApiErrorCode.VALIDATION_FAILED, "reason must be at most 500 characters");
        }
        return parsed;
    }
}
