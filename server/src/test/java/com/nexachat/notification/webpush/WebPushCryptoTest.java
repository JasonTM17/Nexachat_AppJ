package com.nexachat.notification.webpush;

import org.junit.jupiter.api.Test;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebPushCryptoTest {

    // Official RFC 8291 Appendix A key material (public test vectors).
    private static final String UA_PUBLIC_B64 =
            "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4";
    private static final String UA_PRIVATE_B64 =
            "q1dXpw3UpT5VOmu_cf_v6ih07Aems3njxI-JWgLcM94";
    private static final String AUTH_SECRET_B64 =
            "BTBZMqHH6r4Tts7J_aSIgg";
    private static final String AS_PUBLIC_B64 =
            "BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8";
    private static final String AS_PRIVATE_B64 =
            "yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw";
    private static final String SALT_B64 =
            "DGv6ra1nlYgDCS1FRnbzlw";
    private static final String PLAINTEXT =
            "When I grow up, I want to be a watermelon";

    @Test
    void encryptDeterministicMatchesRfc8291DerivationAndRoundTripsWithUaPrivateKey() throws Exception {
        byte[] uaPubBytes = WebPushCrypto.decodeBase64Url(UA_PUBLIC_B64);
        ECPrivateKey uaPriv = WebPushCrypto.decodeP256PrivateKey(UA_PRIVATE_B64);
        byte[] authSecret = WebPushCrypto.decodeBase64Url(AUTH_SECRET_B64);
        byte[] asPubBytes = WebPushCrypto.decodeBase64Url(AS_PUBLIC_B64);
        ECPublicKey asPub = WebPushCrypto.decodeUncompressedP256PublicKey(asPubBytes);
        ECPrivateKey asPriv = WebPushCrypto.decodeP256PrivateKey(AS_PRIVATE_B64);
        byte[] salt = WebPushCrypto.decodeBase64Url(SALT_B64);

        byte[] message = WebPushCrypto.encryptDeterministic(
                PLAINTEXT.getBytes(StandardCharsets.UTF_8),
                uaPubBytes,
                authSecret,
                new KeyPair(asPub, asPriv),
                salt,
                4096);

        // Verify RFC 8188 header layout: salt(16) || rs(4) || idlen(1=65) || asPub(65) || ciphertext
        ByteBuffer buf = ByteBuffer.wrap(message);
        byte[] headerSalt = new byte[16];
        buf.get(headerSalt);
        int rs = buf.getInt();
        int idLen = Byte.toUnsignedInt(buf.get());
        byte[] headerAsPub = new byte[idLen];
        buf.get(headerAsPub);
        byte[] ciphertext = new byte[buf.remaining()];
        buf.get(ciphertext);

        assertThat(headerSalt).isEqualTo(salt);
        assertThat(rs).isEqualTo(4096);
        assertThat(idLen).isEqualTo(65);
        assertThat(headerAsPub).isEqualTo(asPubBytes);

        // Decrypt using UA private key per RFC 8291 §3.4
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(uaPriv);
        ka.doPhase(WebPushCrypto.decodeUncompressedP256PublicKey(headerAsPub), true);
        byte[] ecdhSecret = ka.generateSecret();

        byte[] prkKey = WebPushCrypto.hmacSha256(authSecret, ecdhSecret);
        ByteArrayOutputStream keyInfo = new ByteArrayOutputStream();
        keyInfo.writeBytes("WebPush: info\0".getBytes(StandardCharsets.US_ASCII));
        keyInfo.writeBytes(uaPubBytes);
        keyInfo.writeBytes(headerAsPub);
        byte[] ikm = WebPushCrypto.hkdfExpandSingleBlock(prkKey, keyInfo.toByteArray(), 32);
        assertThat(ikm).hasSize(32);

        byte[] prk = WebPushCrypto.hmacSha256(headerSalt, ikm);
        byte[] cek = WebPushCrypto.hkdfExpandSingleBlock(
                prk, "Content-Encoding: aes128gcm\0".getBytes(StandardCharsets.US_ASCII), 16);
        byte[] nonce = WebPushCrypto.hkdfExpandSingleBlock(
                prk, "Content-Encoding: nonce\0".getBytes(StandardCharsets.US_ASCII), 12);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(128, nonce));
        byte[] padded = cipher.doFinal(ciphertext);
        assertThat(padded[padded.length - 1]).isEqualTo((byte) 0x02);
        String recovered = new String(Arrays.copyOf(padded, padded.length - 1), StandardCharsets.UTF_8);
        assertThat(recovered).isEqualTo(PLAINTEXT);
    }

    @Test
    void encryptRandomRoundTripsFreshKeyPair() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair ua = kpg.generateKeyPair();
        byte[] uaPubBytes = WebPushCrypto.encodeUncompressedP256PublicKey((ECPublicKey) ua.getPublic());
        byte[] authSecret = new byte[16];
        for (int i = 0; i < 16; i++) authSecret[i] = (byte) (i + 1);

        String json = "{\"type\":\"NEW_MESSAGE\",\"title\":\"Alice\",\"convId\":\"123\"}";
        byte[] body = WebPushCrypto.encrypt(json.getBytes(StandardCharsets.UTF_8), uaPubBytes, authSecret);
        assertThat(body.length).isGreaterThan(16 + 4 + 1 + 65 + 16);

        ByteBuffer buf = ByteBuffer.wrap(body);
        byte[] salt = new byte[16];
        buf.get(salt);
        assertThat(buf.getInt()).isEqualTo(WebPushCrypto.DEFAULT_RECORD_SIZE);
        int idLen = Byte.toUnsignedInt(buf.get());
        byte[] asPubBytes = new byte[idLen];
        buf.get(asPubBytes);
        byte[] ct = new byte[buf.remaining()];
        buf.get(ct);

        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(ua.getPrivate());
        ka.doPhase(WebPushCrypto.decodeUncompressedP256PublicKey(asPubBytes), true);
        byte[] prkKey = WebPushCrypto.hmacSha256(authSecret, ka.generateSecret());
        ByteArrayOutputStream keyInfo = new ByteArrayOutputStream();
        keyInfo.writeBytes("WebPush: info\0".getBytes(StandardCharsets.US_ASCII));
        keyInfo.writeBytes(uaPubBytes);
        keyInfo.writeBytes(asPubBytes);
        byte[] ikm = WebPushCrypto.hkdfExpandSingleBlock(prkKey, keyInfo.toByteArray(), 32);
        byte[] prk = WebPushCrypto.hmacSha256(salt, ikm);
        byte[] cek = WebPushCrypto.hkdfExpandSingleBlock(
                prk, "Content-Encoding: aes128gcm\0".getBytes(StandardCharsets.US_ASCII), 16);
        byte[] nonce = WebPushCrypto.hkdfExpandSingleBlock(
                prk, "Content-Encoding: nonce\0".getBytes(StandardCharsets.US_ASCII), 12);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(128, nonce));
        byte[] padded = cipher.doFinal(ct);
        assertThat(new String(Arrays.copyOf(padded, padded.length - 1), StandardCharsets.UTF_8)).isEqualTo(json);
    }

    @Test
    void buildVapidAuthorizationHeaderSignsVerifiableEs256Jwt() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = kpg.generateKeyPair();
        String pubB64 = WebPushCrypto.encodeBase64Url(
                WebPushCrypto.encodeUncompressedP256PublicKey((ECPublicKey) kp.getPublic()));
        String privPkcs8B64 = WebPushCrypto.encodeBase64Url(kp.getPrivate().getEncoded());

        String header = WebPushCrypto.buildVapidAuthorizationHeader(
                "https://fcm.googleapis.com",
                "mailto:security@nexachat.io.vn",
                pubB64,
                privPkcs8B64,
                Instant.parse("2026-12-26T12:00:00Z"));

        assertThat(header).startsWith("vapid t=").endsWith(", k=" + pubB64);
        String jwt = header.substring("vapid t=".length(), header.indexOf(", k="));
        String[] parts = jwt.split("\\.");
        assertThat(parts).hasSize(3);

        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        assertThat(payload)
                .contains("\"aud\":\"https://fcm.googleapis.com\"")
                .contains("\"sub\":\"mailto:security@nexachat.io.vn\"")
                .contains("\"exp\":");

        Signature verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
        verifier.initVerify(kp.getPublic());
        verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        assertThat(verifier.verify(Base64.getUrlDecoder().decode(parts[2]))).isTrue();
    }

    @Test
    void rejectsInvalidKeysAndAuthSecretLength() {
        assertThatThrownBy(() -> WebPushCrypto.decodeUncompressedP256PublicKey(new byte[32]))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> WebPushCrypto.encrypt(
                "hi".getBytes(StandardCharsets.UTF_8),
                WebPushCrypto.decodeBase64Url(UA_PUBLIC_B64),
                new byte[8]))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
