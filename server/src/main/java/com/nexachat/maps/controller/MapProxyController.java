package com.nexachat.maps.controller;

import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.nexachat.maps.config.MapProxyProperties;
import com.nexachat.maps.service.MapProxyService;
/**
 * Same-origin read endpoints backing the web/desktop map. A disabled proxy
 * answers 404 (feature hidden, not an auth signal); otherwise every route
 * requires a signed-in session and a per-user rate budget. Upstream failures
 * degrade to 502/504 so clients fall back to the plain location card.
 */
@RestController
@RequestMapping("/api/v1/maps")
public class MapProxyController {

    private final MapProxyService service;
    private final MapProxyProperties props;
    private final RateLimitService rateLimit;

    public MapProxyController(MapProxyService service, MapProxyProperties props, RateLimitService rateLimit) {
        this.service = service;
        this.props = props;
        this.rateLimit = rateLimit;
    }

    @GetMapping("/tiles/{z}/{x}/{y}.png")
    public ResponseEntity<byte[]> tile(@AuthenticationPrincipal JwtPrincipal principal,
                                       @PathVariable int z,
                                       @PathVariable int x,
                                       @PathVariable int y) {
        if (!props.enabled()) return ResponseEntity.notFound().build();
        requireUserId(principal);
        if (!MapProxyService.isValidTile(z, x, y)) {
            return ResponseEntity.badRequest().build();
        }
        admit(principal, "tiles", props.tileRatePerMinute());
        try {
            byte[] png = service.fetchTile(z, x, y);
            return ResponseEntity.ok()
                    .contentType(MediaType.IMAGE_PNG)
                    .cacheControl(CacheControl.maxAge(Duration.ofSeconds(props.cacheTtlSeconds())).cachePublic())
                    .body(png);
        } catch (MapProxyService.MapProxyException ex) {
            return failure(ex);
        }
    }

    @GetMapping("/search")
    public ResponseEntity<?> search(@AuthenticationPrincipal JwtPrincipal principal,
                                    @RequestParam String q,
                                    @RequestParam(required = false) Integer limit) {
        if (!props.enabled()) return ResponseEntity.notFound().build();
        requireUserId(principal);
        if (!MapProxyService.isValidSearchQuery(q)) {
            return ResponseEntity.badRequest().build();
        }
        admit(principal, "search", props.geoRatePerMinute());
        try {
            List<Map<String, Object>> results = service.search(q, limit);
            return noStore(Map.of("results", results));
        } catch (MapProxyService.MapProxyException ex) {
            return failure(ex);
        }
    }

    @GetMapping("/reverse")
    public ResponseEntity<?> reverse(@AuthenticationPrincipal JwtPrincipal principal,
                                     @RequestParam double lat,
                                     @RequestParam double lon) {
        if (!props.enabled()) return ResponseEntity.notFound().build();
        requireUserId(principal);
        if (!MapProxyService.isValidCoordinate(lat, lon)) {
            return ResponseEntity.badRequest().build();
        }
        admit(principal, "reverse", props.geoRatePerMinute());
        try {
            return noStore(Map.of("address", service.reverse(lat, lon)));
        } catch (MapProxyService.MapProxyException ex) {
            return failure(ex);
        }
    }

    private UUID admit(JwtPrincipal principal, String bucket, long perMinute) {
        UUID userId = requireUserId(principal);
        RateLimitService.Consumption consumption =
                rateLimit.tryConsume("maps-" + bucket + "|user:" + userId, perMinute, Duration.ofMinutes(1));
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Rate limit exceeded, try again later",
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
        return userId;
    }

    private static ResponseEntity<Map<String, Object>> noStore(Map<String, Object> body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    private ResponseEntity<byte[]> failure(MapProxyService.MapProxyException ex) {
        return switch (ex.kind()) {
            case INVALID -> ResponseEntity.badRequest().build();
            case NOT_FOUND, DISABLED -> ResponseEntity.notFound().build();
            case TIMEOUT -> ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT).build();
            case RATE_LIMITED -> ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header("Retry-After", "1").build();
            case UPSTREAM -> ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
        };
    }

    private static UUID requireUserId(JwtPrincipal principal) {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        return principal.userId();
    }
}
