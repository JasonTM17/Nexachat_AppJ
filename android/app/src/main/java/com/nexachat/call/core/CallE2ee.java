package com.nexachat.call.core;

import com.google.crypto.tink.subtle.Hkdf;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECField;
import java.security.spec.ECFieldFp;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.EllipticCurve;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javax.crypto.KeyAgreement;

/**
 * NexaChat Call E2EE v1 ({@code android-v1}) key agreement for 1:1 calls.
 *
 * <p>Ephemeral P-256 ECDH identities, HKDF-SHA256 directional AES-256-GCM key
 * material and the short authentication string (SAS). Pure JCA/Tink: no Android
 * imports. Key bytes are never logged and are wiped when cleared.
 */
public final class CallE2ee {
    public static final String LABEL = "nexachat-call-e2ee-v1";
    public static final int VERSION = 1;
    public static final String MODE_WEB_V1 = "web-v1";
    public static final String MODE_ANDROID_V1 = "android-v1";
    public static final List<String> ANDROID_MODES =
            Collections.singletonList(MODE_ANDROID_V1);
    public static final int MAX_MODES = 4;

    private static final int PUBLIC_KEY_BYTES = 65;
    private static final int PUBLIC_KEY_CHARS = 87;
    private static final int UNCOMPRESSED_POINT = 0x04;
    private static final int COORDINATE_BYTES = 32;
    private static final int KEY_BYTES = 32;
    private static final int OKM_BYTES = KEY_BYTES * 2;
    private static final int SAS_BYTES = 4;
    private static final String CURVE = "secp256r1";
    private static final String HKDF_ALGORITHM = "HMACSHA256";
    private static final byte[] HKDF_SALT = LABEL.getBytes(StandardCharsets.UTF_8);
    private static final Set<String> KNOWN_MODES = Set.of(MODE_WEB_V1, MODE_ANDROID_V1);

    private static volatile ECParameterSpec p256Parameters;

    private CallE2ee() { }

    /** Failure to prepare or derive call E2EE material. Messages never contain key bytes. */
    public static final class E2eeException extends Exception {
        public E2eeException(String message) { super(message); }
        public E2eeException(String message, Throwable cause) { super(message, cause); }
    }

    /** Ephemeral per-call P-256 identity. The private key never leaves this process. */
    public static final class Identity {
        private ECPrivateKey privateKey;
        private final String pub;

        private Identity(ECPrivateKey privateKey, String pub) {
            this.privateKey = privateKey;
            this.pub = pub;
        }

        /** Uncompressed public key: 65 bytes (0x04||X||Y) as base64url without padding. */
        public String getPub() { return pub; }

        /** Best-effort private key wipe; idempotent. */
        public void destroy() {
            ECPrivateKey key = privateKey;
            privateKey = null;
            if (key == null) return;
            try {
                key.destroy();
            } catch (Exception ignored) {
                // Some providers refuse destruction; dropping the reference still releases it.
            }
        }

        private ECPrivateKey requirePrivateKey() throws E2eeException {
            ECPrivateKey key = privateKey;
            if (key == null) throw new E2eeException("Call E2EE identity was cleared");
            return key;
        }
    }

    /** Directional AES-256-GCM frame keys plus the public SAS for UI comparison. */
    public static final class Material {
        private final byte[] sendKey;
        private final byte[] receiveKey;
        private final String code;

        public Material(byte[] sendKey, byte[] receiveKey, String code) {
            if (sendKey == null || sendKey.length != KEY_BYTES
                    || receiveKey == null || receiveKey.length != KEY_BYTES) {
                throw new IllegalArgumentException("Invalid call E2EE key material");
            }
            if (code == null || code.isEmpty()) {
                throw new IllegalArgumentException("Missing call E2EE verification code");
            }
            this.sendKey = sendKey.clone();
            this.receiveKey = receiveKey.clone();
            this.code = code;
        }

        /** Defensive copy of the key used to encrypt frames this endpoint sends. */
        public byte[] getSendKey() { return sendKey.clone(); }

