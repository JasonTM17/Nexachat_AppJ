package com.nexachat.testutil;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.zip.CRC32;

/** A complete 16x16 RGBA image with no metadata. */
public final class FeedImageFixtures {
    private FeedImageFixtures() {}

    public static byte[] png() {
        return HexFormat.of().parseHex(
                "89504e470d0a1a0a0000000d49484452000000100000001008060000001ff3ff61"
                + "0000001249444154785e63601805a360148c020800000410000166c1640b"
                + "0000000049454e44ae426082");
    }

    /** Insert one ancillary chunk immediately before IEND. */
    public static byte[] addChunk(byte[] png, String tag, byte[] data) {
        var result = ByteBuffer.allocate(png.length + 12 + data.length);
        result.put(png, 0, png.length - 12).putInt(data.length);
        var crc = new CRC32();
        byte[] type = tag.getBytes(StandardCharsets.US_ASCII);
        crc.update(type);
        crc.update(data);
        return result.put(type).put(data).putInt((int) crc.getValue())
                .put(png, png.length - 12, 12).array();
    }
}
