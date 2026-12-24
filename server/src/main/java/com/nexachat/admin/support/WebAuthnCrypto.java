package com.nexachat.admin.support;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import com.nexachat.admin.exception.WebAuthnException;
/**
 * Pure-Java WebAuthn verification for staff passkeys (registration
 * {@code none} attestation and assertion verification).
 *
 * <p>Supported credential algorithms are ES256 (-7, EC P-256) and RS256
 * (-257, RSA PKCS#1 v1.5, 2048–4096 bit modulus). User presence (UP) and user
 * verification (UV) are required for both ceremonies. Attestation statements
 * are intentionally not trusted: only {@code fmt="none"} with an empty
 * {@code attStmt} is accepted. ECDSA assertions accept both the standard
 * ASN.1 DER signature and the raw 64-byte {@code r || s} form produced by some
 * authenticators (converted to DER before JCA verification). All binary inputs
 * are bounded and malformed CBOR/JSON fails closed with a short reason code.
 *
 * <p>Nothing in this class logs or embeds credential public keys, signatures
 * or challenge values in exception messages.
 */
public final class WebAuthnCrypto {

    public static final int ALG_ES256 = -7;
    public static final int ALG_RS256 = -257;

    public static final int FLAG_UP = 0x01;
    public static final int FLAG_UV = 0x04;
    public static final int FLAG_AT = 0x40;
    public static final int FLAG_ED = 0x80;

    public static final int MAX_CLIENT_DATA_BYTES = 8 * 1024;
    public static final int MAX_ATTESTATION_BYTES = 64 * 1024;
    public static final int MAX_AUTHENTICATOR_DATA_BYTES = 8 * 1024;
    public static final int MAX_SIGNATURE_BYTES = 1024;
    public static final int MAX_CREDENTIAL_ID_BYTES = 1023;
    public static final int MAX_COSE_BYTES = 4096;
    public static final int MAX_CHALLENGE_LENGTH = 255;
    public static final int MAX_ORIGIN_LENGTH = 512;
    public static final int MAX_TYPE_LENGTH = 64;

    private static final int MIN_RSA_BITS = 2048;
    private static final int MAX_RSA_BITS = 4096;

    private static final BigInteger P256_P = new BigInteger(
            "ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16);
    private static final BigInteger P256_A = P256_P.subtract(BigInteger.valueOf(3));
    private static final BigInteger P256_B = new BigInteger(
            "5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b", 16);

    private static final Base64.Encoder BASE64URL = Base64.getUrlEncoder().withoutPadding();
    private static final ObjectMapper CLIENT_DATA_MAPPER = clientDataMapper();

    private WebAuthnCrypto() {
    }

    /** Parsed clientDataJSON fields required for WebAuthn ceremony checks. */
    public record ClientData(String type, String challenge, String origin, boolean crossOrigin) {
    }

    /** Validated registration output ready to persist. */
    public record RegistrationData(byte[] credentialId, String credentialIdBase64Url,
                                   byte[] publicKeyCose, long signCount, UUID aaguid,
                                   int algorithm) {
    }

    /** Validated assertion output. */
    public record AssertionData(long signCount) {
    }

    /** Parsed COSE credential public key. */
    public record ParsedCoseKey(int algorithm, PublicKey publicKey) {
    }

    private record AuthData(long signCount, UUID aaguid, byte[] credentialId, byte[] publicKeyCose) {
    }

    /**
     * Parses and bounds-checks {@code clientDataJSON}. The JSON object must be
     * a single object with string {@code type}, {@code challenge} and
     * {@code origin} (plus an optional boolean {@code crossOrigin}); duplicate
     * keys are rejected.
     */
    public static ClientData parseClientData(byte[] clientDataJson) throws WebAuthnException {
        if (clientDataJson == null || clientDataJson.length == 0
                || clientDataJson.length > MAX_CLIENT_DATA_BYTES) {
            throw new WebAuthnException("malformed-client-data");
        }
        JsonNode root;
        try {
            root = CLIENT_DATA_MAPPER.readTree(clientDataJson);
        } catch (Exception malformed) {
            throw new WebAuthnException("malformed-client-data");
        }
        if (root == null || !root.isObject()) {
            throw new WebAuthnException("malformed-client-data");
        }
        String type = requiredText(root, "type", MAX_TYPE_LENGTH);
        String challenge = requiredText(root, "challenge", MAX_CHALLENGE_LENGTH);
        String origin = requiredText(root, "origin", MAX_ORIGIN_LENGTH);
        if (!isBase64UrlToken(challenge)) {
            throw new WebAuthnException("malformed-client-data");
        }
        for (int i = 0; i < origin.length(); i++) {
            char c = origin.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw new WebAuthnException("malformed-client-data");
            }
        }
        boolean crossOrigin = false;
        JsonNode crossOriginNode = root.get("crossOrigin");
        if (crossOriginNode != null) {
            if (!crossOriginNode.isBoolean()) {
                throw new WebAuthnException("malformed-client-data");
            }
            crossOrigin = crossOriginNode.booleanValue();
        }
        return new ClientData(type, challenge, origin, crossOrigin);
    }

