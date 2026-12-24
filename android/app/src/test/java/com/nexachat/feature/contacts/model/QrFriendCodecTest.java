package com.nexachat.feature.contacts.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import org.junit.Test;
public final class QrFriendCodecTest {

    private static final String UUID_STR = "123e4567-e89b-12d3-a456-426614174000";

    @Test
    public void roundTripsCustomSchemeUri() {
        String encoded = QrFriendCodec.encodeUserUri(UUID_STR.toUpperCase());
        assertEquals("nexachat://user/" + UUID_STR, encoded);
        assertEquals(UUID_STR, QrFriendCodec.extractUserId(encoded));
    }

    @Test
    public void extractsFromShareUrlAndBareUuid() {
        assertEquals(UUID_STR, QrFriendCodec.extractUserId("https://nexachat.io.vn/user/" + UUID_STR + "?ref=qr"));
        assertEquals(UUID_STR, QrFriendCodec.extractUserId("  " + UUID_STR.toUpperCase() + "  "));
    }

    @Test
    public void rejectsForeignHostAndMalformedPayloads() {
        assertNull(QrFriendCodec.extractUserId(null));
        assertNull(QrFriendCodec.extractUserId(""));
        assertNull(QrFriendCodec.extractUserId("nexachat://join/abc123"));
        assertNull(QrFriendCodec.extractUserId("https://evil.example/user/" + UUID_STR));
        assertNull(QrFriendCodec.extractUserId("http://nexachat.io.vn/user/" + UUID_STR));
        assertNull(QrFriendCodec.extractUserId("nexachat://user/not-a-uuid"));
    }
}
