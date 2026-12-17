package com.nexachat.core.media;

/** Tiny ISO-BMFF fixture with a private tag and an independently checked media payload. */
public final class UploadVideoFixture {
    private UploadVideoFixture() {}

    public static byte[] original() {
        return new byte[] {
                0, 0, 0, 16, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm', 0, 0, 0, 0,
                0, 0, 0, 12, 'u', 'd', 't', 'a', 'G', 'P', 'S', '!',
                0, 0, 0, 12, 'm', 'd', 'a', 't', 1, 2, 3, 4
        };
    }

    public static byte[] sanitized() {
        return new byte[] {
                0, 0, 0, 16, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm', 0, 0, 0, 0,
                0, 0, 0, 12, 'f', 'r', 'e', 'e', 0, 0, 0, 0,
                0, 0, 0, 12, 'm', 'd', 'a', 't', 1, 2, 3, 4
        };
    }
}