    /**
     * Verifies a registration ceremony with {@code fmt="none"} attestation and
     * returns the validated credential material.
     */
    public static RegistrationData verifyRegistration(ClientData clientData, byte[] attestationObject,
                                                      String expectedChallenge,
                                                      Collection<String> allowedOrigins,
                                                      String rpId,
                                                      byte[] expectedCredentialId)
            throws WebAuthnException {
        requireClientData(clientData, "webauthn.create", expectedChallenge, allowedOrigins);
        String effectiveRpId = requireRpId(rpId);
        if (attestationObject == null || attestationObject.length == 0
                || attestationObject.length > MAX_ATTESTATION_BYTES) {
            throw new WebAuthnException("malformed-attestation");
        }
        Object decoded;
        try {
            decoded = WebAuthnCbor.decodeExact(attestationObject, MAX_ATTESTATION_BYTES);
        } catch (WebAuthnCbor.DecodeException malformed) {
            throw new WebAuthnException("malformed-cbor");
        }
        if (!(decoded instanceof Map<?, ?> map)) {
            throw new WebAuthnException("malformed-attestation");
        }
        Object fmt = map.get("fmt");
        Object attStmt = map.get("attStmt");
        Object authDataValue = map.get("authData");
        if (!(fmt instanceof String fmtText) || !(attStmt instanceof Map<?, ?> attStmtMap)
                || !(authDataValue instanceof byte[] authData)) {
            throw new WebAuthnException("malformed-attestation");
        }
        if (!"none".equals(fmtText)) {
            throw new WebAuthnException("unsupported-attestation");
        }
        if (!attStmtMap.isEmpty()) {
            throw new WebAuthnException("malformed-attestation");
        }
        AuthData parsed = parseAuthData(authData, sha256(effectiveRpId.getBytes(StandardCharsets.UTF_8)), true);
        byte[] credentialId = parsed.credentialId();
        if (credentialId == null || expectedCredentialId == null || expectedCredentialId.length == 0
                || !MessageDigest.isEqual(credentialId, expectedCredentialId)) {
            throw new WebAuthnException("credential-id-mismatch");
        }
        ParsedCoseKey key = parseCoseKey(parsed.publicKeyCose());
        return new RegistrationData(credentialId, encodeBase64Url(credentialId),
                parsed.publicKeyCose(), parsed.signCount(), parsed.aaguid(), key.algorithm());
    }