        /** Defensive copy of the key used to decrypt frames this endpoint receives. */
        public byte[] getReceiveKey() { return receiveKey.clone(); }

        /** Short authentication string formatted {@code XXXX-XXXX}; not secret. */
        public String getCode() { return code; }

        /** Overwrites the key material in place; idempotent. */
        public void destroy() {
            Arrays.fill(sendKey, (byte) 0);
            Arrays.fill(receiveKey, (byte) 0);
        }
    }

    /** Caller identity and INVITE offer waiting for the callee's ACCEPT. */
    public static final class CallerInvite {
        private final Identity identity;
        private final CallSignal.E2ee offer;

        private CallerInvite(Identity identity, CallSignal.E2ee offer) {
            this.identity = identity;
            this.offer = offer;
        }

        public Identity getIdentity() { return identity; }
        public CallSignal.E2ee getOffer() { return offer; }

        /** Drops the pending private key when the call ends before an answer. */
        public void destroy() { identity.destroy(); }
    }

    /** Callee ACCEPT answer and already-derived key material. */
    public static final class Accepter {
        private final CallSignal.E2ee answer;
        private final Material material;

        private Accepter(CallSignal.E2ee answer, Material material) {
            this.answer = answer;
            this.material = material;
        }

        public CallSignal.E2ee getAnswer() { return answer; }
        public Material getMaterial() { return material; }
    }

    public static boolean isKnownMode(String mode) {
        return mode != null && KNOWN_MODES.contains(mode);
    }

