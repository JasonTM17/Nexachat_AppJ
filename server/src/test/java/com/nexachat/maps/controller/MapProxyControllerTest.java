package com.nexachat.maps.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import com.nexachat.maps.config.MapProxyProperties;
import com.nexachat.maps.service.MapProxyService;
public class MapProxyControllerTest {

    private static final byte[] PNG = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 1, 2, 3, 4, 5, 6, 7, 8};

    private JwtPrincipal principal() {
        return new JwtPrincipal(UUID.randomUUID(), null, null);
    }

    private static MapProxyProperties props(boolean enabled) {
        return new MapProxyProperties(enabled, null, null, "NexaChat/1.0 (test)", 3600, 327680, 8L * 1024 * 1024, 600, 20);
    }

    private static RateLimitService allowed() {
        RateLimitService rl = mock(RateLimitService.class);
        when(rl.tryConsume(any(), anyLong(), any())).thenReturn(new RateLimitService.Consumption(true, 0));
        return rl;
    }

    @Test
    public void disabledAnswersNotFoundWithoutTouchingRateLimit() {
        MapProxyService service = mock(MapProxyService.class);
        RateLimitService rl = mock(RateLimitService.class);
        MapProxyController controller = new MapProxyController(service, props(false), rl);
        assertThat(controller.tile(principal(), 1, 1, 1).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(controller.search(principal(), "x", null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(controller.reverse(principal(), 1, 1).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        verifyNoInteractions(rl);
    }

    @Test
    public void unauthenticatedRejectedWhenEnabled() {
        MapProxyController controller = new MapProxyController(mock(MapProxyService.class), props(true), allowed());
        assertThatThrownBy(() -> controller.tile(null, 1, 1, 1))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.UNAUTHORIZED);
    }

    @Test
    public void rateLimitedThrowsWithRetryAfter() {
        RateLimitService rl = mock(RateLimitService.class);
        when(rl.tryConsume(any(), anyLong(), any(Duration.class))).thenReturn(new RateLimitService.Consumption(false, 42));
        MapProxyController controller = new MapProxyController(mock(MapProxyService.class), props(true), rl);
        assertThatThrownBy(() -> controller.search(principal(), "cafe", null))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.RATE_LIMITED);
    }

    @Test
    public void tileSuccessReturnsPngAndSearchReturnsResults() {
        MapProxyService service = mock(MapProxyService.class);
        when(service.fetchTile(3, 4, 5)).thenReturn(PNG);
        when(service.search("cafe", 5)).thenReturn(List.of(Map.of("name", "Cafe")));
        MapProxyController controller = new MapProxyController(service, props(true), allowed());

        ResponseEntity<byte[]> tile = controller.tile(principal(), 3, 4, 5);
        assertThat(tile.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(tile.getBody()).isEqualTo(PNG);

        @SuppressWarnings("unchecked")
        ResponseEntity<Map<String, Object>> search = (ResponseEntity<Map<String, Object>>) controller.search(principal(), "cafe", 5);
        assertThat(search.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(search.getBody()).containsKey("results");
    }

    @Test
    public void upstreamFailureMapsToBadGateway() {
        MapProxyService service = mock(MapProxyService.class);
        when(service.fetchTile(1, 1, 1)).thenThrow(new MapProxyService.MapProxyException(
                MapProxyService.MapProxyException.Kind.UPSTREAM, "boom"));
        MapProxyController controller = new MapProxyController(service, props(true), allowed());
        assertThat(controller.tile(principal(), 1, 1, 1).getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
    }

    @Test
    public void invalidParamsReturnBadRequestBeforeConsumingRateLimit() {
        RateLimitService rl = mock(RateLimitService.class);
        MapProxyService service = mock(MapProxyService.class);
        MapProxyController controller = new MapProxyController(service, props(true), rl);
        assertThat(controller.tile(principal(), 25, 0, 0).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(controller.tile(principal(), 2, 4, 0).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(controller.search(principal(), "   ", null).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(controller.reverse(principal(), 91.0, 0.0).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(controller.reverse(principal(), Double.NaN, 0.0).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verifyNoInteractions(rl, service);
    }
}