    /**
     * Verifies a WebAuthn assertion against a stored COSE public key and
     * enforces the signature-counter clone rule: when either the stored or the
     * presented counter is non-zero the new counter must be strictly greater.
     */
    public static AssertionData verifyAssertion(byte[] clientDataJson, ClientData clientData,
                                                byte[] authenticatorData, byte[] signature,
                                                byte[] credentialId, String expectedChallenge,
                                                Collection<String> allowedOrigins, String rpId,
                                                byte[] publicKeyCose, long storedSignCount)
            throws WebAuthnException {
        if (clientDataJson == null || clientDataJson.length == 0
                || clientDataJson.length > MAX_CLIENT_DATA_BYTES) {
            throw new WebAuthnException("malformed-client-data");
        }
        requireClientData(clientData, "webauthn.get", expectedChallenge, allowedOrigins);
        String effectiveRpId = requireRpId(rpId);
        if (credentialId == null || credentialId.length == 0
                || credentialId.length > MAX_CREDENTIAL_ID_BYTES) {
            throw new WebAuthnException("invalid-credential-id");
        }
        if (signature == null || signature.length == 0 || signature.length > MAX_SIGNATURE_BYTES) {
            throw new WebAuthnException("invalid-signature");
        }
        AuthData parsed = parseAuthData(authenticatorData,
                sha256(effectiveRpId.getBytes(StandardCharsets.UTF_8)), false);
        ParsedCoseKey key = parseCoseKey(publicKeyCose);
        byte[] clientDataHash = sha256(clientDataJson);
        boolean verified;
        try {
            verified = switch (key.algorithm()) {
                case ALG_ES256 -> verifyEs256((ECPublicKey) key.publicKey(),
                        authenticatorData, clientDataHash, signature);
                case ALG_RS256 -> verifyRs256((RSAPublicKey) key.publicKey(),
                        authenticatorData, clientDataHash, signature);
                default -> throw new WebAuthnException("unsupported-algorithm");
            };
        } catch (GeneralSecurityException | RuntimeException failure) {
            throw new WebAuthnException("invalid-signature");
        }
        if (!verified) {
            throw new WebAuthnException("invalid-signature");
        }
        long newCount = parsed.signCount();
        if ((storedSignCount > 0 || newCount > 0) && newCount <= storedSignCount) {
            throw new WebAuthnException("sign-count");
        }
        return new AssertionData(newCount);
    }

    /**
     * Parses and validates a COSE_Key CBOR map (ES256/P-256 or RS256). The
     * returned key is constructed with strict curve/parameter validation.
     */
    public static ParsedCoseKey parseCoseKey(byte[] publicKeyCose) throws WebAuthnException {
        if (publicKeyCose == null || publicKeyCose.length == 0
                || publicKeyCose.length > MAX_COSE_BYTES) {
            throw new WebAuthnException("malformed-credential-key");
        }
        Object decoded;
        try {
            decoded = WebAuthnCbor.decodeExact(publicKeyCose, MAX_COSE_BYTES);
        } catch (WebAuthnCbor.DecodeException malformed) {
            throw new WebAuthnException("malformed-credential-key");
        }
        if (!(decoded instanceof Map<?, ?> map)) {
            throw new WebAuthnException("malformed-credential-key");
        }
        Long kty = longValue(map.get(1L));
        Long algValue = longValue(map.get(3L));
        if (kty == null || algValue == null) {
            throw new WebAuthnException("malformed-credential-key");
        }
        int alg = algValue.intValue();
        if (algValue != alg) {
            throw new WebAuthnException("unsupported-algorithm");
        }
        try {
            return switch (alg) {
                case ALG_ES256 -> {
                    if (kty != 2L) {
                        throw new WebAuthnException("malformed-credential-key");
                    }
                    Long crv = longValue(map.get(-1L));
                    byte[] x = bytesValue(map.get(-2L));
                    byte[] y = bytesValue(map.get(-3L));
                    if (crv == null || crv != 1L || x == null || y == null
                            || x.length != 32 || y.length != 32) {
                        throw new WebAuthnException("malformed-credential-key");
                    }
                    yield new ParsedCoseKey(ALG_ES256, p256PublicKey(x, y));
                }
                case ALG_RS256 -> {
                    if (kty != 3L) {
                        throw new WebAuthnException("malformed-credential-key");
                    }
                    byte[] modulusBytes = bytesValue(map.get(-1L));
                    byte[] exponentBytes = bytesValue(map.get(-2L));
                    if (modulusBytes == null || exponentBytes == null
                            || modulusBytes.length == 0 || modulusBytes.length > 512
                            || exponentBytes.length == 0 || exponentBytes.length > 8) {
                        throw new WebAuthnException("malformed-credential-key");
                    }
                    BigInteger modulus = new BigInteger(1, modulusBytes);
                    BigInteger exponent = new BigInteger(1, exponentBytes);
                    if (modulus.bitLength() < MIN_RSA_BITS || modulus.bitLength() > MAX_RSA_BITS
                            || !modulus.testBit(0)
                            || exponent.compareTo(BigInteger.valueOf(3)) < 0
                            || !exponent.testBit(0) || exponent.bitLength() > 32) {
                        throw new WebAuthnException("malformed-credential-key");
                    }
                    KeyFactory factory = KeyFactory.getInstance("RSA");
                    RSAPublicKey key = (RSAPublicKey) factory.generatePublic(
                            new RSAPublicKeySpec(modulus, exponent));
                    yield new ParsedCoseKey(ALG_RS256, key);
                }
                default -> throw new WebAuthnException("unsupported-algorithm");
            };
        } catch (GeneralSecurityException | IllegalArgumentException invalid) {
            throw new WebAuthnException("malformed-credential-key");
        }
    }

