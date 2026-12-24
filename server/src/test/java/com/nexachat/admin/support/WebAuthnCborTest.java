package com.nexachat.admin.support;

import com.nexachat.testutil.WebAuthnTestFixtures;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;
class WebAuthnCborTest {

    @Test
    void decodesDefiniteLengthPrimitivesAndContainers() throws Exception {
        assertThat(WebAuthnCbor.decodeExact(new byte[]{0x00}, 64)).isEqualTo(0L);
        assertThat(WebAuthnCbor.decodeExact(new byte[]{0x17}, 64)).isEqualTo(23L);
        assertThat(WebAuthnCbor.decodeExact(new byte[]{0x18, 0x18}, 64)).isEqualTo(24L);
        assertThat(WebAuthnCbor.decodeExact(new byte[]{0x19, 0x03, (byte) 0xE8}, 64)).isEqualTo(1000L);
        assertThat(WebAuthnCbor.decodeExact(new byte[]{0x1A, 0x00, 0x01, 0x00, 0x00}, 64))
                .isEqualTo(65536L);
        assertThat(WebAuthnCbor.decodeExact(new byte[]{0x20}, 64)).isEqualTo(-1L);
        assertThat(WebAuthnCbor.decodeExact(new byte[]{0x38, 0x63}, 64)).isEqualTo(-100L);
        assertThat(WebAuthnCbor.decodeExact(WebAuthnTestFixtures.cbor("fmt"), 64)).isEqualTo("fmt");
        assertThat(WebAuthnCbor.decodeExact(new byte[]{0x40}, 64)).isEqualTo(new byte[0]);
        assertThat(WebAuthnCbor.decodeExact(new byte[]{(byte) 0xF4}, 64)).isEqualTo(false);
        assertThat(WebAuthnCbor.decodeExact(new byte[]{(byte) 0xF5}, 64)).isEqualTo(true);
        assertThat(WebAuthnCbor.decodeExact(new byte[]{(byte) 0xF6}, 64)).isNull();

        Map<Object, Object> source = new LinkedHashMap<>();
        source.put("k", List.of(1L, -7L, "text".getBytes()));
        source.put(3L, Map.of(-1L, 1L, -2L, new byte[32]));
        Object decoded = WebAuthnCbor.decodeExact(WebAuthnTestFixtures.cbor(source), 512);
        assertThat(decoded).isInstanceOf(Map.class);
        Map<?, ?> map = (Map<?, ?>) decoded;
        List<?> k = (List<?>) map.get("k");
        assertThat(k.get(0)).isEqualTo(1L);
        assertThat(k.get(1)).isEqualTo(-7L);
        assertThat(k.get(2)).isEqualTo("text".getBytes());
        assertThat(((Map<?, ?>) map.get(3L)).get(-1L)).isEqualTo(1L);
        assertThat(((Map<?, ?>) map.get(3L)).get(-2L)).isEqualTo(new byte[32]);
    }

    @Test
    void decodesNestedMapsAndArraysWithinDepthLimit() throws Exception {
        Object value = Map.of("fmt", "none", "attStmt", Map.of(), "authData", new byte[]{1, 2, 3});
        Map<?, ?> decoded = (Map<?, ?>) WebAuthnCbor.decodeExact(WebAuthnTestFixtures.cbor(value), 256);
        assertThat(decoded.get("fmt")).isEqualTo("none");
        assertThat(decoded.get("authData")).isEqualTo(new byte[]{1, 2, 3});

        Object nested = List.of(List.of(List.of(List.of(1L))));
        Object nestedDecoded = WebAuthnCbor.decodeExact(WebAuthnTestFixtures.cbor(nested), 256);
        assertThat(nestedDecoded).isEqualTo(List.of(List.of(List.of(List.of(1L)))));
    }

    @Test
    void decodePrefixReturnsConsumedBytesAndLeavesTrailingData() throws Exception {
        byte[] map = WebAuthnTestFixtures.cbor(Map.of(1L, 2L));
        byte[] combined = new byte[map.length + 2];
        System.arraycopy(map, 0, combined, 0, map.length);
        combined[map.length] = 0x01;
        combined[map.length + 1] = 0x02;
        WebAuthnCbor.Decoded decoded = WebAuthnCbor.decodePrefix(combined, 0, combined.length, 256);
        assertThat(decoded.consumed()).isEqualTo(map.length);
        assertThat(decoded.value()).isEqualTo(Map.of(1L, 2L));
    }

    @Test
    void rejectsMalformedIndefiniteTaggedAndUnsupportedCbor() {
        assertRejected(null, "Missing CBOR data", 16);
        assertRejected(new byte[0], "Missing CBOR data", 16);
        assertRejected(new byte[]{0x18}, "Truncated CBOR argument", 16);
        assertRejected(new byte[]{0x1A, 0x00, 0x01}, "Truncated CBOR argument", 16);
        assertRejected(new byte[]{0x43, 0x01, 0x02}, "Truncated CBOR byte string", 16);
        assertRejected(new byte[]{0x63, 0x61, 0x62}, "Truncated CBOR text string", 16);
        assertRejected(new byte[]{(byte) 0x9F, (byte) 0xFF}, "Indefinite-length CBOR is not supported", 16);
        assertRejected(new byte[]{0x1C}, "Reserved CBOR additional info", 16);
        assertRejected(new byte[]{(byte) 0xC0, 0x00}, "CBOR tags are not supported", 16);
        assertRejected(new byte[]{(byte) 0xFA, 0x00, 0x00, 0x00, 0x00}, "Unsupported CBOR simple value", 16);
        assertRejected(new byte[]{(byte) 0xF7}, "Unsupported CBOR simple value", 16);
        assertRejected(new byte[]{0x61, (byte) 0xFF}, "Invalid UTF-8 in CBOR text string", 16);
        assertRejected(new byte[]{0x1B, (byte) 0xFF, 0, 0, 0, 0, 0, 0, 0}, "CBOR integer out of range", 16);
        assertRejected(new byte[]{0x5B, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00},
                "CBOR length out of range", 16);
        assertRejected(new byte[]{0x01, 0x02}, "Trailing bytes after CBOR item", 16);
        assertRejected(new byte[]{0x44, 0x01, 0x02, 0x03, 0x04}, "CBOR payload exceeds size limit", 3);
    }

    @Test
    void rejectsDuplicateMapKeysAndOversizedContainers() {
        // map(2) { 1: 1, 1: 2 }
        byte[] duplicate = new byte[]{(byte) 0xA2, 0x01, 0x01, 0x01, 0x02};
        assertRejected(duplicate, "Duplicate CBOR map key", 64);

        // array(257) of zeros -> exceeds DEFAULT_MAX_ITEMS.
        List<Object> many = new ArrayList<>();
        for (int i = 0; i < 257; i++) {
            many.add(0L);
        }
        assertRejected(WebAuthnTestFixtures.cbor(many), "CBOR item count exceeds limit", 4096);

        // Nine nested arrays reach depth 9 > DEFAULT_MAX_DEPTH (8).
        Object deep = 0L;
        for (int i = 0; i < 10; i++) {
            deep = List.of(deep);
        }
        assertRejected(WebAuthnTestFixtures.cbor(deep), "CBOR nesting exceeds limit", 4096);
    }

    private static void assertRejected(byte[] data, String message, int maxBytes) {
        try {
            WebAuthnCbor.decodeExact(data, maxBytes);
            throw new AssertionError("Expected CBOR decode failure: " + message);
        } catch (WebAuthnCbor.DecodeException expected) {
            assertThat(expected.getMessage()).isEqualTo(message);
        }
    }
}