    /** True when {@code pub} is a canonical 87-char base64url uncompressed P-256 point. */
    public static boolean isValidPublicKey(String pub) {
        if (pub == null || pub.length() != PUBLIC_KEY_CHARS) return false;
        for (int index = 0; index < pub.length(); index++) {
            char ch = pub.charAt(index);
            boolean allowed = (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z')
                    || (ch >= '0' && ch <= '9') || ch == '-' || ch == '_';
            if (!allowed) return false;
        }
        byte[] decoded;
        try {
            decoded = Base64.getUrlDecoder().decode(pub);
        } catch (IllegalArgumentException exception) {
            return false;
        }
        if (decoded.length != PUBLIC_KEY_BYTES || (decoded[0] & 0xff) != UNCOMPRESSED_POINT) {
            return false;
        }
        if (!Base64.getUrlEncoder().withoutPadding().encodeToString(decoded).equals(pub)) {
            return false;
        }
        try {
            return onP256Curve(decoded);
        } catch (E2eeException exception) {
            return false;
        }
    }

    /** Structural validation for an INVITE offer. */
    public static boolean isValidInviteOffer(CallSignal.E2ee offer) {
        if (offer == null || offer.getV() == null || offer.getV() != VERSION) return false;
        if (offer.getMode() != null) return false;
        if (!isValidPublicKey(offer.getPub())) return false;
        List<String> modes = offer.getModes();
        if (modes == null || modes.isEmpty() || modes.size() > MAX_MODES) return false;
        Set<String> seen = new LinkedHashSet<>();
        for (String mode : modes) {
            if (!isKnownMode(mode) || !seen.add(mode)) return false;
        }
        return true;
    }

    /** Structural validation for an ACCEPT answer. */
    public static boolean isValidAccept(CallSignal.E2ee accept) {
        if (accept == null || accept.getV() == null || accept.getV() != VERSION) return false;
        if (!isKnownMode(accept.getMode())) return false;
        if (accept.getModes() != null || accept.getRequired() != null) return false;
        return isValidPublicKey(accept.getPub());
    }

    /** True when this build can answer {@code offer} with {@code android-v1}. */
    public static boolean supportsAndroidMode(CallSignal.E2ee offer) {
        return isValidInviteOffer(offer) && offer.getModes().contains(MODE_ANDROID_V1);
    }

    /** 1:1 E2EE scope binding conversation and call ids. */
    public static String scopeFor(String conversationId, String callId) throws E2eeException {
        if (conversationId == null || conversationId.trim().isEmpty()
                || callId == null || callId.trim().isEmpty()) {
            throw new E2eeException("Call E2EE scope unavailable");
        }
        return "1:1|" + conversationId + "|" + callId;
    }

    /** Canonical transcript covered by the derived keys and the SAS. */
    public static String transcript(String mode, String scope, String pubA, String pubB)
            throws E2eeException {
        if (!isKnownMode(mode) || scope == null || scope.isEmpty()
                || !isValidPublicKey(pubA) || !isValidPublicKey(pubB)) {
            throw new E2eeException("Invalid call E2EE transcript input");
        }
        return LABEL + "|" + mode + "|" + scope + "|a:" + pubA + "|b:" + pubB;
    }

    /** Caller side: generate an ephemeral identity and the {@code android-v1} INVITE offer. */
    public static CallerInvite prepareCallerInvite(String conversationId, String callId)
            throws E2eeException {
        return prepareCallerInvite(conversationId, callId, false);
    }

    /**
     * Caller side with an explicit required flag. A text-E2EE conversation passes
     * {@code true} so the offer itself demands E2EE even if the server does not
     * enforce it.
     */
    public static CallerInvite prepareCallerInvite(String conversationId, String callId,
                                                   boolean required) throws E2eeException {
        scopeFor(conversationId, callId);
        Identity identity = generateIdentity();
        try {
            CallSignal.E2ee offer = CallSignal.E2ee.invite(
                    VERSION, ANDROID_MODES, identity.getPub(), required);
            return new CallerInvite(identity, offer);
        } catch (RuntimeException exception) {
            identity.destroy();
            throw new E2eeException("Call E2EE offer unavailable", exception);
        }
    }

    /**
     * Caller side: validate the callee's ACCEPT and derive the directional keys.
     * Consumes and destroys the pending caller identity even when validation fails.
     */
    public static Material completeCaller(
            CallerInvite prepared,
            String conversationId,
            String callId,
            CallSignal.E2ee accepted) throws E2eeException {
        if (prepared == null || accepted == null) {
            if (prepared != null) prepared.destroy();
            throw new E2eeException("Call E2EE answer unavailable");
        }
        try {
            String scope = scopeFor(conversationId, callId);
            if (!isValidAccept(accepted)) throw new E2eeException("Invalid call E2EE answer");
            if (!prepared.offer.getModes().contains(accepted.getMode())) {
                throw new E2eeException("Call E2EE mode was not offered");
            }
            return deriveInternal(prepared.identity.requirePrivateKey(), prepared.identity.getPub(),
                    accepted.getPub(), true, accepted.getMode(), scope);
        } finally {
            prepared.destroy();
        }
    }

    /**
     * Callee side: validate the INVITE offer, generate an ephemeral identity, build
     * the ACCEPT answer and derive the directional keys. Throws when the offer is
     * invalid or does not include {@code android-v1}.
     */
    public static Accepter prepareAccepter(
            String conversationId,
            String callId,
            CallSignal.E2ee offer) throws E2eeException {
        String scope = scopeFor(conversationId, callId);
        if (!supportsAndroidMode(offer)) {
            throw new E2eeException("Call E2EE offer does not include " + MODE_ANDROID_V1);
        }
        Identity identity = generateIdentity();
        try {
            Material material = deriveInternal(identity.requirePrivateKey(), identity.getPub(),
                    offer.getPub(), false, MODE_ANDROID_V1, scope);
            CallSignal.E2ee answer = CallSignal.E2ee.accept(
                    VERSION, MODE_ANDROID_V1, identity.getPub());
            return new Accepter(answer, material);
        } catch (RuntimeException exception) {
            throw new E2eeException("Call E2EE key agreement failed", exception);
        } finally {
            identity.destroy();
        }
    }

    /**
     * Derives key material from explicit key material. Exposed for deterministic
     * cross-language test vectors; production callers use the prepare/complete flow.
     * {@code localIsCaller} selects role {@code a} (caller) or {@code b} (callee).
     */
    public static Material derive(
            PrivateKey localPrivateKey,
            String localPub,
            String peerPub,
            boolean localIsCaller,
            String mode,
            String scope) throws E2eeException {
        if (!(localPrivateKey instanceof ECPrivateKey ecPrivateKey)) {
            throw new E2eeException("Invalid call E2EE private key");
        }
        return deriveInternal(ecPrivateKey, localPub, peerPub, localIsCaller, mode, scope);
    }

    private static Material deriveInternal(
            ECPrivateKey localPrivateKey,
            String localPub,
            String peerPub,
            boolean localIsCaller,
            String mode,
            String scope) throws E2eeException {
        if (localPrivateKey == null) throw new E2eeException("Call E2EE identity was cleared");
        if (!isKnownMode(mode)) throw new E2eeException("Unsupported call E2EE mode");
        if (!isValidPublicKey(localPub) || !isValidPublicKey(peerPub)) {
            throw new E2eeException("Invalid call E2EE public key");
        }
        String pubA = localIsCaller ? localPub : peerPub;
        String pubB = localIsCaller ? peerPub : localPub;
        String transcript = transcript(mode, scope, pubA, pubB);
        ECPublicKey peerKey = parsePublicKey(peerPub, p256Parameters());
        byte[] shared = null;
        byte[] okm = null;
        byte[] sasBytes = null;
        byte[] keyAtoB = null;
        byte[] keyBtoA = null;
        try {
            shared = ecdh(localPrivateKey, peerKey);
            okm = Hkdf.computeHkdf(HKDF_ALGORITHM, shared, HKDF_SALT,
                    (transcript + "|keys").getBytes(StandardCharsets.UTF_8), OKM_BYTES);
            sasBytes = Hkdf.computeHkdf(HKDF_ALGORITHM, shared, HKDF_SALT,
                    (transcript + "|sas").getBytes(StandardCharsets.UTF_8), SAS_BYTES);
            if (okm.length != OKM_BYTES || sasBytes.length != SAS_BYTES) {
                throw new E2eeException("Call E2EE derivation failed");
            }
            keyAtoB = Arrays.copyOfRange(okm, 0, KEY_BYTES);
            keyBtoA = Arrays.copyOfRange(okm, KEY_BYTES, OKM_BYTES);
            byte[] sendKey = localIsCaller ? keyAtoB : keyBtoA;
            byte[] receiveKey = localIsCaller ? keyBtoA : keyAtoB;
            return new Material(sendKey, receiveKey, formatSas(sasBytes));
        } catch (GeneralSecurityException | RuntimeException exception) {
            throw new E2eeException("Call E2EE key agreement failed", exception);
        } finally {
            wipe(shared);
            wipe(okm);
            wipe(sasBytes);
            wipe(keyAtoB);
            wipe(keyBtoA);
        }
    }

    private static Identity generateIdentity() throws E2eeException {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(p256Parameters());
            KeyPair pair = generator.generateKeyPair();
            if (!(pair.getPrivate() instanceof ECPrivateKey privateKey)
                    || !(pair.getPublic() instanceof ECPublicKey publicKey)) {
                throw new E2eeException("Call E2EE key pair unavailable");
            }
            return new Identity(privateKey, encodePublicKey(publicKey));
        } catch (GeneralSecurityException | RuntimeException exception) {
            throw new E2eeException("Call E2EE key generation failed", exception);
        }
    }

