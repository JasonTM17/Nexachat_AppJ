package com.nexachat.feed.support;

import com.nexachat.attachment.service.StorageService;
import com.nexachat.common.util.MagicBytes;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
/**
 * Refuse location-bearing metadata containers in new feed images, including
 * chunks past the sniff window. Walk framing only, never decode pixels,
 * decompress metadata, or allocate based on an untrusted chunk length.
 */
public final class FeedImageMetadata {
    private static final int MAX_SEGMENTS = 65_536;

    private FeedImageMetadata() {}

    /** Caller owns the stream and supplies the measured size of the immutable source. */
    public static void check(InputStream source, long size, String expectedMime) throws IOException {
        if (size > StorageService.MAX_FILE_SIZE_BYTES) {
            throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
        }
        var in = new DataInputStream(new BufferedInputStream(source, 16 * 1024));
        in.mark(64);
        String type = MagicBytes.sniff(in);
        in.reset();
        if (type == null || (expectedMime != null && !type.equals(expectedMime))) {
            throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
        }
        try {
            switch (type) {
                case "image/png" -> png(in, size);
                case "image/webp" -> webp(in, size);
                case "image/jpeg" -> jpeg(in, size);
                default -> throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
            }
            require(in.read() == -1);
        } catch (EOFException truncated) {
            throw invalid();
        }
    }

    // Android ExifMetadataScrubber retains the rotation needed to render a photo.
    // Accept exactly its little-endian TIFF, one SHORT tag, no offsets or extra data.
    private static void orientationOnly(DataInputStream in, long size, boolean prefix) throws IOException {
        if (size != (prefix ? 32 : 26)) throw metadata();
        if (prefix && (in.readInt() != 0x45786966 || in.readUnsignedShort() != 0)) throw metadata();
        if (in.readLong() != 0x49492a0008000000L || in.readLong() != 0x0100120103000100L
                || in.readUnsignedShort() != 0) throw metadata();
        int orientation = in.readUnsignedByte();
        if (orientation < 2 || orientation > 8 || in.readUnsignedByte() != 0
                || in.readUnsignedShort() != 0 || in.readInt() != 0) throw metadata();
    }

    private static void png(DataInputStream in, long size) throws IOException {
        require(in.readLong() == 0x89504e470d0a1a0aL);
        long left = size - 8;
        for (int n = 0; n < MAX_SEGMENTS; n++) {
            require(left >= 12);
            long length = Integer.toUnsignedLong(in.readInt());
            String tag = tag(in);
            require(length <= left - 12);
            switch (tag) {
                // Includes Adobe XMP, legacy raw EXIF/IPTC profiles and compressed text.
                case "eXIf" -> {
                    orientationOnly(in, length, false);
                    in.readInt(); // CRC
                }
                case "zxIf", "tEXt", "iTXt", "zTXt" -> throw metadata();
                case "IEND" -> {
                    require(left == 12);
                    in.readInt(); // CRC
                    return;
                }
                default -> in.skipNBytes(length + 4); // payload and CRC
            }
            left -= 12 + length;
        }
        throw invalid();
    }

    private static void webp(DataInputStream in, long size) throws IOException {
        require("RIFF".equals(tag(in)));
        require(Integer.reverseBytes(in.readInt()) == size - 8 && "WEBP".equals(tag(in)));
        long left = size - 12;
        for (int n = 0; left > 0; n++) {
            require(n < MAX_SEGMENTS && left >= 8);
            String tag = tag(in);
            if ("XMP ".equals(tag)) {
                throw metadata();
            }
            long length = Integer.toUnsignedLong(Integer.reverseBytes(in.readInt()));
            long padded = length + (length & 1L);
            require(padded <= left - 8);
            if ("EXIF".equals(tag)) {
                orientationOnly(in, length, true);
            } else if (padded > 0) {
                in.skipNBytes(padded - 1);
                in.readUnsignedByte(); // skipping alone can seek past EOF on a local file
            }
            left -= 8 + padded;
        }
        require(left == 0);
    }

    private static void jpeg(DataInputStream in, long size) throws IOException {
        require(in.readUnsignedShort() == 0xffd8);
        long left = size - 2;
        int segments = 0;
        boolean entropy = false;
        while (left > 0) {
            int value = in.readUnsignedByte();
            left--;
            if (value != 0xff) {
                require(entropy);
                continue;
            }
            int marker;
            do {
                require(left-- > 0);
                marker = in.readUnsignedByte();
            } while (marker == 0xff);
            // Byte stuffing and restart markers inside a scan are not new segments.
            if (entropy && (marker == 0 || marker >= 0xd0 && marker <= 0xd7)) {
                continue;
            }
            if (marker == 0xd9) {
                require(left == 0);
                return;
            }
            if (marker == 0xed || marker == 0xfe) {
                throw metadata(); // APP13 IPTC and comments
            }
            require(++segments <= MAX_SEGMENTS && left >= 2);
            int length = in.readUnsignedShort();
            if (marker == 0xe1 && length != 34) throw metadata();
            require(length >= 2 && length <= left);
            if (marker == 0xe1) {
                orientationOnly(in, length - 2, true);
            } else {
                in.skipNBytes(length - 2);
            }
            left -= length;
            // Progressive files may introduce more markers between or after scans.
            entropy = marker == 0xda;
        }
        throw invalid();
    }

    private static String tag(DataInputStream in) throws IOException {
        byte[] bytes = new byte[4];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.US_ASCII);
    }

    private static void require(boolean condition) {
        if (!condition) {
            throw invalid();
        }
    }

    private static ApiException invalid() {
        return ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid image structure");
    }

    private static ApiException metadata() {
        return ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Export the image without metadata before uploading");
    }
}