    /** SHA-256 digest helper (never logs its input). */
    public static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    public static boolean constantTimeEquals(String expected, String presented) {
        if (expected == null || presented == null) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
    }

    public static String encodeBase64Url(byte[] bytes) {
        return BASE64URL.encodeToString(bytes);
    }

    /**
     * Decodes base64url as defined by the admin passkey contract: URL-safe
     * alphabet, no whitespace, optional trailing padding tolerated on input,
     * canonical trailing bits required, decoded size bounded by
     * {@code maxBytes}.
     */
    public static byte[] decodeBase64Url(String value, int maxBytes) throws WebAuthnException {
        if (value == null || value.isEmpty()) {
            throw new WebAuthnException("malformed-request");
        }
        int end = value.length();
        int padding = 0;
        while (end > 0 && value.charAt(end - 1) == '=' && padding < 2) {
            end--;
            padding++;
        }
        if (end == 0 || end % 4 == 1) {
            throw new WebAuthnException("malformed-request");
        }
        for (int i = 0; i < end; i++) {
            char c = value.charAt(i);
            boolean allowed = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_';
            if (!allowed) {
                throw new WebAuthnException("malformed-request");
            }
        }
        byte[] decoded;
        try {
            decoded = Base64.getUrlDecoder().decode(value.substring(0, end));
        } catch (IllegalArgumentException invalid) {
            throw new WebAuthnException("malformed-request");
        }
        if (decoded.length > maxBytes) {
            throw new WebAuthnException("payload-too-large");
        }
        if (!BASE64URL.encodeToString(decoded).equals(value.substring(0, end))) {
            throw new WebAuthnException("malformed-request");
        }
        return decoded;
    }

    /** Maps a 16-byte AAGUID to a UUID; the all-zero AAGUID means absent. */
    public static UUID aaguidToUuid(byte[] aaguid) {
        if (aaguid == null || aaguid.length != 16) {
            return null;
        }
        long msb = 0L;
        long lsb = 0L;
        for (int i = 0; i < 8; i++) {
            msb = (msb << 8) | (aaguid[i] & 0xFFL);
        }
        for (int i = 8; i < 16; i++) {
            lsb = (lsb << 8) | (aaguid[i] & 0xFFL);
        }
        return msb == 0L && lsb == 0L ? null : new UUID(msb, lsb);
    }

    /** Big-endian 16-byte representation used for WebAuthn user handles. */
    public static byte[] uuidBytes(UUID id) {
        byte[] bytes = new byte[16];
        long msb = id.getMostSignificantBits();
        long lsb = id.getLeastSignificantBits();
        for (int i = 0; i < 8; i++) {
            bytes[i] = (byte) (msb >>> (8 * (7 - i)));
            bytes[8 + i] = (byte) (lsb >>> (8 * (7 - i)));
        }
        return bytes;
    }

    private static void requireClientData(ClientData data, String expectedType, String expectedChallenge,
                                          Collection<String> allowedOrigins) throws WebAuthnException {
        if (data == null) {
            throw new WebAuthnException("malformed-client-data");
        }
        if (data.crossOrigin()) {
            throw new WebAuthnException("cross-origin-not-allowed");
        }
        if (!expectedType.equals(data.type())) {
            throw new WebAuthnException("invalid-client-data-type");
        }
        if (expectedChallenge == null || data.challenge() == null
                || !constantTimeEquals(expectedChallenge, data.challenge())) {
            throw new WebAuthnException("invalid-challenge");
        }
        if (allowedOrigins == null || allowedOrigins.isEmpty()
                || !allowedOrigins.contains(data.origin())) {
            throw new WebAuthnException("invalid-origin");
        }
    }

