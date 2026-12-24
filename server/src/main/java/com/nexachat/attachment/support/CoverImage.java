package com.nexachat.attachment.support;

import com.nexachat.common.util.MagicBytes;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
/** Web crops the source locally. Bound decoded pixels and discard all source metadata on the server. */
public final class CoverImage {
    public static final int MAX_BYTES = 2 * 1024 * 1024;

    private CoverImage() {}

    public static byte[] normalize(byte[] bytes) {
        return normalize(bytes, 1600, 640);
    }

    public static byte[] normalize(byte[] bytes, int maxWidth, int maxHeight) {
        if (!"image/jpeg".equals(MagicBytes.sniff(bytes))) {
            throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
        }
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var reader = ImageIO.getImageReadersByFormatName("JPEG").next();
            try {
                reader.setInput(input, true, true);
                if (reader.getWidth(0) > maxWidth || reader.getHeight(0) > maxHeight) {
                    throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
                }
                var image = reader.read(0);
                var output = new ByteArrayOutputStream();
                if (!ImageIO.write(image, "jpeg", output)) {
                    throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
                }
                return output.toByteArray();
            } finally {
                reader.dispose();
            }
        } catch (IOException | IllegalArgumentException invalid) {
            throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
        }
    }
}
