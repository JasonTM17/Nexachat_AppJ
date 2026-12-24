package com.nexachat.maps;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.dto.JwtPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.nexachat.maps.config.MapProxyProperties;
import com.nexachat.maps.controller.MapProxyController;
import com.nexachat.maps.service.MapProxyService;
/** B3-T5: Nominatim contention fails fast with 429 instead of sleeping Tomcat threads. */
public class MapProxyNoSleepTest {

    @Test
    public void secondUncachedNominatimCallWithinOneSecondFailsFastWithoutSleeping() {
        MapProxyProperties props = new MapProxyProperties(true, "https://tile.openstreetmap.org",
                "https://nominatim.openstreetmap.org", "NexaChat/1.0 (test)",
                3600, 327680, 16 * 1024 * 1024L, 600, 20);
        MapProxyService.Upstream okUpstream = (url, timeoutMs, maxBytes) -> new MapProxyService.Fetch(
                200, "{\"display_name\":\"Hanoi\"}".getBytes(StandardCharsets.UTF_8));
        long[] clock = {1_000L};
        MapProxyService service = new MapProxyService(props, new ObjectMapper(), okUpstream, () -> clock[0]);

        assertThat(service.reverse(21.0285, 105.8542)).isEqualTo("Hanoi");

        long startNs = System.nanoTime();
        assertThatThrownBy(() -> service.reverse(10.8231, 106.6297))
                .isInstanceOf(MapProxyService.MapProxyException.class)
                .extracting(e -> ((MapProxyService.MapProxyException) e).kind())
                .isEqualTo(MapProxyService.MapProxyException.Kind.RATE_LIMITED);
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        assertThat(elapsedMs).isLessThan(200L);

        MapProxyController controller = new MapProxyController(service, props, new RateLimitService());
        ResponseEntity<?> http = controller.reverse(new JwtPrincipal(UUID.randomUUID()), 10.0, 106.0);
        assertThat(http.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(http.getHeaders().getFirst("Retry-After")).isEqualTo("1");

        // After 1000ms elapses, the next request succeeds.
        clock[0] = 2_000L;
        assertThat(service.reverse(10.8231, 106.6297)).isEqualTo("Hanoi");
    }
}