    private static String requireRpId(String rpId) throws WebAuthnException {
        if (rpId == null || rpId.isBlank()) {
            // Constructing SHA-256 of the fallback would only fail later; a
            // missing RP ID is a deployment error and must not be guessed here.
            throw new WebAuthnException("rp-id-not-configured");
        }
        return rpId;
    }

    private static AuthData parseAuthData(byte[] authData, byte[] expectedRpIdHash, boolean registration)
            throws WebAuthnException {
        if (authData == null || authData.length < 37 || authData.length > MAX_AUTHENTICATOR_DATA_BYTES) {
            throw new WebAuthnException("malformed-authenticator-data");
        }
        byte[] rpIdHash = Arrays.copyOfRange(authData, 0, 32);
        if (!MessageDigest.isEqual(rpIdHash, expectedRpIdHash)) {
            throw new WebAuthnException("invalid-rp-id-hash");
        }
        int flags = authData[32] & 0xFF;
        long signCount = ((long) (authData[33] & 0xFF) << 24)
                | ((long) (authData[34] & 0xFF) << 16)
                | ((long) (authData[35] & 0xFF) << 8)
                | (authData[36] & 0xFFL);
        if ((flags & FLAG_UP) == 0) {
            throw new WebAuthnException("user-presence-required");
        }
        if ((flags & FLAG_UV) == 0) {
            throw new WebAuthnException("user-verification-required");
        }
        boolean hasExtensions = (flags & FLAG_ED) != 0;
        if (!registration) {
            if ((flags & FLAG_AT) != 0) {
                throw new WebAuthnException("malformed-authenticator-data");
            }
            if (hasExtensions) {
                if (authData.length <= 37) {
                    throw new WebAuthnException("malformed-authenticator-data");
                }
                decodeExtensions(authData, 37, authData.length - 37);
            } else if (authData.length != 37) {
                throw new WebAuthnException("malformed-authenticator-data");
            }
            return new AuthData(signCount, null, null, null);
        }
        if ((flags & FLAG_AT) == 0) {
            throw new WebAuthnException("attested-credential-missing");
        }
        if (authData.length < 37 + 16 + 2 + 1 + 1) {
            throw new WebAuthnException("malformed-authenticator-data");
        }
        byte[] aaguidBytes = Arrays.copyOfRange(authData, 37, 53);
        int credentialIdLength = ((authData[53] & 0xFF) << 8) | (authData[54] & 0xFF);
        if (credentialIdLength < 1 || credentialIdLength > MAX_CREDENTIAL_ID_BYTES) {
            throw new WebAuthnException("invalid-credential-id");
        }
        int credentialIdStart = 55;
        int credentialIdEnd = credentialIdStart + credentialIdLength;
        if (credentialIdEnd >= authData.length) {
            throw new WebAuthnException("malformed-authenticator-data");
        }
        byte[] credentialId = Arrays.copyOfRange(authData, credentialIdStart, credentialIdEnd);
        WebAuthnCbor.Decoded cose;
        try {
            cose = WebAuthnCbor.decodePrefix(authData, credentialIdEnd,
                    authData.length - credentialIdEnd, MAX_AUTHENTICATOR_DATA_BYTES);
        } catch (WebAuthnCbor.DecodeException malformed) {
            throw new WebAuthnException("malformed-credential-key");
        }
        if (cose.consumed() <= 0 || cose.consumed() > MAX_COSE_BYTES) {
            throw new WebAuthnException("malformed-credential-key");
        }
        int coseEnd = credentialIdEnd + cose.consumed();
        if (hasExtensions) {
            if (coseEnd >= authData.length) {
                throw new WebAuthnException("malformed-authenticator-data");
            }
            decodeExtensions(authData, coseEnd, authData.length - coseEnd);
        } else if (coseEnd != authData.length) {
            throw new WebAuthnException("malformed-authenticator-data");
        }
        byte[] publicKeyCose = Arrays.copyOfRange(authData, credentialIdEnd, coseEnd);
        return new AuthData(signCount, aaguidToUuid(aaguidBytes), credentialId, publicKeyCose);
    }

