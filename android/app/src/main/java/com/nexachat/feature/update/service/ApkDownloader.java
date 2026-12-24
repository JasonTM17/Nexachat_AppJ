package com.nexachat.feature.update.service;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.core.content.FileProvider;
import com.nexachat.core.common.AppConfig;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
/**
 * Downloads self-hosted APKs over HTTPS into {@code filesDir/updates/}, verifies exact
 * lowercase SHA-256 checksums before committing, and constructs verified {@link FileProvider}
 * install intents.
 *
 * <p>Only URLs on the configured API origin or on the official GitHub release asset path are
 * accepted. The clean upload client carries no app credentials, and its default redirect
 * handling stays enabled for GitHub's asset CDN redirects; integrity is enforced by the
 * SHA-256 digest supplied with the update metadata.
 */
public final class ApkDownloader {

    private static final int BUFFER_BYTES = 16 * 1024;
    private static final long MAX_APK_BYTES = 250L * 1024L * 1024L;
    private static final String OFFICIAL_RELEASE_HOST = "github.com";
    private static final String OFFICIAL_RELEASE_PATH_PREFIX =
            "/JasonTM17/Nexachat_AppJ/releases/download/";

    public interface ProgressCallback {
        void onProgress(long downloadedBytes, long totalBytes);
    }

    private final OkHttpClient okHttpClient;
    private final HttpUrl apiBaseUrl;

    public ApkDownloader(@NonNull OkHttpClient okHttpClient) {
        this(okHttpClient, HttpUrl.get(AppConfig.API_BASE_URL));
    }

    @VisibleForTesting
    public ApkDownloader(@NonNull OkHttpClient okHttpClient, @NonNull HttpUrl apiBaseUrl) {
        this.okHttpClient = okHttpClient;
        this.apiBaseUrl = apiBaseUrl;
    }

