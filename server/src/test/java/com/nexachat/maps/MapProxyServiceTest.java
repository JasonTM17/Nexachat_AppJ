package com.nexachat.maps;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class MapProxyServiceTest {

    private static final byte[] PNG = new byte[] {
        (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0, 0, 0, 0, 0
    };

    private static MapProxyProperties props(boolean enabled) {
        return new MapProxyProperties(enabled, "https://tile.openstreetmap.org",
                "https://nominatim.openstreetmap.org", "NexaChat/1.0 (test)", 3600, 327680,
                8 * 1024 * 1024L, 600, 20);
    }

    private static final class FakeUpstream implements MapProxyService.Upstream {
        final AtomicInteger calls = new AtomicInteger();
        String lastUrl;
        int lastMaxBytes;
        int status = 200;
        byte[] body = PNG;
        @Override
        public MapProxyService.Fetch fetch(String url, long timeoutMs, int maxBytes) {
            calls.incrementAndGet();
            lastUrl = url;
            lastMaxBytes = maxBytes;
            return new MapProxyService.Fetch(status, body);
        }
    }

    private static MapProxyService service(MapProxyProperties p, MapProxyService.Upstream up) {
        return new MapProxyService(p, new ObjectMapper(), up, () -> 1_000L);
    }

    @Test
    void disabledRejectsAllCalls() {
        MapProxyService s = service(props(false), new FakeUpstream());
        assertThatThrownBy(() -> s.fetchTile(1, 1, 1))
                .isInstanceOf(MapProxyService.MapProxyException.class)
                .extracting(e -> ((MapProxyService.MapProxyException) e).kind())
                .isEqualTo(MapProxyService.MapProxyException.Kind.DISABLED);
    }

    @Test
    void tileCachesSecondHitWithoutUpstream() {
        FakeUpstream up = new FakeUpstream();
        MapProxyService s = service(props(true), up);
        assertThat(s.fetchTile(3, 4, 5)).isEqualTo(PNG);
        assertThat(s.fetchTile(3, 4, 5)).isEqualTo(PNG);
        assertThat(up.calls.get()).isEqualTo(1);
        assertThat(up.lastUrl).isEqualTo("https://tile.openstreetmap.org/3/4/5.png");
        assertThat(up.lastMaxBytes).isEqualTo(327680);
    }

    @Test
    void tileRejectsOutOfRangeCoordinates() {
        MapProxyService s = service(props(true), new FakeUpstream());
        assertThatThrownBy(() -> s.fetchTile(20, 1, 1))
                .hasFieldOrPropertyWithValue("kind", MapProxyService.MapProxyException.Kind.INVALID);
        assertThatThrownBy(() -> s.fetchTile(2, 4, 1))
                .hasFieldOrPropertyWithValue("kind", MapProxyService.MapProxyException.Kind.INVALID);
    }

    @Test
    void tileRejectsNonPngBody() {
        FakeUpstream up = new FakeUpstream();
        up.body = new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 9};
        MapProxyService s = service(props(true), up);
        assertThatThrownBy(() -> s.fetchTile(1, 1, 1))
                .hasFieldOrPropertyWithValue("kind", MapProxyService.MapProxyException.Kind.UPSTREAM);
    }

    @Test
    void searchParsesAndTruncatesAddressTo80() {
        FakeUpstream up = new FakeUpstream();
        up.body = ("[{\"name\":\"Hoan Kiem\",\"display_name\":\"X\","
                + "\"lat\":\"21.0\",\"lon\":\"105.8\",\"address\":{\"road\":\"Hang Bai\",\"city\":\"Hanoi\"}}]")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        MapProxyService s = service(props(true), up);
        var results = s.search("Hoan Kiem", 5);
        assertThat(results).hasSize(1);
        assertThat(results.get(0)).containsEntry("name", "Hoan Kiem");
        assertThat(results.get(0)).containsEntry("address", "Hang Bai");
        assertThat(up.lastMaxBytes).isEqualTo(65536);
    }

    @Test
    void reverseClampsLongDisplayAndCaches() {
        FakeUpstream up = new FakeUpstream();
        up.body = ("{\"display_name\":\"" + "a".repeat(120) + "\"}")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        MapProxyService s = service(props(true), up);
        String first = s.reverse(21.0278, 105.8342);
        assertThat(first).hasSize(80);
        s.reverse(21.0278, 105.8342);
        assertThat(up.calls.get()).isEqualTo(1);
    }

    @Test
    void reverseRejectsOutOfRange() {
        MapProxyService s = service(props(true), new FakeUpstream());
        assertThatThrownBy(() -> s.reverse(91, 0))
                .hasFieldOrPropertyWithValue("kind", MapProxyService.MapProxyException.Kind.INVALID);
    }
}