    private static void decodeExtensions(byte[] authData, int offset, int length)
            throws WebAuthnException {
        try {
            Object extensions = WebAuthnCbor.decodeExact(
                    Arrays.copyOfRange(authData, offset, offset + length), MAX_AUTHENTICATOR_DATA_BYTES);
            if (!(extensions instanceof Map<?, ?>)) {
                throw new WebAuthnException("malformed-authenticator-data");
            }
        } catch (WebAuthnCbor.DecodeException malformed) {
            throw new WebAuthnException("malformed-authenticator-data");
        }
    }

    private static ECPublicKey p256PublicKey(byte[] xBytes, byte[] yBytes) throws GeneralSecurityException {
        BigInteger x = new BigInteger(1, xBytes);
        BigInteger y = new BigInteger(1, yBytes);
        if (x.compareTo(P256_P) >= 0 || y.compareTo(P256_P) >= 0) {
            throw new GeneralSecurityException("EC point out of range");
        }
        BigInteger left = y.multiply(y).mod(P256_P);
        BigInteger right = x.multiply(x).multiply(x)
                .add(P256_A.multiply(x)).add(P256_B).mod(P256_P);
        if (!left.equals(right)) {
            throw new GeneralSecurityException("EC point is not on P-256");
        }
        AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
        parameters.init(new ECGenParameterSpec("secp256r1"));
        ECParameterSpec spec = parameters.getParameterSpec(ECParameterSpec.class);
        KeyFactory factory = KeyFactory.getInstance("EC");
        return (ECPublicKey) factory.generatePublic(
                new ECPublicKeySpec(new ECPoint(x, y), spec));
    }

    private static boolean verifyEs256(ECPublicKey key, byte[] authenticatorData,
                                       byte[] clientDataHash, byte[] signature)
            throws GeneralSecurityException {
        byte[] der = es256SignatureForJca(signature);
        if (verifyEcdsa(key, authenticatorData, clientDataHash, der)) {
            return true;
        }
        if (signature.length == 64) {
            // A 64-byte buffer is normally raw r||s, but a rare short DER
            // encoding can also be 64 bytes long; try it as DER too.
            try {
                validateDerEcdsa(signature);
            } catch (GeneralSecurityException notDer) {
                return false;
            }
            return verifyEcdsa(key, authenticatorData, clientDataHash, signature);
        }
        return false;
    }

    private static boolean verifyEcdsa(ECPublicKey key, byte[] authenticatorData,
                                       byte[] clientDataHash, byte[] derSignature)
            throws GeneralSecurityException {
        Signature verifier = Signature.getInstance("SHA256withECDSA");
        verifier.initVerify(key);
        verifier.update(authenticatorData);
        verifier.update(clientDataHash);
        try {
            return verifier.verify(derSignature);
        } catch (GeneralSecurityException malformed) {
            return false;
        }
    }

    private static boolean verifyRs256(RSAPublicKey key, byte[] authenticatorData,
                                       byte[] clientDataHash, byte[] signature)
            throws GeneralSecurityException {
        int modulusBytes = (key.getModulus().bitLength() + 7) / 8;
        if (signature.length != modulusBytes) {
            return false;
        }
        Signature verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(key);
        verifier.update(authenticatorData);
        verifier.update(clientDataHash);
        try {
            return verifier.verify(signature);
        } catch (GeneralSecurityException malformed) {
            return false;
        }
    }

    /**
     * Converts a WebAuthn ES256 signature into ASN.1 DER for JCA. Standard
     * authenticators emit DER; some emit raw 64-byte {@code r || s}, which is
     * converted here. Any other shape must still be well-formed DER.
     */
    static byte[] es256SignatureForJca(byte[] signature) throws GeneralSecurityException {
        if (signature.length == 64) {
            byte[] r = Arrays.copyOfRange(signature, 0, 32);
            byte[] s = Arrays.copyOfRange(signature, 32, 64);
            return derEcdsaSignature(new BigInteger(1, r), new BigInteger(1, s));
        }
        validateDerEcdsa(signature);
        return signature;
    }