    private static ECParameterSpec p256Parameters() throws E2eeException {
        ECParameterSpec cached = p256Parameters;
        if (cached != null) return cached;
        try {
            AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
            parameters.init(new ECGenParameterSpec(CURVE));
            ECParameterSpec spec = parameters.getParameterSpec(ECParameterSpec.class);
            if (spec == null) throw new E2eeException("Call E2EE curve parameters unavailable");
            p256Parameters = spec;
            return spec;
        } catch (GeneralSecurityException | RuntimeException exception) {
            throw new E2eeException("Call E2EE curve parameters unavailable", exception);
        }
    }

    private static String encodePublicKey(ECPublicKey publicKey) throws E2eeException {
        ECPoint point = publicKey.getW();
        if (point == null) throw new E2eeException("Call E2EE public key unavailable");
        byte[] encoded = new byte[PUBLIC_KEY_BYTES];
        encoded[0] = UNCOMPRESSED_POINT;
        writeCoordinate(encoded, 1, point.getAffineX());
        writeCoordinate(encoded, 1 + COORDINATE_BYTES, point.getAffineY());
        return Base64.getUrlEncoder().withoutPadding().encodeToString(encoded);
    }

    private static void writeCoordinate(byte[] target, int offset, BigInteger value)
            throws E2eeException {
        if (value == null || value.signum() < 0) {
            throw new E2eeException("Invalid call E2EE public key");
        }
        byte[] raw = value.toByteArray();
        int start = raw.length > 1 && raw[0] == 0 ? 1 : 0;
        int length = raw.length - start;
        if (length > COORDINATE_BYTES) throw new E2eeException("Invalid call E2EE public key");
        System.arraycopy(raw, start, target, offset + COORDINATE_BYTES - length, length);
    }

