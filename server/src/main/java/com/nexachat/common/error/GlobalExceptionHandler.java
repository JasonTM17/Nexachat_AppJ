package com.nexachat.common.error;

import com.nexachat.attachment.exception.RangeNotSatisfiableException;
import com.nexachat.call.exception.CallException;
import com.nexachat.common.dto.ErrorResponse;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import java.util.LinkedHashMap;
import java.util.Map;
/**
 * Renders every error in the uniform envelope
 * {@code {"error":{"code","message","details?"}}} (plan §10.1).
 *
 * <p>Stack traces are logged server-side but NEVER serialized to the client
 * (security table §13 — "Sensitive log"). Error codes and their HTTP status
 * come from {@link ApiErrorCode} — the single source of truth.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ErrorResponse> handleApi(ApiException ex) {
        ResponseEntity.BodyBuilder response = ResponseEntity.status(ex.getHttpStatus());
        Long retryAfterSeconds = retryAfterSeconds(ex);
        if (retryAfterSeconds != null) {
            response.header(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfterSeconds));
        }
        return response.body(ErrorResponse.of(ex));
    }

    /**
     * Mirrors a rate-limit {@code retryAfterSeconds} detail into the standard
     * HTTP {@code Retry-After} header, so a generic client (and any proxy) can
     * back off without parsing the envelope. Both 429 codes carry the header;
     * other errors never do.
     */
    private static Long retryAfterSeconds(ApiException ex) {
        if (ex.getCode() != ApiErrorCode.RATE_LIMITED
                && ex.getCode() != ApiErrorCode.SIGN_IN_LOCKED
                && ex.getCode() != ApiErrorCode.AI_BUSY) {
            return null;
        }
        Object value = ex.getDetails().get("retryAfterSeconds");
        if (value instanceof Number number && number.longValue() > 0) {
            return number.longValue();
        }
        return null;
    }

    @ExceptionHandler(CallException.class)
    public ResponseEntity<ErrorResponse> handleCall(CallException ex) {
        if (ex.getCode() == CallException.Code.RATE_LIMITED) {
            ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS);
            Long retryAfterSeconds = ex.getRetryAfterSeconds();
            if (retryAfterSeconds != null && retryAfterSeconds > 0) {
                response.header(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfterSeconds));
                return response.body(ErrorResponse.of(ApiErrorCode.RATE_LIMITED, ex.getMessage(),
                        Map.of("retryAfterSeconds", retryAfterSeconds)));
            }
            return response.body(ErrorResponse.of(ApiErrorCode.RATE_LIMITED, ex.getMessage()));
        }
        return switch (ex.getCode()) {
            case NOT_MEMBER -> ResponseEntity.status(HttpStatus.FORBIDDEN).body(ErrorResponse.of(
                    ApiErrorCode.NOT_MEMBER, ex.getMessage()));
            case BLOCKED -> ResponseEntity.status(HttpStatus.FORBIDDEN).body(ErrorResponse.of(
                    ApiErrorCode.BLOCKED, ex.getMessage()));
            case VALIDATION_FAILED -> ResponseEntity.badRequest().body(ErrorResponse.of(
                    ApiErrorCode.VALIDATION_FAILED, ex.getMessage()));
            case RATE_LIMITED -> throw new IllegalStateException("handled above");
            case CALL_NOT_FOUND -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(
                    ErrorResponse.of(ApiErrorCode.CALL_NOT_FOUND, ex.getMessage()));
            case CALL_STATE_INVALID -> ResponseEntity.status(HttpStatus.CONFLICT).body(
                    ErrorResponse.of(ApiErrorCode.CALL_STATE_INVALID, ex.getMessage()));
        };
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidation(MethodArgumentNotValidException ex) {
        // details = {field: first violation message}, insertion-ordered for a stable payload
        Map<String, Object> fieldErrors = new LinkedHashMap<>();
        for (FieldError fe : ex.getBindingResult().getFieldErrors()) {
            fieldErrors.putIfAbsent(fe.getField(), fe.getDefaultMessage());
        }
        return ResponseEntity.badRequest().body(ErrorResponse.of(
                ApiErrorCode.VALIDATION_FAILED, "Request validation failed", fieldErrors));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ErrorResponse> handleConstraintViolation(ConstraintViolationException ex) {
        Map<String, Object> violations = new LinkedHashMap<>();
        ex.getConstraintViolations().forEach(v ->
                violations.put(String.valueOf(v.getPropertyPath()), v.getMessage()));
        return ResponseEntity.badRequest().body(ErrorResponse.of(
                ApiErrorCode.VALIDATION_FAILED, "Request validation failed", violations));
    }

    /**
     * Spring 6.1+ method validation (constraints declared directly on
     * controller parameters) answers 400 instead of falling through to 500.
     */
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ErrorResponse> handleMethodValidation(HandlerMethodValidationException ex) {
        Map<String, Object> violations = new LinkedHashMap<>();
        ex.getParameterValidationResults().forEach(result -> {
            String name = result.getMethodParameter().getParameterName();
            String key = name == null ? "request" : name;
            result.getResolvableErrors().forEach(error -> violations.putIfAbsent(
                    key, error.getDefaultMessage() == null ? "invalid" : error.getDefaultMessage()));
        });
        ex.getCrossParameterValidationResults().forEach(error -> violations.putIfAbsent(
                "request", error.getDefaultMessage() == null ? "invalid" : error.getDefaultMessage()));
        return ResponseEntity.badRequest().body(ErrorResponse.of(
                ApiErrorCode.VALIDATION_FAILED, "Request validation failed", violations));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleUnreadable(HttpMessageNotReadableException ex) {
        return ResponseEntity.badRequest().body(ErrorResponse.of(
                ApiErrorCode.VALIDATION_FAILED, "Malformed or unreadable request body"));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ErrorResponse> handleMissingParam(MissingServletRequestParameterException ex) {
        return ResponseEntity.badRequest().body(ErrorResponse.of(
                ApiErrorCode.VALIDATION_FAILED, "Missing request parameter: " + ex.getParameterName()));
    }

    /**
     * A multipart request that omits its required part is a client error, not
     * an internal failure. Spring raises this before the controller runs, so
     * without this mapping the generic advice answered 500.
     */
    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ErrorResponse> handleMissingPart(MissingServletRequestPartException ex) {
        return ResponseEntity.badRequest().body(ErrorResponse.of(
                ApiErrorCode.VALIDATION_FAILED, "Missing request part: " + ex.getRequestPartName()));
    }

    /**
     * Malformed multipart framing (bad boundary, truncated body) is likewise a
     * client error; only the upload-size overflow has its own 413 mapping.
     */
    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<ErrorResponse> handleMultipart(MultipartException ex) {
        return ResponseEntity.badRequest().body(ErrorResponse.of(
                ApiErrorCode.VALIDATION_FAILED, "Malformed multipart request"));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorResponse> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return ResponseEntity.badRequest().body(ErrorResponse.of(
                ApiErrorCode.VALIDATION_FAILED, "Invalid value for parameter: " + ex.getName()));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ErrorResponse> handleNoResource(NoResourceFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse.of(
                ApiErrorCode.NOT_FOUND, "Resource not found"));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ErrorResponse> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).body(ErrorResponse.of(
                ApiErrorCode.METHOD_NOT_ALLOWED, "Method not allowed"));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ErrorResponse> handleMediaType(HttpMediaTypeNotSupportedException ex) {
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE).body(ErrorResponse.of(
                ApiErrorCode.UNSUPPORTED_MEDIA_TYPE, "Unsupported media type"));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ErrorResponse> handleUploadSize(MaxUploadSizeExceededException ex) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(ErrorResponse.of(
                ApiErrorCode.FILE_TOO_LARGE, "File exceeds the maximum allowed size"));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ErrorResponse> handleAccessDenied(AccessDeniedException ex) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ErrorResponse.of(
                ApiErrorCode.FORBIDDEN, "Access denied"));
    }

    /**
     * Unsatisfiable or malformed {@code Range} header: 416 with the standard
     * envelope, keeping the {@code Content-Range: bytes &#42;/size} header RFC 9110
     * expects so range-aware clients can resync.
     */
    @ExceptionHandler(RangeNotSatisfiableException.class)
    public ResponseEntity<ErrorResponse> handleRangeNotSatisfiable(RangeNotSatisfiableException ex) {
        return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .header(HttpHeaders.CONTENT_RANGE, "bytes */" + ex.getSizeBytes())
                .body(ErrorResponse.of(ex));
    }

    /**
     * KNOWN domain-validation failures (client input rejected by a domain
     * rule, e.g. phone normalization) keep the 400 contract. A plain
     * {@link IllegalArgumentException} is NOT handled here: it is a server-side
     * bug and falls through to {@link #handleGeneric} as 500 INTERNAL_ERROR.
     * Only the exception class is logged; its message may contain user input
     * (e.g. a rejected phone string).
     */
    @ExceptionHandler(ValidationException.class)
    public ResponseEntity<ErrorResponse> handleValidation(ValidationException ex) {
        log.warn("Domain validation rejected the request ({})", ex.getClass().getSimpleName());
        return ResponseEntity.badRequest().body(ErrorResponse.of(
                ApiErrorCode.VALIDATION_FAILED, "Invalid request"));
    }

    /**
     * Integrity violations that reach the advice are unexpected, so they keep
     * the generic 500 — but the constraint name is logged because the exception
     * message can embed the offending column values.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ErrorResponse> handleDataIntegrityViolation(DataIntegrityViolationException ex) {
        log.error("Unhandled data integrity violation (constraint={})", ConstraintNames.of(ex));
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(ErrorResponse.of(
                ApiErrorCode.INTERNAL_ERROR, "Internal server error"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleGeneric(Exception ex) {
        // Avoid exception messages and stack traces that may contain request data or SQL.
        log.error("Unhandled request exception ({})", ex.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(ErrorResponse.of(
                ApiErrorCode.INTERNAL_ERROR, "Internal server error"));
    }
}
