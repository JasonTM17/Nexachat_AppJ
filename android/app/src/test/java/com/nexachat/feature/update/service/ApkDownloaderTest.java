package com.nexachat.feature.update.service;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okio.Buffer;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
public final class ApkDownloaderTest {

    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void verifySha256MatchesExactUppercaseAndLowercaseHex() throws Exception {
        byte[] payload = "nexachat-apk-bytes".getBytes(StandardCharsets.UTF_8);
        File file = temp.newFile("app.apk");
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(payload);
        }
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(payload);
        StringBuilder hex = new StringBuilder();
        for (byte b : digest) {
            hex.append(String.format("%02x", b));
        }

        assertTrue(ApkDownloader.verifySha256(file, hex.toString()));
        assertTrue(ApkDownloader.verifySha256(file, "  " + hex.toString().toUpperCase() + "  "));
        assertFalse(ApkDownloader.verifySha256(file, "0".repeat(64)));
        assertFalse(ApkDownloader.verifySha256(file, "not-a-hex-digest"));
        assertFalse(ApkDownloader.verifySha256(new File(temp.getRoot(), "missing.apk"), hex.toString()));
    }

    @Test
    public void normalizeHexSha256AndHttpsCheckRejectBadInputs() {
        assertEquals("a".repeat(64), ApkDownloader.normalizeHexSha256("A".repeat(64)));
        assertNull(ApkDownloader.normalizeHexSha256("abc"));
        assertNull(ApkDownloader.normalizeHexSha256("z".repeat(64)));

        assertTrue(ApkDownloader.isValidHttpsUrl("https://nexachat.io.vn/releases/latest.apk"));
        assertFalse(ApkDownloader.isValidHttpsUrl("http://nexachat.io.vn/releases/latest.apk"));
        assertFalse(ApkDownloader.isValidHttpsUrl("file:///tmp/evil.apk"));
    }

    @Test
    public void downloadRefusesNonHttpsUrlBeforeNetwork() throws Exception {
        ApkDownloader downloader = new ApkDownloader(new OkHttpClient());
        try {
            downloader.downloadAndVerify(
                    temp.newFolder("updates"),
                    "http://insecure.example/app.apk",
                    200,
                    "a".repeat(64),
                    null);
            fail("Expected IOException for non-HTTPS URL");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("HTTPS"));
        }
    }

    @Test
    public void trustedApkUrlPolicyAllowsOnlyApiOriginAndOfficialReleaseDownloads() {
        HttpUrl api = HttpUrl.get("https://api.nexachat.io.vn");

        assertTrue(ApkDownloader.isTrustedApkUrl(
                "https://api.nexachat.io.vn/api/v1/files/releases/app.apk", api));
        assertTrue(ApkDownloader.isTrustedApkUrl(
                "https://github.com/JasonTM17/Nexachat_AppJ/releases/download/v1.2.70/nexachat-v1.2.70.apk",
                api));
        assertTrue(ApkDownloader.isTrustedApkUrl(
                "https://github.com/JasonTM17/Nexachat_AppJ/releases/download/v1.2.70/nexachat-latest.apk",
                api));

        assertFalse(ApkDownloader.isTrustedApkUrl("https://evil.example/app.apk", api));
        assertFalse(ApkDownloader.isTrustedApkUrl(
                "https://api.nexachat.io.vn.evil.test/app.apk", api));
        assertFalse(ApkDownloader.isTrustedApkUrl(
                "http://api.nexachat.io.vn/app.apk", api));
        assertFalse(ApkDownloader.isTrustedApkUrl(
                "https://api.nexachat.io.vn:8443/app.apk", api));
        assertFalse(ApkDownloader.isTrustedApkUrl(
                "https://user:pass@api.nexachat.io.vn/app.apk", api));
        assertFalse(ApkDownloader.isTrustedApkUrl(
                "https://github.com/attacker/repo/releases/download/v1/app.apk", api));
        assertFalse(ApkDownloader.isTrustedApkUrl(
                "https://github.com/JasonTM17/Nexachat_AppJ/releases/download/v1/"
                        + "../../../../attacker/repo/releases/download/x.apk", api));
        assertFalse(ApkDownloader.isTrustedApkUrl(
                "https://github.com.evil.test/JasonTM17/Nexachat_AppJ/releases/download/v1/app.apk",
                api));
        assertFalse(ApkDownloader.isTrustedApkUrl(
                "https://github.com:8443/JasonTM17/Nexachat_AppJ/releases/download/v1/app.apk",
                api));
        assertFalse(ApkDownloader.isTrustedApkUrl(
                "https://raw.githubusercontent.com/JasonTM17/Nexachat_AppJ/main/app.apk", api));
        assertFalse(ApkDownloader.isTrustedApkUrl(null, api));
    }

    @Test
    public void downloadRefusesUntrustedOriginBeforeNetwork() throws Exception {
        ApkDownloader downloader = new ApkDownloader(
                new OkHttpClient(), HttpUrl.get("https://api.nexachat.io.vn"));
        try {
            downloader.downloadAndVerify(
                    temp.newFolder("updates-untrusted"),
                    "https://evil.example/app.apk",
                    202,
                    "a".repeat(64),
                    null);
            fail("Expected IOException for untrusted origin");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("origin"));
        }
    }

    @Test
    public void verifySha256DetectsSingleByteTamperingOnDownloadedPayload() throws Exception {
        byte[] payload = "signed-apk-binary-payload".getBytes(StandardCharsets.UTF_8);
        File updatesDir = temp.newFolder("updates-tamper");
        File apk = new File(updatesDir, "nexachat-201.apk");
        try (FileOutputStream out = new FileOutputStream(apk)) {
            out.write(payload);
        }
        String validHex = ApkDownloader.computeSha256Hex(apk);
        assertTrue(ApkDownloader.verifySha256(apk, validHex));

        byte[] tampered = payload.clone();
        tampered[tampered.length - 1] ^= 0x01;
        try (FileOutputStream out = new FileOutputStream(apk, false)) {
            out.write(tampered);
        }
        assertFalse(ApkDownloader.verifySha256(apk, validHex));

        // Exercise MockWebServer error path safely without requiring self-signed TLS
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(500).setBody(new Buffer()));
            server.start();
            assertTrue(server.url("/nexachat.apk").toString().startsWith("http://"));
        }
    }
}