    private static boolean onP256Curve(byte[] encoded) throws E2eeException {
        EllipticCurve curve = p256Parameters().getCurve();
        ECField field = curve.getField();
        if (!(field instanceof ECFieldFp primeField)) return false;
        BigInteger p = primeField.getP();
        BigInteger x = new BigInteger(1, Arrays.copyOfRange(encoded, 1, 1 + COORDINATE_BYTES));
        BigInteger y = new BigInteger(1,
                Arrays.copyOfRange(encoded, 1 + COORDINATE_BYTES, PUBLIC_KEY_BYTES));
        if (x.compareTo(p) >= 0 || y.compareTo(p) >= 0) return false;
        BigInteger left = y.multiply(y).mod(p);
        BigInteger right = x.multiply(x).multiply(x)
                .add(curve.getA().multiply(x))
                .add(curve.getB())
                .mod(p);
        return left.equals(right);
    }

    private static ECPublicKey parsePublicKey(String pub, ECParameterSpec params)
            throws E2eeException {
        if (!isValidPublicKey(pub)) throw new E2eeException("Invalid call E2EE public key");
        byte[] encoded = Base64.getUrlDecoder().decode(pub);
        BigInteger x = new BigInteger(1, Arrays.copyOfRange(encoded, 1, 1 + COORDINATE_BYTES));
        BigInteger y = new BigInteger(1,
                Arrays.copyOfRange(encoded, 1 + COORDINATE_BYTES, PUBLIC_KEY_BYTES));
        try {
            KeyFactory factory = KeyFactory.getInstance("EC");
            PublicKey key = factory.generatePublic(new ECPublicKeySpec(new ECPoint(x, y), params));
            if (key instanceof ECPublicKey ecKey) return ecKey;
            throw new E2eeException("Unsupported call E2EE public key");
        } catch (GeneralSecurityException | RuntimeException exception) {
            throw new E2eeException("Invalid call E2EE public key", exception);
        }
    }

    private static byte[] ecdh(ECPrivateKey privateKey, ECPublicKey peerKey)
            throws GeneralSecurityException, E2eeException {
        KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(privateKey);
        agreement.doPhase(peerKey, true);
        byte[] secret = agreement.generateSecret();
        if (secret == null) throw new E2eeException("Call E2EE key agreement failed");
        if (secret.length == COORDINATE_BYTES) return secret;
        if (secret.length > COORDINATE_BYTES) {
            wipe(secret);
            throw new E2eeException("Call E2EE key agreement failed");
        }
        byte[] padded = new byte[COORDINATE_BYTES];
        System.arraycopy(secret, 0, padded, COORDINATE_BYTES - secret.length, secret.length);
        wipe(secret);
        return padded;
    }

    private static String formatSas(byte[] sasBytes) {
        StringBuilder hex = new StringBuilder(sasBytes.length * 2);
        for (byte value : sasBytes) {
            hex.append(Character.forDigit((value >> 4) & 0xf, 16));
            hex.append(Character.forDigit(value & 0xf, 16));
        }
        String upper = hex.toString().toUpperCase(Locale.ROOT);
        return upper.substring(0, 4) + "-" + upper.substring(4, 8);
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) Arrays.fill(bytes, (byte) 0);
    }
}