    /** Downloads and SHA-256 verifies an APK into {@code targetDir/nexachat-<versionCode>.apk}. */
    public @NonNull File downloadAndVerify(
            @NonNull File targetDir,
            @NonNull String apkUrl,
            int versionCode,
            @NonNull String expectedSha256,
            @Nullable ProgressCallback progressCallback) throws IOException {
        if (!isValidHttpsUrl(apkUrl)) {
            throw new IOException("Refusing non-HTTPS APK URL");
        }
        if (!isTrustedApkUrl(apkUrl, apiBaseUrl)) {
            throw new IOException("Refusing APK download from an untrusted origin");
        }
        String normalizedExpected = normalizeHexSha256(expectedSha256);
        if (normalizedExpected == null) {
            throw new IOException("Missing or malformed expected SHA-256 digest");
        }
        if (!targetDir.exists() && !targetDir.mkdirs() && !targetDir.exists()) {
            throw new IOException("Failed to create updates directory");
        }
        File finalFile = new File(targetDir, "nexachat-" + versionCode + ".apk");
        if (finalFile.isFile() && verifySha256(finalFile, normalizedExpected)) {
            if (progressCallback != null) {
                long size = finalFile.length();
                progressCallback.onProgress(size, size);
            }
            return finalFile;
        }
        cleanupOldUpdates(targetDir, finalFile.getName());

        File partFile = new File(targetDir, "nexachat-" + versionCode + ".apk.part");
        if (partFile.exists() && !partFile.delete()) {
            throw new IOException("Unable to clear stale partial download");
        }

        Request request = new Request.Builder().url(apkUrl.trim()).get().build();
        try (Response response = okHttpClient.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                throw new IOException("APK download failed with HTTP " + response.code());
            }
            ResponseBody body = response.body();
            if (body == null) {
                throw new IOException("Empty APK download body");
            }
            long totalBytes = body.contentLength();
            if (totalBytes > MAX_APK_BYTES) {
                throw new IOException("APK size exceeds safety limit");
            }
            MessageDigest digest = newSha256Digest();
            byte[] buffer = new byte[BUFFER_BYTES];
            long downloaded = 0L;
            try (InputStream in = body.byteStream();
                 FileOutputStream out = new FileOutputStream(partFile, false)) {
                int read;
                while ((read = in.read(buffer)) != -1) {
                    downloaded += read;
                    if (downloaded > MAX_APK_BYTES) {
                        throw new IOException("APK stream exceeded maximum allowed size");
                    }
                    digest.update(buffer, 0, read);
                    out.write(buffer, 0, read);
                    if (progressCallback != null) {
                        progressCallback.onProgress(downloaded, totalBytes);
                    }
                }
                out.getFD().sync();
            }
            String actualHex = toHex(digest.digest());
            if (!MessageDigest.isEqual(
                    actualHex.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                    normalizedExpected.getBytes(java.nio.charset.StandardCharsets.US_ASCII))) {
                deleteQuietly(partFile);
                throw new IOException("APK SHA-256 verification failed");
            }
            if (finalFile.exists() && !finalFile.delete()) {
                deleteQuietly(partFile);
                throw new IOException("Unable to replace previous verified APK");
            }
            if (!partFile.renameTo(finalFile)) {
                deleteQuietly(partFile);
                throw new IOException("Unable to finalize verified APK");
            }
            return finalFile;
        } catch (IOException failure) {
            deleteQuietly(partFile);
            throw failure;
        }
    }

    public static @NonNull Intent createInstallIntent(
            @NonNull Context context, @NonNull File apkFile) {
        Uri uri = FileProvider.getUriForFile(
                context, context.getPackageName() + ".fileprovider", apkFile);
        return new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    public static boolean verifySha256(@NonNull File file, @Nullable String expectedSha256) {
        if (!file.isFile() || file.length() <= 0L) {
            return false;
        }
        String expected = normalizeHexSha256(expectedSha256);
        if (expected == null) {
            return false;
        }
        try {
            String actual = computeSha256Hex(file);
            return MessageDigest.isEqual(
                    actual.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                    expected.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        } catch (IOException ignored) {
            return false;
        }
    }

    public static @NonNull String computeSha256Hex(@NonNull File file) throws IOException {
        MessageDigest digest = newSha256Digest();
        byte[] buffer = new byte[BUFFER_BYTES];
        try (FileInputStream in = new FileInputStream(file)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return toHex(digest.digest());
    }

    @VisibleForTesting
    public static @Nullable String normalizeHexSha256(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (normalized.length() != 64) {
            return null;
        }
        for (int i = 0; i < normalized.length(); i++) {
            char c = normalized.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) {
                return null;
            }
        }
        return normalized;
    }

    @VisibleForTesting(otherwise = VisibleForTesting.PACKAGE_PRIVATE)
    public static boolean isValidHttpsUrl(@Nullable String url) {
        return url != null && url.trim().toLowerCase(Locale.ROOT).startsWith("https://");
    }

    /**
     * True only for HTTPS URLs on the configured API origin, or on the official GitHub release
     * download path that production update metadata points at. Embedded user-info, other hosts,
     * ports, schemes and repositories are rejected.
     */
    @VisibleForTesting
    public static boolean isTrustedApkUrl(@Nullable String url, @NonNull HttpUrl apiBaseUrl) {
        if (!isValidHttpsUrl(url)) {
            return false;
        }
        HttpUrl parsed = HttpUrl.parse(url.trim());
        if (parsed == null || !parsed.username().isEmpty() || !parsed.password().isEmpty()) {
            return false;
        }
        if (AppConfig.isSameOrigin(parsed, apiBaseUrl)) {
            return true;
        }
        return "https".equals(parsed.scheme())
                && OFFICIAL_RELEASE_HOST.equals(parsed.host())
                && parsed.port() == HttpUrl.defaultPort("https")
                && parsed.encodedPath().startsWith(OFFICIAL_RELEASE_PATH_PREFIX);
    }

    private static MessageDigest newSha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private static String toHex(byte[] bytes) {
        char[] hex = new char[bytes.length * 2];
        final char[] digits = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            hex[i * 2] = digits[v >>> 4];
            hex[i * 2 + 1] = digits[v & 0x0F];
        }
        return new String(hex);
    }

    private static void cleanupOldUpdates(File targetDir, String keepName) {
        File[] files = targetDir.listFiles();
        if (files == null) {
            return;
        }
        for (File candidate : files) {
            if (!candidate.getName().equals(keepName)) {
                deleteQuietly(candidate);
            }
        }
    }

    private static void deleteQuietly(File file) {
        if (file.exists()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }
}
