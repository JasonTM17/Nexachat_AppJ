package com.nexachat.feature.contacts.model;

import android.graphics.Bitmap;
import android.graphics.Color;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.EncodeHintType;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.Result;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.net.URI;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
/**
 * Encodes and parses NexaChat friend QR payloads ({@code nexachat://user/<uuid>}
 * and {@code https://nexachat.io.vn/user/<uuid>}) without any Play Services
 * runtime dependency (R4).
 */
public final class QrFriendCodec {

    public static final String CUSTOM_SCHEME = "nexachat";
    public static final String USER_HOST = "user";
    public static final String HTTPS_SHARE_BASE = "https://nexachat.io.vn/user/";
    private static final String ALLOWED_HTTPS_HOST = "nexachat.io.vn";

    private QrFriendCodec() {
    }

    /** Formats a canonical custom-scheme QR payload for {@code userId}. */
    @NonNull
    public static String encodeUserUri(@NonNull String userId) {
        UUID parsed = UUID.fromString(userId.trim());
        return CUSTOM_SCHEME + "://" + USER_HOST + "/" + parsed;
    }

    /** Formats a shareable web link encoding {@code userId}. */
    @NonNull
    public static String shareUserUrl(@NonNull String userId) {
        UUID parsed = UUID.fromString(userId.trim());
        return HTTPS_SHARE_BASE + parsed;
    }

    /**
     * Extracts and validates a NexaChat user UUID from a QR payload or deep link,
     * rejecting malformed, non-UUID, or foreign-host URLs.
     */
    @Nullable
    public static String extractUserId(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String candidate = null;
        if (trimmed.startsWith(CUSTOM_SCHEME + "://")
                || trimmed.startsWith("https://")
                || trimmed.startsWith("http://")) {
            URI uri;
            try {
                uri = URI.create(trimmed);
            } catch (IllegalArgumentException ignored) {
                return null;
            }
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            String path = uri.getPath() == null ? "" : uri.getPath();
            if (CUSTOM_SCHEME.equals(scheme) && USER_HOST.equals(host)) {
                candidate = trimLeadingSlash(path);
            } else if ("https".equals(scheme) && ALLOWED_HTTPS_HOST.equals(host)) {
                String clean = trimLeadingSlash(path);
                if (clean.startsWith(USER_HOST + "/")) {
                    candidate = clean.substring((USER_HOST + "/").length());
                }
            } else {
                return null;
            }
            if (candidate != null) {
                int slash = candidate.indexOf('/');
                if (slash >= 0) {
                    candidate = candidate.substring(0, slash);
                }
            }
        } else {
            candidate = trimmed;
        }
        if (candidate == null || candidate.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(candidate.trim()).toString();
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    /** Renders a high-contrast black-on-white QR code bitmap using ZXing. */
    @Nullable
    public static Bitmap createQrBitmap(@NonNull String payload, int sizePx) {
        if (sizePx <= 0 || payload.isBlank()) {
            return null;
        }
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
        hints.put(EncodeHintType.MARGIN, 1);
        try {
            BitMatrix matrix = new QRCodeWriter()
                    .encode(payload, BarcodeFormat.QR_CODE, sizePx, sizePx, hints);
            int width = matrix.getWidth();
            int height = matrix.getHeight();
            int[] pixels = new int[width * height];
            for (int y = 0; y < height; y++) {
                int rowOffset = y * width;
                for (int x = 0; x < width; x++) {
                    pixels[rowOffset + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
                }
            }
            Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
            return bitmap;
        } catch (WriterException ignored) {
            return null;
        }
    }

    /** Decodes a QR string from a user-selected image bitmap. */
    @Nullable
    public static String decodeFromBitmap(@NonNull Bitmap bitmap) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        if (width <= 0 || height <= 0) {
            return null;
        }
        int[] pixels = new int[width * height];
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
        RGBLuminanceSource source = new RGBLuminanceSource(width, height, pixels);
        return decodeBinaryBitmap(new BinaryBitmap(new HybridBinarizer(source)));
    }

    /** Decodes a QR string from a grayscale/YUV camera preview plane. */
    @Nullable
    public static String decodeFromYuvPlane(@NonNull byte[] yPlane, int width, int height) {
        if (width <= 0 || height <= 0 || yPlane.length < width * height) {
            return null;
        }
        PlanarYUVLuminanceSource source = new PlanarYUVLuminanceSource(
                yPlane, width, height, 0, 0, width, height, false);
        return decodeBinaryBitmap(new BinaryBitmap(new HybridBinarizer(source)));
    }

    private static String trimLeadingSlash(@NonNull String path) {
        int start = 0;
        while (start < path.length() && path.charAt(start) == '/') {
            start++;
        }
        return path.substring(start);
    }

    @Nullable
    private static String decodeBinaryBitmap(@NonNull BinaryBitmap binaryBitmap) {
        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        hints.put(DecodeHintType.CHARACTER_SET, "UTF-8");
        try {
            Result result = new QRCodeReader().decode(binaryBitmap, hints);
            return result == null ? null : result.getText();
        } catch (ReaderException ignored) {
            return null;
        }
    }
}
