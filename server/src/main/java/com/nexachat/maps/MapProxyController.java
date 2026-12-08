package com.nexachat.maps;

import com.nexachat.auth.RateLimitService;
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

/**
 * Same-origin read endpoints backing the web/desktop map. Every route requires
 * a signed-in session and is disabled (404) unless {@code nexachat.maps.enabled}.
 * Upstream failures degrade to 502/504 so clients fall back to the plain
 * location card; rate limits return 429 with a Retry-After.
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
        UUID userId = admit(principal, "tiles", props.tileRatePerMinute());
        try {
            byte[] png = service.fetchTile(z, x, y);
            return ResponseEntity.ok()
                    .contentType(MediaType.IMAGE_PNG)
                    .cacheControl(CacheControl.maxAge(Duration.ofSeconds(props.cacheTtlSeconds())).cachePublic())
                    .body(png);
        } catch (MapProxyService.MapProxyException ex) {
            return failure(ex, userId);
        }
    }

    @GetMapping("/search")
    public ResponseEntity<?> search(@AuthenticationPrincipal JwtPrincipal principal,
                                    @RequestParam String q,
                                    @RequestParam(required = false) Integer limit) {
        UUID userId = admit(principal, "search", props.geoRatePerMinute());
        try {
            List<Map<String, Object>> results = service.search(q, limit);
            return ResponseEntity.ok(Map.of("results", results));
        } catch (MapProxyService.MapProxyException ex) {
            return failure(ex, userId);
        }
    }

    @GetMapping("/reverse")
    public ResponseEntity<?> reverse(@AuthenticationPrincipal JwtPrincipal principal,
                                     @RequestParam double lat,
                                     @RequestParam double lon) {
        UUID userId = admit(principal, "reverse", props.geoRatePerMinute());
        try {
            return ResponseEntity.ok(Map.of("address", service.reverse(lat, lon)));
        } catch (MapProxyService.MapProxyException ex) {
            return failure(ex, userId);
        }
    }

    private UUID admit(JwtPrincipal principal, String bucket, long perMinute) {
        if (!props.enabled()) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Maps proxy disabled");
        }
        UUID userId = requireUserId(principal);
        RateLimitService.Consumption consumption =
                rateLimit.tryConsume("maps-" + bucket + "|user:" + userId, perMinute, Duration.ofMinutes(1));
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Rate limit exceeded, try again later",
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
        return userId;
    }

    private ResponseEntity<byte[]> failure(MapProxyService.MapProxyException ex, UUID userId) {
        return switch (ex.kind()) {
            case INVALID -> ResponseEntity.badRequest().build();
            case NOT_FOUND -> ResponseEntity.notFound().build();
            case TIMEOUT -> ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT).build();
            case DISABLED -> ResponseEntity.notFound().build();
            case RATE_LIMITED, UPSTREAM -> ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
        };
    }

    private static UUID requireUserId(JwtPrincipal principal) {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        return principal.userId();
    }
}