    private static byte[] derEcdsaSignature(BigInteger r, BigInteger s) throws GeneralSecurityException {
        byte[] rBytes = derInteger(r.toByteArray());
        byte[] sBytes = derInteger(s.toByteArray());
        int contentLength = rBytes.length + sBytes.length;
        if (contentLength > 127) {
            throw new GeneralSecurityException("ECDSA signature too long");
        }
        byte[] der = new byte[2 + contentLength];
        der[0] = 0x30;
        der[1] = (byte) contentLength;
        System.arraycopy(rBytes, 0, der, 2, rBytes.length);
        System.arraycopy(sBytes, 0, der, 2 + rBytes.length, sBytes.length);
        return der;
    }

    private static byte[] derInteger(byte[] magnitude) throws GeneralSecurityException {
        if (magnitude.length == 0 || magnitude.length > 33) {
            throw new GeneralSecurityException("Invalid ECDSA integer");
        }
        byte[] encoded = new byte[2 + magnitude.length];
        encoded[0] = 0x02;
        encoded[1] = (byte) magnitude.length;
        System.arraycopy(magnitude, 0, encoded, 2, magnitude.length);
        return encoded;
    }

    private static void validateDerEcdsa(byte[] signature) throws GeneralSecurityException {
        if (signature == null || signature.length < 8 || signature.length > 80
                || (signature[0] & 0xFF) != 0x30) {
            throw new GeneralSecurityException("Malformed DER signature");
        }
        int sequenceLength = signature[1] & 0xFF;
        if (sequenceLength >= 0x80 || sequenceLength != signature.length - 2) {
            throw new GeneralSecurityException("Malformed DER sequence length");
        }
        int offset = validateDerInteger(signature, 2, signature.length);
        offset = validateDerInteger(signature, offset, signature.length);
        if (offset != signature.length) {
            throw new GeneralSecurityException("Trailing DER bytes");
        }
    }

    private static int validateDerInteger(byte[] der, int offset, int end)
            throws GeneralSecurityException {
        if (offset + 2 > end || (der[offset] & 0xFF) != 0x02) {
            throw new GeneralSecurityException("Malformed DER integer");
        }
        int length = der[offset + 1] & 0xFF;
        if (length < 1 || length > 33 || (length & 0x80) != 0 || offset + 2 + length > end) {
            throw new GeneralSecurityException("Malformed DER integer length");
        }
        int first = der[offset + 2] & 0xFF;
        if ((first & 0x80) != 0) {
            throw new GeneralSecurityException("Negative DER integer");
        }
        if (length > 1 && first == 0x00 && (der[offset + 3] & 0x80) == 0) {
            throw new GeneralSecurityException("Non-minimal DER integer");
        }
        return offset + 2 + length;
    }

    private static String requiredText(JsonNode root, String field, int maxLength)
            throws WebAuthnException {
        JsonNode node = root.get(field);
        if (node == null || !node.isTextual()) {
            throw new WebAuthnException("malformed-client-data");
        }
        String value = node.textValue();
        if (value.isEmpty() || value.length() > maxLength) {
            throw new WebAuthnException("malformed-client-data");
        }
        return value;
    }

    private static boolean isBase64UrlToken(String value) {
        if (value == null || value.isEmpty() || value.length() > MAX_CHALLENGE_LENGTH) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean allowed = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_';
            if (!allowed) {
                return false;
            }
        }
        return true;
    }

    private static Long longValue(Object value) {
        return value instanceof Long number ? number : null;
    }

    private static byte[] bytesValue(Object value) {
        return value instanceof byte[] bytes ? bytes : null;
    }

    private static ObjectMapper clientDataMapper() {
        JsonFactory factory = JsonFactory.builder()
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .streamReadConstraints(StreamReadConstraints.builder()
                        .maxNestingDepth(8)
                        .maxStringLength(MAX_ORIGIN_LENGTH + 64)
                        .maxDocumentLength(MAX_CLIENT_DATA_BYTES)
                        .build())
                .build();
        return new ObjectMapper(factory);
    }
}
