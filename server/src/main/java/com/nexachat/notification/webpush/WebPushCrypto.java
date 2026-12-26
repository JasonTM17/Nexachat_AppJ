package com.nexachat.notification.webpush;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPrivateKeySpec;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;

/**
 * Pure JDK 21 implementation of RFC 8291 ({@code aes128gcm} Web Push Message
 * Encryption) and RFC 8292 (VAPID ES256 authentication headers). Zero external
 * crypto dependencies.
 */
public final class WebPushCrypto {

    public static final int DEFAULT_RECORD_SIZE = 4096;
    static final int UNCOMPRESSED_P256_LENGTH = 65;
    static final int AUTH_SECRET_LENGTH = 16;
    static final int SALT_LENGTH = 16;
    private static final int CONTENT_KEY_LENGTH = 16;
    private static final int NONCE_LENGTH = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final byte DELIMITER_FINAL_RECORD = 0x02;
    private static final Duration VAPID_TTL = Duration.ofHours(12);

    private static final byte[] KEY_INFO_PREFIX = "WebPush: info\0".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] CEK_INFO = "Content-Encoding: aes128gcm\0".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] NONCE_INFO = "Content-Encoding: nonce\0".getBytes(StandardCharsets.US_ASCII);

    private static final Base64.Encoder B64_URL_ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64_URL_DEC = Base64.getUrlDecoder();
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final ECParameterSpec P256_PARAMS = initP256Params();

    private WebPushCrypto() {
    }

    private static ECParameterSpec initP256Params() {
        try {
            AlgorithmParameters params = AlgorithmParameters.getInstance("EC");
            params.init(new ECGenParameterSpec("secp256r1"));
            return params.getParameterSpec(ECParameterSpec.class);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("secp256r1 curve unavailable", ex);
        }
    }

    public static byte[] decodeBase64Url(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Base64URL value must not be blank");
        }
        return B64_URL_DEC.decode(raw.trim());
    }

    public static String encodeBase64Url(byte[] bytes) {
        return B64_URL_ENC.encodeToString(bytes);
    }

    public static ECPublicKey decodeUncompressedP256PublicKey(byte[] raw65) {
        if (raw65 == null || raw65.length != UNCOMPRESSED_P256_LENGTH || raw65[0] != 0x04) {
            throw new IllegalArgumentException("Invalid uncompressed P-256 public key");
        }
        byte[] xBytes = Arrays.copyOfRange(raw65, 1, 33);
        byte[] yBytes = Arrays.copyOfRange(raw65, 33, 65);
        ECPoint point = new ECPoint(new BigInteger(1, xBytes), new BigInteger(1, yBytes));
        try {
            KeyFactory kf = KeyFactory.getInstance("EC");
            return (ECPublicKey) kf.generatePublic(new ECPublicKeySpec(point, P256_PARAMS));
        } catch (GeneralSecurityException ex) {
            throw new IllegalArgumentException("Invalid P-256 public key point", ex);
        }
    }

    public static byte[] encodeUncompressedP256PublicKey(ECPublicKey publicKey) {
        ECPoint point = publicKey.getW();
        byte[] out = new byte[UNCOMPRESSED_P256_LENGTH];
        out[0] = 0x04;
        copyFixedWidth(point.getAffineX(), out, 1, 32);
        copyFixedWidth(point.getAffineY(), out, 33, 32);
        return out;
    }

    public static ECPrivateKey decodeP256PrivateKey(String vapidPrivateKeyB64Url) {
        byte[] raw = decodeBase64Url(vapidPrivateKeyB64Url);
        try {
            KeyFactory kf = KeyFactory.getInstance("EC");
            if (raw.length == 32) {
                BigInteger s = new BigInteger(1, raw);
                return (ECPrivateKey) kf.generatePrivate(new ECPrivateKeySpec(s, P256_PARAMS));
            }
            if (raw.length == 33 && raw[0] == 0x00) {
                BigInteger s = new BigInteger(1, Arrays.copyOfRange(raw, 1, 33));
                return (ECPrivateKey) kf.generatePrivate(new ECPrivateKeySpec(s, P256_PARAMS));
            }
            return (ECPrivateKey) kf.generatePrivate(new PKCS8EncodedKeySpec(raw));
        } catch (GeneralSecurityException ex) {
            throw new IllegalArgumentException("Invalid VAPID P-256 private key", ex);
        }
    }

    /**
     * Encrypts a UTF-8 push payload per RFC 8291 using {@code aes128gcm}.
     */
    public static byte[] encrypt(byte[] plaintext, byte[] uaPublicKey65, byte[] authSecret16) {
        try {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
            kpg.initialize(new ECGenParameterSpec("secp256r1"), SECURE_RANDOM);
            KeyPair asKeyPair = kpg.generateKeyPair();
            byte[] salt = new byte[SALT_LENGTH];
            SECURE_RANDOM.nextBytes(salt);
            return encryptDeterministic(plaintext, uaPublicKey65, authSecret16, asKeyPair, salt, DEFAULT_RECORD_SIZE);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Could not generate ephemeral ECDH key pair", ex);
        }
    }

    /**
     * Deterministic RFC 8291 encryption used directly by {@link #encrypt} and
     * verified bit-for-bit against the RFC 8291 Appendix A test vector.
     */
    static byte[] encryptDeterministic(
            byte[] plaintext,
            byte[] uaPublicKey65,
            byte[] authSecret16,
            KeyPair asKeyPair,
            byte[] salt16,
            int recordSize
    ) {
        if (plaintext == null) {
            throw new IllegalArgumentException("plaintext must not be null");
        }
        if (authSecret16 == null || authSecret16.length != AUTH_SECRET_LENGTH) {
            throw new IllegalArgumentException("auth secret must be 16 bytes");
        }
        if (salt16 == null || salt16.length != SALT_LENGTH) {
            throw new IllegalArgumentException("salt must be 16 bytes");
        }
        if (recordSize <= 18) {
            throw new IllegalArgumentException("recordSize too small");
        }

        PublicKey uaPublic = decodeUncompressedP256PublicKey(uaPublicKey65);
        byte[] asPublicBytes = encodeUncompressedP256PublicKey((ECPublicKey) asKeyPair.getPublic());
        byte[] ecdhSecret = computeEcdhSharedSecret(asKeyPair.getPrivate(), uaPublic);

        // RFC 8291 §3.4: PRK_key = HMAC-SHA-256(auth_secret, ecdh_secret)
        byte[] prkKey = hmacSha256(authSecret16, ecdhSecret);
        // key_info = "WebPush: info" || 0x00 || ua_public || as_public
        ByteArrayOutputStream keyInfo = new ByteArrayOutputStream(KEY_INFO_PREFIX.length + 130);
        keyInfo.writeBytes(KEY_INFO_PREFIX);
        keyInfo.writeBytes(uaPublicKey65);
        keyInfo.writeBytes(asPublicBytes);
        // IKM = HKDF-Expand(PRK_key, key_info, 32)
        byte[] ikm = hkdfExpandSingleBlock(prkKey, keyInfo.toByteArray(), 32);

        // RFC 8188 §2.2-2.3: PRK = HMAC-SHA-256(salt, IKM)
        byte[] prk = hmacSha256(salt16, ikm);
        byte[] cek = hkdfExpandSingleBlock(prk, CEK_INFO, CONTENT_KEY_LENGTH);
        byte[] nonce = hkdfExpandSingleBlock(prk, NONCE_INFO, NONCE_LENGTH);

        // Single final record: plaintext || 0x02
        byte[] padded = new byte[plaintext.length + 1];
        System.arraycopy(plaintext, 0, padded, 0, plaintext.length);
        padded[plaintext.length] = DELIMITER_FINAL_RECORD;

        byte[] ciphertext;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(GCM_TAG_BITS, nonce));
            ciphertext = cipher.doFinal(padded);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("AES-128-GCM encryption failed", ex);
        }

        // RFC 8188 Header: salt (16) || rs (4 BE) || idlen (1) || keyid (65) || ciphertext
        ByteBuffer out = ByteBuffer.allocate(SALT_LENGTH + 4 + 1 + asPublicBytes.length + ciphertext.length);
        out.put(salt16);
        out.putInt(recordSize);
        out.put((byte) asPublicBytes.length);
        out.put(asPublicBytes);
        out.put(ciphertext);
        return out.array();
    }

    /**
     * Builds an RFC 8292 {@code Authorization: vapid t=..., k=...} header value.
     */
    public static String buildVapidAuthorizationHeader(
            String endpointOrigin,
            String subject,
            String vapidPublicKeyB64Url,
            String vapidPrivateKeyB64Url,
            Instant now
    ) {
        if (endpointOrigin == null || endpointOrigin.isBlank()) {
            throw new IllegalArgumentException("endpointOrigin must not be blank");
        }
        String headerJson = "{\"typ\":\"JWT\",\"alg\":\"ES256\"}";
        long exp = (now == null ? Instant.now() : now).plus(VAPID_TTL).getEpochSecond();
        String payloadJson = "{\"aud\":\"" + escapeJson(endpointOrigin)
                + "\",\"exp\":" + exp
                + ",\"sub\":\"" + escapeJson(subject) + "\"}";
        String signingInput = B64_URL_ENC.encodeToString(headerJson.getBytes(StandardCharsets.UTF_8))
                + "."
                + B64_URL_ENC.encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));
        PrivateKey privateKey = decodeP256PrivateKey(vapidPrivateKeyB64Url);
        byte[] sig = signEs256(privateKey, signingInput.getBytes(StandardCharsets.US_ASCII));
        String jwt = signingInput + "." + B64_URL_ENC.encodeToString(sig);
        return "vapid t=" + jwt + ", k=" + vapidPublicKeyB64Url.trim();
    }

    private static byte[] signEs256(PrivateKey privateKey, byte[] data) {
        try {
            Signature signer = Signature.getInstance("SHA256withECDSAinP1363Format");
            signer.initSign(privateKey, SECURE_RANDOM);
            signer.update(data);
            return signer.sign();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("ES256 VAPID signing failed", ex);
        }
    }

    private static byte[] computeEcdhSharedSecret(PrivateKey privateKey, PublicKey publicKey) {
        try {
            KeyAgreement ka = KeyAgreement.getInstance("ECDH");
            ka.init(privateKey);
            ka.doPhase(publicKey, true);
            return ka.generateSecret();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("ECDH key agreement failed", ex);
        }
    }

    static byte[] hmacSha256(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HMAC-SHA256 failed", ex);
        }
    }

    /**
     * Single-block HKDF-Expand (sufficient for {@code length <= 32} bytes).
     */
    static byte[] hkdfExpandSingleBlock(byte[] prk, byte[] info, int length) {
        if (length <= 0 || length > 32) {
            throw new IllegalArgumentException("length must be between 1 and 32");
        }
        byte[] input = new byte[info.length + 1];
        System.arraycopy(info, 0, input, 0, info.length);
        input[info.length] = 0x01;
        return Arrays.copyOf(hmacSha256(prk, input), length);
    }

    private static void copyFixedWidth(BigInteger value, byte[] dest, int offset, int length) {
        byte[] raw = value.toByteArray();
        if (raw.length == length) {
            System.arraycopy(raw, 0, dest, offset, length);
        } else if (raw.length > length) {
            // Strip leading sign byte
            System.arraycopy(raw, raw.length - length, dest, offset, length);
        } else {
            System.arraycopy(raw, 0, dest, offset + (length - raw.length), raw.length);
        }
    }

    private static String escapeJson(String raw) {
        return raw.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
