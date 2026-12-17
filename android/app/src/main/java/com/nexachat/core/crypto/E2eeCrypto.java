package com.nexachat.core.crypto;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import com.google.crypto.tink.subtle.Ed25519Sign;
import com.google.crypto.tink.subtle.Ed25519Verify;
import com.google.crypto.tink.subtle.Hkdf;
import com.google.crypto.tink.subtle.X25519;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Pure-Java E2EE v1 primitives (no Android types). Wire formats:
 *
 * <ul>
 *   <li>content: {@code "e2ee1:" + base64url-nopad(ephPub32 || nonce12 || aesGcmCt)}
 *   <li>envelope: {@code base64url-nopad(nonce12 || wrappedCt)}
 *   <li>aad: {@code utf8("nexachat-e2ee-v1|" + conv + "|" + sender + "|" + clientMessageId)}
 *   <li>kek: {@code HKDF-SHA256(ikm=X25519(eph,dev), salt=utf8(clientMessageId),
 *       info=utf8("nexachat-e2ee-v1-kek|"+deviceId), 32)}
 * </ul>
 *
 * <p>{@link #decrypt} returns {@link Optional#empty()} on ANY failure — malformed
 * wire data, missing envelope, bad keys, tampered bytes — and never logs or throws
 * plaintext/key material to callers.
 */
public final class E2eeCrypto {

    public static final String CONTENT_PREFIX = "e2ee1:";
    public static final String CONTENT_PREFIX_V2 = "e2ee2:";
    public static final String ENCRYPTION_V1 = "E2EE_V1";
    public static final String ENCRYPTION_V2 = "E2EE_V2";
    public static final int KEY_BYTES = 32;
    public static final int NONCE_BYTES = 12;
    public static final int SIGNING_KEY_BYTES = 32;
    public static final int SIGNATURE_BYTES = 64;
    private static final String AAD_PREFIX = "nexachat-e2ee-v1|";
    private static final String KEK_INFO_PREFIX = "nexachat-e2ee-v1-kek|";
    private static final String V2_AUTH_PREFIX = "nexachat-e2ee-v2|";
    private static final String HKDF_ALGORITHM = "HMACSHA256";
    private static final String AES_TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_TAG_BITS = 128;

    /** A recipient's registered X25519 identity public key. */
    public record DevicePublicKey(@NonNull String deviceId, @NonNull byte[] publicKey) {
    }

    /** Per-device wrapped content key, serialized into {@code e2ee_envelopes}. */
    public record Envelope(@NonNull String deviceId, @NonNull String wrappedKey) {
    }

    /**
     * Ciphertext wire content plus one envelope per recipient device and the
     * encryption scheme to put on the send request ({@code E2EE_V1} default).
     */
    public record EncryptedMessage(@NonNull String content, @NonNull List<Envelope> envelopes,
                                   @NonNull String encryption) {
        /** v1 compatibility constructor. */
        public EncryptedMessage(@NonNull String content, @NonNull List<Envelope> envelopes) {
            this(content, envelopes, ENCRYPTION_V1);
        }
    }

    /** X25519 device identity pair; {@code privateKey} must be sealed before persisting. */
    public record KeyPair(@NonNull byte[] privateKey, @NonNull byte[] publicKey) {
    }

    /** Ed25519 v2 signing pair; the 32-byte seed must be sealed before persisting. */
    public record SigningKeyPair(@NonNull byte[] privateKey, @NonNull byte[] publicKey) {
    }

    private final SecureRandom random;

    public E2eeCrypto() {
        this(new SecureRandom());
    }

    @VisibleForTesting
    E2eeCrypto(@NonNull SecureRandom random) {
        this.random = random;
    }

    /** Fresh X25519 identity pair for a device. */
    @NonNull
    public static KeyPair generateDeviceKeyPair() throws GeneralSecurityException {
        byte[] privateKey = X25519.generatePrivateKey();
        return new KeyPair(privateKey, X25519.publicFromPrivate(privateKey));
    }

    /** Derives the X25519 public half of a private identity key. */
    public static @NonNull byte[] publicFromPrivate(@NonNull byte[] privateKey)
            throws GeneralSecurityException {
        if (privateKey.length != KEY_BYTES) {
            throw new GeneralSecurityException("X25519 private key must be 32 bytes");
        }
        return X25519.publicFromPrivate(privateKey);
    }

    /**
     * Encrypts {@code plaintext} for every {@code recipients} device. The sender's
     * own devices must be included so history stays readable on this device.
     */
    @NonNull
    public EncryptedMessage encrypt(
            @NonNull String plaintext,
            @NonNull String conversationId,
            @NonNull String senderId,
            @NonNull String clientMessageId,
            @NonNull List<DevicePublicKey> recipients) throws GeneralSecurityException {
        if (recipients.isEmpty()) {
            throw new GeneralSecurityException("No recipient devices");
        }
        return encryptWithEphemeral(plaintext, conversationId, senderId, clientMessageId,
                recipients, X25519.generatePrivateKey());
    }

    /**
     * {@link #encrypt} with an explicit ephemeral private key. Exists so the
     * fixed-vector test can pin every input; production callers use
     * {@link #encrypt}, which always draws a fresh pair.
     */
    @VisibleForTesting
    EncryptedMessage encryptWithEphemeral(
            @NonNull String plaintext,
            @NonNull String conversationId,
            @NonNull String senderId,
            @NonNull String clientMessageId,
            @NonNull List<DevicePublicKey> recipients,
            @NonNull byte[] ephemeralPrivate) throws GeneralSecurityException {
        if (recipients.isEmpty()) {
            throw new GeneralSecurityException("No recipient devices");
        }
        byte[] contentKey = randomBytes(KEY_BYTES);
        byte[] nonce = randomBytes(NONCE_BYTES);
        byte[] aad = aad(conversationId, senderId, clientMessageId);
        byte[] ciphertext = aesGcm(contentKey, nonce, utf8(plaintext), aad, true);

        byte[] ephemeralPublic = X25519.publicFromPrivate(ephemeralPrivate);
        byte[] wire = concat(ephemeralPublic, nonce, ciphertext);
        String content = CONTENT_PREFIX + b64url(wire);

        List<Envelope> envelopes = new ArrayList<>(recipients.size());
        for (DevicePublicKey recipient : recipients) {
            byte[] kek = kek(ephemeralPrivate, recipient.publicKey(), clientMessageId,
                    recipient.deviceId());
            byte[] wrapNonce = randomBytes(NONCE_BYTES);
            byte[] wrapped = aesGcm(kek, wrapNonce, contentKey, aad, true);
            envelopes.add(new Envelope(recipient.deviceId(), b64url(concat(wrapNonce, wrapped))));
        }
        return new EncryptedMessage(content, List.copyOf(envelopes));
    }

    /** Fresh Ed25519 signing pair for a device (E2EE v2 sender authentication). */
    @NonNull
    public static SigningKeyPair generateSigningKeyPair() throws GeneralSecurityException {
        Ed25519Sign.KeyPair pair = Ed25519Sign.KeyPair.newKeyPair();
        return new SigningKeyPair(pair.getPrivateKey(), pair.getPublicKey());
    }

    /** Derives the Ed25519 public key for a 32-byte private seed. */
    public static @NonNull byte[] signingPublicFromPrivate(@NonNull byte[] privateKey)
            throws GeneralSecurityException {
        if (privateKey.length != SIGNING_KEY_BYTES) {
            throw new GeneralSecurityException("Ed25519 private key must be 32 bytes");
        }
        return Ed25519Sign.KeyPair.newKeyPairFromSeed(privateKey).getPublicKey();
    }

    /**
     * E2EE v2: encrypts exactly like {@link #encrypt} and then wraps the v1 raw
     * wire with the sender's Ed25519 signature:
     * {@code "e2ee2:" + base64url(rawWire || senderDeviceId16 || signingPub32 || signature64)}.
     * The signature covers the conversation/sender/client-message ids, the raw
     * ciphertext wire and the canonical (sorted) envelope set.
     */
    @NonNull
    public EncryptedMessage encryptV2(
            @NonNull String plaintext,
            @NonNull String conversationId,
            @NonNull String senderId,
            @NonNull String senderDeviceId,
            @NonNull byte[] senderSigningPrivate,
            @NonNull String clientMessageId,
            @NonNull List<DevicePublicKey> recipients) throws GeneralSecurityException {
        EncryptedMessage v1 = encrypt(plaintext, conversationId, senderId, clientMessageId,
                recipients);
        byte[] rawWire = b64urlDecode(v1.content().substring(CONTENT_PREFIX.length()));
        byte[] senderDeviceBytes = uuidBytes(senderDeviceId);
        byte[] signingPublic = signingPublicFromPrivate(senderSigningPrivate);
        byte[] signature = signV2(conversationId, senderId, senderDeviceId, clientMessageId,
                rawWire, v1.envelopes(), senderSigningPrivate);
        byte[] v2Bytes = concat(rawWire, senderDeviceBytes, signingPublic, signature);
        return new EncryptedMessage(
                CONTENT_PREFIX_V2 + b64url(v2Bytes), v1.envelopes(), ENCRYPTION_V2);
    }

    /**
     * Reverses {@link #encryptV2}. Verifies the Ed25519 signature first, then
     * decrypts the inner v1 wire. {@code trustedSenderSigningKeys} is the
     * pinned v2 transcript map (deviceId → signing public key) when the user
     * verified the keyset; it is null for TOFU (unverified) chats. Returns
     * empty on any failure, including a valid signature from a device/key not
     * present in the pinned map.
     */
    @NonNull
    public Optional<String> decryptV2(
            @Nullable String content,
            @Nullable List<Envelope> envelopes,
            @Nullable String myDeviceId,
            @Nullable byte[] myPrivate,
            @NonNull String conversationId,
            @NonNull String senderId,
            @NonNull String clientMessageId,
            @Nullable Map<String, byte[]> trustedSenderSigningKeys) {
        try {
            if (content == null || !content.startsWith(CONTENT_PREFIX_V2)
                    || envelopes == null || myDeviceId == null || myPrivate == null
                    || myPrivate.length != KEY_BYTES) {
                return Optional.empty();
            }
            byte[] all = b64urlDecode(content.substring(CONTENT_PREFIX_V2.length()));
            final int tail = 16 + SIGNING_KEY_BYTES + SIGNATURE_BYTES;
            if (all.length <= tail) {
                return Optional.empty();
            }
            byte[] rawWire = Arrays.copyOfRange(all, 0, all.length - tail);
            byte[] senderDeviceBytes = Arrays.copyOfRange(all, all.length - tail, all.length - 96);
            byte[] signingPublic = Arrays.copyOfRange(all, all.length - 96, all.length - 64);
            byte[] signature = Arrays.copyOfRange(all, all.length - 64, all.length);
            String senderDeviceId = uuidFromBytes(senderDeviceBytes);
            if (trustedSenderSigningKeys != null) {
                byte[] pinned = trustedSenderSigningKeys.get(senderDeviceId);
                if (pinned == null || !MessageDigest.isEqual(pinned, signingPublic)) {
                    return Optional.empty();
                }
            }
            byte[] signed = v2AuthInput(conversationId, senderId, senderDeviceId,
                    clientMessageId, rawWire, envelopes);
            new Ed25519Verify(signingPublic).verify(signature, signed);
            String inner = CONTENT_PREFIX + b64url(rawWire);
            return decrypt(inner, envelopes, myDeviceId, myPrivate, conversationId,
                    senderId, clientMessageId);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static byte[] signV2(String conversationId, String senderId, String senderDeviceId,
            String clientMessageId, byte[] rawWire, List<Envelope> envelopes,
            byte[] senderSigningPrivate) throws GeneralSecurityException {
        byte[] input = v2AuthInput(conversationId, senderId, senderDeviceId, clientMessageId,
                rawWire, envelopes);
        return new Ed25519Sign(senderSigningPrivate).sign(input);
    }

    private static byte[] v2AuthInput(String conversationId, String senderId,
            String senderDeviceId, String clientMessageId, byte[] rawWire,
            List<Envelope> envelopes) throws GeneralSecurityException {
        List<String> lines = new ArrayList<>(envelopes.size());
        for (Envelope envelope : envelopes) {
            if (envelope == null || envelope.deviceId() == null
                    || envelope.wrappedKey() == null) {
                throw new GeneralSecurityException("Malformed envelope");
            }
            lines.add(envelope.deviceId().toLowerCase(Locale.ROOT) + ":"
                    + envelope.wrappedKey());
        }
        Collections.sort(lines);
        String digest = b64url(MessageDigest.getInstance("SHA-256")
                .digest(utf8(String.join("\n", lines))));
        return utf8(V2_AUTH_PREFIX + conversationId + "|" + senderId + "|"
                + senderDeviceId.toLowerCase(Locale.ROOT)
                + "|" + clientMessageId + "|" + b64url(rawWire) + "|" + digest);
    }

    private static byte[] uuidBytes(String value) {
        UUID uuid = UUID.fromString(value);
        byte[] out = new byte[16];
        long msb = uuid.getMostSignificantBits();
        long lsb = uuid.getLeastSignificantBits();
        for (int i = 0; i < 8; i++) {
            out[i] = (byte) (msb >>> (8 * (7 - i)));
            out[8 + i] = (byte) (lsb >>> (8 * (7 - i)));
        }
        return out;
    }

    private static String uuidFromBytes(byte[] bytes) {
        long msb = 0;
        long lsb = 0;
        for (int i = 0; i < 8; i++) {
            msb = (msb << 8) | (bytes[i] & 0xffL);
            lsb = (lsb << 8) | (bytes[8 + i] & 0xffL);
        }
        return new UUID(msb, lsb).toString();
    }

    /**
     * Reverses {@link #encrypt} for {@code myDeviceId}. Returns empty on any
     * failure: callers must treat all bad input identically so a corrupt row
     * cannot crash ingest or leak detail to logs.
     */
    @NonNull
    public Optional<String> decrypt(
            @Nullable String content,
            @Nullable List<Envelope> envelopes,
            @Nullable String myDeviceId,
            @Nullable byte[] myPrivate,
            @NonNull String conversationId,
            @NonNull String senderId,
            @NonNull String clientMessageId) {
        try {
            if (content == null || !content.startsWith(CONTENT_PREFIX)
                    || envelopes == null || myDeviceId == null
                    || myPrivate == null || myPrivate.length != KEY_BYTES) {
                return Optional.empty();
            }
            byte[] wire = Base64.getUrlDecoder().decode(
                    content.substring(CONTENT_PREFIX.length()));
            if (wire.length <= KEY_BYTES + NONCE_BYTES) {
                return Optional.empty();
            }
            byte[] ephemeralPublic = Arrays.copyOfRange(wire, 0, KEY_BYTES);
            byte[] nonce = Arrays.copyOfRange(wire, KEY_BYTES, KEY_BYTES + NONCE_BYTES);
            byte[] ciphertext = Arrays.copyOfRange(wire, KEY_BYTES + NONCE_BYTES, wire.length);

            Envelope mine = null;
            for (Envelope envelope : envelopes) {
                if (envelope != null && myDeviceId.equals(envelope.deviceId())) {
                    mine = envelope;
                    break;
                }
            }
            if (mine == null || mine.wrappedKey() == null) {
                return Optional.empty();
            }
            byte[] wrapped = Base64.getUrlDecoder().decode(mine.wrappedKey());
            if (wrapped.length <= NONCE_BYTES) {
                return Optional.empty();
            }
            byte[] wrapNonce = Arrays.copyOfRange(wrapped, 0, NONCE_BYTES);
            byte[] wrappedCt = Arrays.copyOfRange(wrapped, NONCE_BYTES, wrapped.length);

            byte[] kek = kek(myPrivate, ephemeralPublic, clientMessageId, myDeviceId);
            byte[] aad = aad(conversationId, senderId, clientMessageId);
            byte[] contentKey = aesGcm(kek, wrapNonce, wrappedCt, aad, false);
            if (contentKey.length != KEY_BYTES) {
                return Optional.empty();
            }
            byte[] plaintext = aesGcm(contentKey, nonce, ciphertext, aad, false);
            return Optional.of(new String(plaintext, StandardCharsets.UTF_8));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** True when {@code content} carries the v1 wire prefix. */
    public static boolean isEncryptedWireContent(@Nullable String content) {
        return content != null && (content.startsWith(CONTENT_PREFIX)
                || content.startsWith(CONTENT_PREFIX_V2));
    }

    @VisibleForTesting
    static byte[] aad(@NonNull String conversationId, @NonNull String senderId,
            @NonNull String clientMessageId) {
        return utf8(AAD_PREFIX + conversationId + "|" + senderId + "|" + clientMessageId);
    }

    private static byte[] kek(byte[] myPrivate, byte[] peerPublic, String clientMessageId,
            String deviceId) throws GeneralSecurityException {
        byte[] shared = X25519.computeSharedSecret(myPrivate, peerPublic);
        return Hkdf.computeHkdf(HKDF_ALGORITHM, shared, utf8(clientMessageId),
                utf8(KEK_INFO_PREFIX + deviceId), KEY_BYTES);
    }

    private static byte[] aesGcm(byte[] key, byte[] nonce, byte[] input, byte[] aad,
            boolean encrypt) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance(AES_TRANSFORMATION);
        cipher.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE,
                new SecretKeySpec(key, "AES"), new GCMParameterSpec(GCM_TAG_BITS, nonce));
        cipher.updateAAD(aad);
        return cipher.doFinal(input);
    }

    private byte[] randomBytes(int count) {
        byte[] out = new byte[count];
        random.nextBytes(out);
        return out;
    }

    @VisibleForTesting
    static String b64url(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Base64url (no padding) decode; accepts padded input too for tolerance. */
    static byte[] b64urlDecode(@NonNull String value) {
        return Base64.getUrlDecoder().decode(value);
    }

    /**
     * The member-advertised X25519 public key every roster consumer shares:
     * base64url decoding to exactly {@link #KEY_BYTES}, or {@code null} for
     * absent, undecodable, or wrong-length input. The encrypt path refuses
     * a roster carrying anything else, so every shape check must too.
     */
    @Nullable
    public static byte[] memberPublicKey(@Nullable String encoded) {
        if (encoded == null) {
            return null;
        }
        final byte[] key;
        try {
            key = b64urlDecode(encoded);
        } catch (RuntimeException malformed) {
            return null;
        }
        return key.length == KEY_BYTES ? key : null;
    }

    /** Member-advertised Ed25519 signing key (32 bytes) or null if absent/invalid. */
    @Nullable
    public static byte[] memberSigningPublicKey(@Nullable String encoded) {
        if (encoded == null) {
            return null;
        }
        final byte[] key;
        try {
            key = b64urlDecode(encoded);
        } catch (RuntimeException malformed) {
            return null;
        }
        return key.length == SIGNING_KEY_BYTES ? key : null;
    }

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] part : parts) total += part.length;
        byte[] out = new byte[total];
        int offset = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, out, offset, part.length);
            offset += part.length;
        }
        return out;
    }

    /** Renders bytes as lowercase hex; fixed-vector tests read this directly. */
    @VisibleForTesting
    static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) out.append(String.format(Locale.ROOT, "%02x", b));
        return out.toString();
    }
}
