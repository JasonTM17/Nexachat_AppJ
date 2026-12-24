package com.nexachat.admin.support;

import com.nexachat.testutil.WebAuthnTestFixtures;
import org.junit.jupiter.api.Test;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import com.nexachat.admin.exception.WebAuthnException;
class WebAuthnCryptoTest {

    private static final String RP_ID = "example.com";
    private static final String ORIGIN = "https://admin.example.com";
    private static final List<String> ORIGINS = List.of(ORIGIN);
    private static final String CHALLENGE = WebAuthnTestFixtures.b64(pattern(32, 0x11));

    private static byte[] pattern(int length, int seed) {
        byte[] bytes = new byte[length];
        for (int i = 0; i < length; i++) {
            bytes[i] = (byte) ((seed + i * 7) & 0xFF);
        }
        return bytes;
    }

    private static byte[] credentialId() {
        return pattern(20, 0xA5);
    }

    private static WebAuthnException failure(String expectedReason, ThrowingCallable callable) {
        WebAuthnException thrown = catchThrowableOfType(WebAuthnException.class, callable);
        assertThat(thrown).as("WebAuthnException with reason " + expectedReason).isNotNull();
        assertThat(thrown.reason()).isEqualTo(expectedReason);
        return thrown;
    }

    private static byte[] registrationAttestation(KeyPair keyPair, int algorithm, byte[] credentialId,
                                                  String rpId, int flags, long signCount,
                                                  byte[] aaguid, byte[] coseKey) {
        byte[] key = coseKey != null ? coseKey : WebAuthnTestFixtures.coseKey(keyPair, algorithm);
        byte[] authData = WebAuthnTestFixtures.registrationAuthData(
                rpId, flags, signCount, aaguid, credentialId, key);
        return WebAuthnTestFixtures.attestationObjectNone(authData);
    }

    private static void verifyRegistration(byte[] attestationObject, String challenge, String origin,
                                           List<String> origins, byte[] expectedCredentialId) {
        try {
            WebAuthnCrypto.ClientData data = WebAuthnCrypto.parseClientData(
                    WebAuthnTestFixtures.clientDataJson("webauthn.create", challenge, origin));
            WebAuthnCrypto.verifyRegistration(data, attestationObject, challenge, origins, RP_ID,
                    expectedCredentialId);
        } catch (WebAuthnException checked) {
            throw new AssertionError("Unexpected WebAuthnException: " + checked.reason(), checked);
        }
    }

    private static void verifyRegistrationFails(String expectedReason, byte[] attestationObject,
                                                String challenge, String origin, List<String> origins,
                                                byte[] expectedCredentialId) {
        try {
            WebAuthnCrypto.ClientData data = WebAuthnCrypto.parseClientData(
                    WebAuthnTestFixtures.clientDataJson("webauthn.create", challenge, origin));
            failure(expectedReason, () -> WebAuthnCrypto.verifyRegistration(
                    data, attestationObject, challenge, origins, RP_ID, expectedCredentialId));
        } catch (WebAuthnException checked) {
            throw new AssertionError("Unexpected parse failure: " + checked.reason(), checked);
        }
    }

    @Test
    void registrationVerifiesEs256AndRs256WithNoneAttestation() throws Exception {
        KeyPair ec = WebAuthnTestFixtures.ecP256();
        byte[] credentialId = credentialId();
        byte[] aaguidBytes = WebAuthnTestFixtures.aaguid(0x42);
        byte[] cose = WebAuthnTestFixtures.coseKeyEs256((ECPublicKey) ec.getPublic());
        byte[] attestation = registrationAttestation(ec, -7, credentialId, RP_ID,
                WebAuthnTestFixtures.UP | WebAuthnTestFixtures.UV | WebAuthnTestFixtures.AT,
                5, aaguidBytes, cose);
        byte[] clientDataJson = WebAuthnTestFixtures.clientDataJson("webauthn.create", CHALLENGE, ORIGIN);
        WebAuthnCrypto.ClientData clientData = WebAuthnCrypto.parseClientData(clientDataJson);
        assertThat(clientData.type()).isEqualTo("webauthn.create");
        assertThat(clientData.challenge()).isEqualTo(CHALLENGE);
        assertThat(clientData.origin()).isEqualTo(ORIGIN);
        assertThat(clientData.crossOrigin()).isFalse();

        WebAuthnCrypto.RegistrationData es256 = WebAuthnCrypto.verifyRegistration(
                clientData, attestation, CHALLENGE, ORIGINS, RP_ID, credentialId);
        assertThat(es256.credentialId()).isEqualTo(credentialId);
        assertThat(es256.credentialIdBase64Url()).isEqualTo(WebAuthnTestFixtures.b64(credentialId));
        assertThat(es256.publicKeyCose()).isEqualTo(cose);
        assertThat(es256.signCount()).isEqualTo(5);
        assertThat(es256.algorithm()).isEqualTo(WebAuthnCrypto.ALG_ES256);
        assertThat(es256.aaguid()).isEqualTo(WebAuthnCrypto.aaguidToUuid(aaguidBytes));
        assertThat(WebAuthnCrypto.parseCoseKey(es256.publicKeyCose()).publicKey())
                .isInstanceOf(ECPublicKey.class);

        KeyPair rsa = WebAuthnTestFixtures.rsa(2048);
        byte[] rsaCose = WebAuthnTestFixtures.coseKeyRs256((RSAPublicKey) rsa.getPublic());
        byte[] rsaAttestation = registrationAttestation(rsa, -257, credentialId, RP_ID,
                WebAuthnTestFixtures.UP | WebAuthnTestFixtures.UV | WebAuthnTestFixtures.AT,
                0, new byte[16], rsaCose);
        WebAuthnCrypto.RegistrationData rs256 = WebAuthnCrypto.verifyRegistration(
                clientData, rsaAttestation, CHALLENGE, ORIGINS, RP_ID, credentialId);
        assertThat(rs256.algorithm()).isEqualTo(WebAuthnCrypto.ALG_RS256);
        assertThat(rs256.aaguid()).isNull();
        assertThat(rs256.signCount()).isZero();
        assertThat(((RSAPublicKey) WebAuthnCrypto.parseCoseKey(rs256.publicKeyCose()).publicKey())
                .getModulus().bitLength()).isEqualTo(2048);

        // Credential extensions (ED flag) are tolerated after the COSE key.
        byte[] extAuthData = WebAuthnTestFixtures.registrationAuthData(RP_ID,
                WebAuthnTestFixtures.UP | WebAuthnTestFixtures.UV | WebAuthnTestFixtures.AT | 0x80,
                1, new byte[16], credentialId, cose);
        byte[] extAttestation = WebAuthnTestFixtures.attestationObjectNone(concat(extAuthData,
                WebAuthnTestFixtures.cbor(Map.of("credProps", Map.of("rk", true)))));
        WebAuthnCrypto.RegistrationData withExtensions = WebAuthnCrypto.verifyRegistration(
                clientData, extAttestation, CHALLENGE, ORIGINS, RP_ID, credentialId);
        assertThat(withExtensions.algorithm()).isEqualTo(WebAuthnCrypto.ALG_ES256);
    }

    @Test
    void registrationRejectsClientDataChallengeOriginAndTypeMismatches() throws Exception {
        KeyPair ec = WebAuthnTestFixtures.ecP256();
        byte[] credentialId = credentialId();
        byte[] attestation = registrationAttestation(ec, -7, credentialId, RP_ID,
                WebAuthnTestFixtures.UP | WebAuthnTestFixtures.UV | WebAuthnTestFixtures.AT,
                0, null, null);

        WebAuthnCrypto.ClientData otherChallenge = WebAuthnCrypto.parseClientData(
                WebAuthnTestFixtures.clientDataJson("webauthn.create",
                        "different-challenge-value-AAAAAAAAAAAA", ORIGIN));
        failure("invalid-challenge", () -> WebAuthnCrypto.verifyRegistration(
                otherChallenge, attestation, CHALLENGE, ORIGINS, RP_ID, credentialId));
        verifyRegistrationFails("invalid-origin", attestation, CHALLENGE, "https://evil.example.com",
                ORIGINS, credentialId);
        verifyRegistrationFails("invalid-origin", attestation, CHALLENGE, ORIGIN, List.of(), credentialId);
        verifyRegistrationFails("credential-id-mismatch", attestation, CHALLENGE, ORIGIN, ORIGINS,
                pattern(20, 0x01));

        WebAuthnCrypto.ClientData creationData = WebAuthnCrypto.parseClientData(
                WebAuthnTestFixtures.clientDataJson("webauthn.create", CHALLENGE, ORIGIN));
        failure("invalid-client-data-type", () -> WebAuthnCrypto.verifyRegistration(
                new WebAuthnCrypto.ClientData("webauthn.get", CHALLENGE, ORIGIN, false),
                attestation, CHALLENGE, ORIGINS, RP_ID, credentialId));
        failure("cross-origin-not-allowed", () -> WebAuthnCrypto.verifyRegistration(
                new WebAuthnCrypto.ClientData("webauthn.create", CHALLENGE, ORIGIN, true),
                attestation, CHALLENGE, ORIGINS, RP_ID, credentialId));
        failure("rp-id-not-configured", () -> WebAuthnCrypto.verifyRegistration(
                creationData, attestation, CHALLENGE, ORIGINS, "  ", credentialId));

        failure("malformed-client-data", () -> WebAuthnCrypto.parseClientData(null));
        failure("malformed-client-data", () -> WebAuthnCrypto.parseClientData(new byte[0]));
        failure("malformed-client-data", () -> WebAuthnCrypto.parseClientData(
                "{\"type\":\"webauthn.create\"}".getBytes(StandardCharsets.UTF_8)));
        failure("malformed-client-data", () -> WebAuthnCrypto.parseClientData(
                "{\"type\":\"webauthn.create\",\"challenge\":\"abc\",\"origin\":\"https://a\",\"type\":\"x\"}"
                        .getBytes(StandardCharsets.UTF_8)));
        failure("malformed-client-data", () -> WebAuthnCrypto.parseClientData(
                "{\"type\":\"webauthn.create\",\"challenge\":\"abc\",\"origin\":\"https://a\",\"crossOrigin\":\"no\"}"
                        .getBytes(StandardCharsets.UTF_8)));
        failure("malformed-client-data", () -> WebAuthnCrypto.parseClientData(
                "{\"type\":\"webauthn.create\",\"challenge\":\"not valid!\",\"origin\":\"https://a\"}"
                        .getBytes(StandardCharsets.UTF_8)));
        failure("malformed-client-data", () -> WebAuthnCrypto.parseClientData(
                "{\"type\":\"webauthn.create\",\"challenge\":\"abc\",\"origin\":\"https://a\\u0000\"}"
                        .getBytes(StandardCharsets.UTF_8)));
        byte[] oversized = new byte[WebAuthnCrypto.MAX_CLIENT_DATA_BYTES + 1];
        Arrays.fill(oversized, (byte) ' ');
        failure("malformed-client-data", () -> WebAuthnCrypto.parseClientData(oversized));
    }

    @Test
    void registrationRejectsUnsupportedAttestationAndMalformedCbor() throws Exception {
        KeyPair ec = WebAuthnTestFixtures.ecP256();
        byte[] credentialId = credentialId();
        byte[] cose = WebAuthnTestFixtures.coseKey(ec, -7);
        byte[] authData = WebAuthnTestFixtures.registrationAuthData(RP_ID,
                WebAuthnTestFixtures.UP | WebAuthnTestFixtures.UV | WebAuthnTestFixtures.AT,
                0, null, credentialId, cose);

        verifyRegistrationFails("unsupported-attestation",
                WebAuthnTestFixtures.attestationObject(authData, "packed", Map.of()),
                CHALLENGE, ORIGIN, ORIGINS, credentialId);
        verifyRegistrationFails("malformed-attestation",
                WebAuthnTestFixtures.attestationObject(authData, "none", Map.of("alg", -7L)),
                CHALLENGE, ORIGIN, ORIGINS, credentialId);
        verifyRegistrationFails("malformed-attestation",
                WebAuthnTestFixtures.cbor(List.of("not", "a", "map")),
                CHALLENGE, ORIGIN, ORIGINS, credentialId);
        verifyRegistrationFails("malformed-attestation",
                WebAuthnTestFixtures.cbor(Map.of("fmt", "none")),
                CHALLENGE, ORIGIN, ORIGINS, credentialId);
        verifyRegistrationFails("malformed-attestation",
                WebAuthnTestFixtures.cbor(Map.of("fmt", "none", "attStmt", Map.of(),
                        "authData", "not-bytes")),
                CHALLENGE, ORIGIN, ORIGINS, credentialId);
        verifyRegistrationFails("malformed-cbor", new byte[]{0x18},
                CHALLENGE, ORIGIN, ORIGINS, credentialId);
        byte[] valid = WebAuthnTestFixtures.attestationObjectNone(authData);
        byte[] truncated = Arrays.copyOf(valid, valid.length - 1);
        verifyRegistrationFails("malformed-cbor", truncated, CHALLENGE, ORIGIN, ORIGINS, credentialId);
        byte[] trailing = Arrays.copyOf(valid, valid.length + 1);
        verifyRegistrationFails("malformed-cbor", trailing, CHALLENGE, ORIGIN, ORIGINS, credentialId);
        verifyRegistrationFails("malformed-attestation", new byte[0],
                CHALLENGE, ORIGIN, ORIGINS, credentialId);
        verifyRegistrationFails("malformed-attestation", new byte[WebAuthnCrypto.MAX_ATTESTATION_BYTES + 1],
                CHALLENGE, ORIGIN, ORIGINS, credentialId);
    }

    @Test
    void registrationRejectsInvalidAuthenticatorDataFlagsAndLengths() throws Exception {
        KeyPair ec = WebAuthnTestFixtures.ecP256();
        byte[] credentialId = credentialId();
        byte[] cose = WebAuthnTestFixtures.coseKey(ec, -7);
        int up = WebAuthnTestFixtures.UP;
        int uv = WebAuthnTestFixtures.UV;
        int at = WebAuthnTestFixtures.AT;

        byte[] wrongRp = WebAuthnTestFixtures.registrationAuthData("other.example.com",
                up | uv | at, 0, null, credentialId, cose);
        verifyRegistrationFails("invalid-rp-id-hash", WebAuthnTestFixtures.attestationObjectNone(wrongRp),
                CHALLENGE, ORIGIN, ORIGINS, credentialId);

        for (int flags : new int[]{uv | at, up | at, up | uv}) {
            byte[] authData = WebAuthnTestFixtures.registrationAuthData(RP_ID, flags, 0, null,
                    credentialId, (flags & at) == 0 ? null : cose);
            String reason = (flags & up) == 0 ? "user-presence-required"
                    : (flags & uv) == 0 ? "user-verification-required"
                    : "attested-credential-missing";
            verifyRegistrationFails(reason, WebAuthnTestFixtures.attestationObjectNone(authData),
                    CHALLENGE, ORIGIN, ORIGINS, credentialId);
        }

        byte[] header = WebAuthnTestFixtures.registrationAuthData(RP_ID, up | uv | at, 0, null, null, null);
        verifyRegistrationFails("malformed-authenticator-data",
                WebAuthnTestFixtures.attestationObjectNone(Arrays.copyOf(header, 36)),
                CHALLENGE, ORIGIN, ORIGINS, credentialId);
        verifyRegistrationFails("malformed-authenticator-data",
                WebAuthnTestFixtures.attestationObjectNone(concat(header, new byte[16])),
                CHALLENGE, ORIGIN, ORIGINS, credentialId);

        byte[] zeroLengthId = concat(header, new byte[16], new byte[]{0, 0, 0x01, 0x02});
        verifyRegistrationFails("invalid-credential-id",
                WebAuthnTestFixtures.attestationObjectNone(zeroLengthId),
                CHALLENGE, ORIGIN, ORIGINS, credentialId);
        byte[] tooLongId = concat(header, new byte[16], new byte[]{0x04, 0x00, 0x01, 0x02});
        verifyRegistrationFails("invalid-credential-id",
                WebAuthnTestFixtures.attestationObjectNone(tooLongId),
                CHALLENGE, ORIGIN, ORIGINS, credentialId);

        byte[] validAuthData = WebAuthnTestFixtures.registrationAuthData(RP_ID, up | uv | at, 0,
                null, credentialId, cose);
        verifyRegistrationFails("malformed-authenticator-data",
                WebAuthnTestFixtures.attestationObjectNone(concat(validAuthData, new byte[]{0x00})),
                CHALLENGE, ORIGIN, ORIGINS, credentialId);

        byte[] edWithoutExtension = WebAuthnTestFixtures.registrationAuthData(RP_ID, up | uv | at | 0x80,
                0, null, credentialId, cose);
        verifyRegistrationFails("malformed-authenticator-data",
                WebAuthnTestFixtures.attestationObjectNone(edWithoutExtension),
                CHALLENGE, ORIGIN, ORIGINS, credentialId);
        verifyRegistrationFails("malformed-authenticator-data",
                WebAuthnTestFixtures.attestationObjectNone(concat(edWithoutExtension,
                        WebAuthnTestFixtures.cbor(42L))),
                CHALLENGE, ORIGIN, ORIGINS, credentialId);

        byte[] oversized = new byte[WebAuthnCrypto.MAX_AUTHENTICATOR_DATA_BYTES + 1];
        verifyRegistrationFails("malformed-authenticator-data",
                WebAuthnTestFixtures.attestationObjectNone(oversized),
                CHALLENGE, ORIGIN, ORIGINS, credentialId);
    }

    @Test
    void registrationRejectsUnsupportedOrMalformedCoseKeys() throws Exception {
        KeyPair ec = WebAuthnTestFixtures.ecP256();
        byte[] credentialId = credentialId();
        ECPublicKey ecPublic = (ECPublicKey) ec.getPublic();
        int up = WebAuthnTestFixtures.UP;
        int uv = WebAuthnTestFixtures.UV;
        int at = WebAuthnTestFixtures.AT;

        Map<Object, Object> alg8 = new LinkedHashMap<>(WebAuthnTestFixtures.coseMapEs256(ecPublic));
        alg8.put(3L, -8L);
        verifyRegistrationFails("unsupported-algorithm",
                registrationAttestation(ec, -7, credentialId, RP_ID, up | uv | at, 0, null,
                        WebAuthnTestFixtures.cbor(alg8)),
                CHALLENGE, ORIGIN, ORIGINS, credentialId);

        Map<Object, Object> wrongKty = new LinkedHashMap<>(WebAuthnTestFixtures.coseMapEs256(ecPublic));
        wrongKty.put(1L, 3L);
        verifyRegistrationFails("malformed-credential-key",
                registrationAttestation(ec, -7, credentialId, RP_ID, up | uv | at, 0, null,
                        WebAuthnTestFixtures.cbor(wrongKty)),
                CHALLENGE, ORIGIN, ORIGINS, credentialId);

        Map<Object, Object> wrongCurve = new LinkedHashMap<>(WebAuthnTestFixtures.coseMapEs256(ecPublic));
        wrongCurve.put(-1L, 2L);
        verifyRegistrationFails("malformed-credential-key",
                registrationAttestation(ec, -7, credentialId, RP_ID, up | uv | at, 0, null,
                        WebAuthnTestFixtures.cbor(wrongCurve)),
                CHALLENGE, ORIGIN, ORIGINS, credentialId);

        Map<Object, Object> offCurve = new LinkedHashMap<>(WebAuthnTestFixtures.coseMapEs256(ecPublic));
        byte[] x = (byte[]) offCurve.get(-2L);
        byte[] tweakedX = Arrays.copyOf(x, x.length);
        tweakedX[31] ^= 0x01;
        offCurve.put(-2L, tweakedX);
        verifyRegistrationFails("malformed-credential-key",
                registrationAttestation(ec, -7, credentialId, RP_ID, up | uv | at, 0, null,
                        WebAuthnTestFixtures.cbor(offCurve)),
                CHALLENGE, ORIGIN, ORIGINS, credentialId);

        Map<Object, Object> shortX = new LinkedHashMap<>(WebAuthnTestFixtures.coseMapEs256(ecPublic));
        shortX.put(-2L, new byte[31]);
        verifyRegistrationFails("malformed-credential-key",
                registrationAttestation(ec, -7, credentialId, RP_ID, up | uv | at, 0, null,
                        WebAuthnTestFixtures.cbor(shortX)),
                CHALLENGE, ORIGIN, ORIGINS, credentialId);

        KeyPair weakRsa = WebAuthnTestFixtures.rsa(1024);
        verifyRegistrationFails("malformed-credential-key",
                registrationAttestation(weakRsa, -257, credentialId, RP_ID, up | uv | at, 0, null, null),
                CHALLENGE, ORIGIN, ORIGINS, credentialId);

        KeyPair rsa = WebAuthnTestFixtures.rsa(2048);
        Map<Object, Object> evenModulus = new LinkedHashMap<>(
                WebAuthnTestFixtures.coseMapRs256((RSAPublicKey) rsa.getPublic()));
        BigInteger modulus = ((RSAPublicKey) rsa.getPublic()).getModulus();
        evenModulus.put(-1L, WebAuthnTestFixtures.unsigned(modulus.add(BigInteger.ONE)));
        verifyRegistrationFails("malformed-credential-key",
                registrationAttestation(rsa, -257, credentialId, RP_ID, up | uv | at, 0, null,
                        WebAuthnTestFixtures.cbor(evenModulus)),
                CHALLENGE, ORIGIN, ORIGINS, credentialId);

        Map<Object, Object> rsaWithEcKty = new LinkedHashMap<>(
                WebAuthnTestFixtures.coseMapRs256((RSAPublicKey) rsa.getPublic()));
        rsaWithEcKty.put(1L, 2L);
        verifyRegistrationFails("malformed-credential-key",
                registrationAttestation(rsa, -257, credentialId, RP_ID, up | uv | at, 0, null,
                        WebAuthnTestFixtures.cbor(rsaWithEcKty)),
                CHALLENGE, ORIGIN, ORIGINS, credentialId);

        failure("malformed-credential-key", () -> WebAuthnCrypto.parseCoseKey(null));
        failure("malformed-credential-key", () -> WebAuthnCrypto.parseCoseKey(new byte[0]));
        failure("malformed-credential-key", () -> WebAuthnCrypto.parseCoseKey(
                new byte[WebAuthnCrypto.MAX_COSE_BYTES + 1]));
        failure("malformed-credential-key", () -> WebAuthnCrypto.parseCoseKey(
                WebAuthnTestFixtures.cbor(7L)));
        failure("malformed-credential-key", () -> WebAuthnCrypto.parseCoseKey(
                WebAuthnTestFixtures.cbor(Map.of(1L, 2L))));
        failure("unsupported-algorithm", () -> WebAuthnCrypto.parseCoseKey(
                WebAuthnTestFixtures.cbor(Map.of(1L, 1L, 3L, -35L))));
        failure("malformed-credential-key", () -> WebAuthnCrypto.parseCoseKey(new byte[]{0x18}));
    }

    @Test
    void assertionVerifiesEs256DerRawAndRs256Signatures() throws Exception {
        KeyPair ec = WebAuthnTestFixtures.ecP256();
        byte[] cose = WebAuthnTestFixtures.coseKey(ec, -7);
        byte[] authData = WebAuthnTestFixtures.assertionAuthData(RP_ID,
                WebAuthnTestFixtures.UP | WebAuthnTestFixtures.UV, 10);
        byte[] clientDataJson = WebAuthnTestFixtures.clientDataJson("webauthn.get", CHALLENGE, ORIGIN);
        WebAuthnCrypto.ClientData clientData = WebAuthnCrypto.parseClientData(clientDataJson);
        byte[] credentialId = credentialId();

        byte[] der = WebAuthnTestFixtures.signEs256Der(ec, authData, clientDataJson);
        WebAuthnCrypto.AssertionData derResult = WebAuthnCrypto.verifyAssertion(clientDataJson, clientData,
                authData, der, credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 9);
        assertThat(derResult.signCount()).isEqualTo(10);

        byte[] raw = WebAuthnTestFixtures.signEs256Raw(ec, authData, clientDataJson);
        assertThat(raw).hasSize(64);
        WebAuthnCrypto.AssertionData rawResult = WebAuthnCrypto.verifyAssertion(clientDataJson, clientData,
                authData, raw, credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 0);
        assertThat(rawResult.signCount()).isEqualTo(10);

        // Raw r||s whose first byte happens to be 0x30 must still be treated as raw.
        byte[] rawStarting30 = Arrays.copyOf(raw, 64);
        rawStarting30[0] = 0x30;
        byte[] derFromRaw = WebAuthnCrypto.es256SignatureForJca(rawStarting30);
        assertThat(derFromRaw[0]).isEqualTo((byte) 0x30);
        assertThat(derFromRaw.length).isGreaterThan(64);

        KeyPair rsa = WebAuthnTestFixtures.rsa(2048);
        byte[] rsaCose = WebAuthnTestFixtures.coseKey(rsa, -257);
        byte[] rsaAuthData = WebAuthnTestFixtures.assertionAuthData(RP_ID,
                WebAuthnTestFixtures.UP | WebAuthnTestFixtures.UV, 1);
        byte[] rsaSignature = WebAuthnTestFixtures.signRs256(rsa, rsaAuthData, clientDataJson);
        WebAuthnCrypto.AssertionData rsaResult = WebAuthnCrypto.verifyAssertion(clientDataJson, clientData,
                rsaAuthData, rsaSignature, credentialId, CHALLENGE, ORIGINS, RP_ID, rsaCose, 0);
        assertThat(rsaResult.signCount()).isEqualTo(1);

        // Authenticator extensions are allowed when ED is set and the signature covers them.
        byte[] extAuthData = concat(WebAuthnTestFixtures.assertionAuthData(RP_ID,
                WebAuthnTestFixtures.UP | WebAuthnTestFixtures.UV | 0x80, 3),
                WebAuthnTestFixtures.cbor(Map.of("hmac-secret", true)));
        byte[] extSignature = WebAuthnTestFixtures.signEs256Raw(ec, extAuthData, clientDataJson);
        assertThat(WebAuthnCrypto.verifyAssertion(clientDataJson, clientData, extAuthData, extSignature,
                credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 2).signCount()).isEqualTo(3);
    }

    @Test
    void assertionRejectsMalformedSignaturesFlagsAndChallenges() throws Exception {
        KeyPair ec = WebAuthnTestFixtures.ecP256();
        byte[] cose = WebAuthnTestFixtures.coseKey(ec, -7);
        byte[] credentialId = credentialId();
        byte[] authData = WebAuthnTestFixtures.assertionAuthData(RP_ID,
                WebAuthnTestFixtures.UP | WebAuthnTestFixtures.UV, 5);
        byte[] clientDataJson = WebAuthnTestFixtures.clientDataJson("webauthn.get", CHALLENGE, ORIGIN);
        WebAuthnCrypto.ClientData clientData = WebAuthnCrypto.parseClientData(clientDataJson);
        byte[] signature = WebAuthnTestFixtures.signEs256Der(ec, authData, clientDataJson);

        int up = WebAuthnTestFixtures.UP;
        int uv = WebAuthnTestFixtures.UV;

        failure("invalid-client-data-type", () -> WebAuthnCrypto.verifyAssertion(clientDataJson,
                new WebAuthnCrypto.ClientData("webauthn.create", CHALLENGE, ORIGIN, false),
                authData, signature, credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 0));
        failure("cross-origin-not-allowed", () -> WebAuthnCrypto.verifyAssertion(clientDataJson,
                new WebAuthnCrypto.ClientData("webauthn.get", CHALLENGE, ORIGIN, true),
                authData, signature, credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 0));
        failure("invalid-challenge", () -> WebAuthnCrypto.verifyAssertion(clientDataJson,
                clientData, authData, signature, credentialId, "another-challenge", ORIGINS, RP_ID, cose, 0));
        failure("invalid-origin", () -> WebAuthnCrypto.verifyAssertion(clientDataJson,
                new WebAuthnCrypto.ClientData("webauthn.get", CHALLENGE, "https://evil.example", false),
                authData, signature, credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 0));
        failure("rp-id-not-configured", () -> WebAuthnCrypto.verifyAssertion(clientDataJson,
                clientData, authData, signature, credentialId, CHALLENGE, ORIGINS, "", cose, 0));
        failure("invalid-credential-id", () -> WebAuthnCrypto.verifyAssertion(clientDataJson,
                clientData, authData, signature, new byte[0], CHALLENGE, ORIGINS, RP_ID, cose, 0));
        failure("invalid-credential-id", () -> WebAuthnCrypto.verifyAssertion(clientDataJson,
                clientData, authData, signature, new byte[1024], CHALLENGE, ORIGINS, RP_ID, cose, 0));
        failure("invalid-signature", () -> WebAuthnCrypto.verifyAssertion(clientDataJson,
                clientData, authData, new byte[WebAuthnCrypto.MAX_SIGNATURE_BYTES + 1],
                credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 0));

        byte[] wrongRp = WebAuthnTestFixtures.assertionAuthData("other.example.com", up | uv, 5);
        failure("invalid-rp-id-hash", () -> WebAuthnCrypto.verifyAssertion(clientDataJson, clientData,
                wrongRp, signature, credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 0));
        for (int flags : new int[]{uv, up, up | uv | WebAuthnTestFixtures.AT}) {
            byte[] candidate = WebAuthnTestFixtures.assertionAuthData(RP_ID, flags, 5);
            String reason = (flags & up) == 0 ? "user-presence-required"
                    : (flags & uv) == 0 ? "user-verification-required"
                    : "malformed-authenticator-data";
            failure(reason, () -> WebAuthnCrypto.verifyAssertion(clientDataJson, clientData,
                    candidate, signature, credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 0));
        }
        failure("malformed-authenticator-data", () -> WebAuthnCrypto.verifyAssertion(
                clientDataJson, clientData, Arrays.copyOf(authData, 36), signature,
                credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 0));
        failure("malformed-authenticator-data", () -> WebAuthnCrypto.verifyAssertion(
                clientDataJson, clientData, concat(authData, new byte[]{0x01}), signature,
                credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 0));
        failure("malformed-authenticator-data", () -> WebAuthnCrypto.verifyAssertion(
                clientDataJson, clientData, WebAuthnTestFixtures.assertionAuthData(RP_ID, up | uv | 0x80, 5),
                signature, credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 0));

        // Tampered signature bytes, truncated signatures and malformed DER fail closed.
        byte[] tampered = Arrays.copyOf(signature, signature.length);
        tampered[tampered.length - 1] ^= 0x01;
        failure("invalid-signature", () -> WebAuthnCrypto.verifyAssertion(clientDataJson, clientData,
                authData, tampered, credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 0));
        failure("invalid-signature", () -> WebAuthnCrypto.verifyAssertion(clientDataJson, clientData,
                authData, new byte[63], credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 0));
        failure("invalid-signature", () -> WebAuthnCrypto.verifyAssertion(clientDataJson, clientData,
                authData, new byte[64], credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 0));
        failure("invalid-signature", () -> WebAuthnCrypto.verifyAssertion(clientDataJson, clientData,
                authData, concat(signature, new byte[]{0x00}), credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 0));
        failure("invalid-signature", () -> WebAuthnCrypto.verifyAssertion(clientDataJson, clientData,
                WebAuthnTestFixtures.assertionAuthData(RP_ID, up | uv, 6), signature,
                credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 0));
        byte[] otherClientDataJson = WebAuthnTestFixtures.clientDataJson("webauthn.get", CHALLENGE,
                "https://admin.example.com/");
        failure("invalid-signature", () -> WebAuthnCrypto.verifyAssertion(clientDataJson, clientData,
                authData, WebAuthnTestFixtures.signEs256Der(ec, authData, otherClientDataJson),
                credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 0));
        failure("invalid-signature", () -> WebAuthnCrypto.verifyAssertion(clientDataJson, clientData,
                authData, new byte[65], credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 0));
        byte[] offsetClientDataJson = WebAuthnTestFixtures.clientDataJson("webauthn.get", CHALLENGE, ORIGIN);
        // Signature computed over the SHA-256 of the raw clientDataJSON bytes.
        failure("malformed-credential-key", () -> WebAuthnCrypto.verifyAssertion(clientDataJson, clientData,
                authData, signature, credentialId, CHALLENGE, ORIGINS, RP_ID, new byte[]{0x01}, 0));
        failure("unsupported-algorithm", () -> WebAuthnCrypto.verifyAssertion(offsetClientDataJson, clientData,
                authData, signature, credentialId, CHALLENGE, ORIGINS, RP_ID,
                WebAuthnTestFixtures.cbor(Map.of(1L, 1L, 3L, -8L)), 0));
    }

    @Test
    void assertionEnforcesSignatureCounterCloneRules() throws Exception {
        KeyPair ec = WebAuthnTestFixtures.ecP256();
        byte[] cose = WebAuthnTestFixtures.coseKey(ec, -7);
        byte[] credentialId = credentialId();
        byte[] clientDataJson = WebAuthnTestFixtures.clientDataJson("webauthn.get", CHALLENGE, ORIGIN);
        WebAuthnCrypto.ClientData clientData = WebAuthnCrypto.parseClientData(clientDataJson);
        int flags = WebAuthnTestFixtures.UP | WebAuthnTestFixtures.UV;

        // stored 0, new 0 -> authenticator without a counter: allowed.
        byte[] zeroAuth = WebAuthnTestFixtures.assertionAuthData(RP_ID, flags, 0);
        byte[] zeroSig = WebAuthnTestFixtures.signEs256Raw(ec, zeroAuth, clientDataJson);
        assertThat(WebAuthnCrypto.verifyAssertion(clientDataJson, clientData, zeroAuth, zeroSig,
                credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 0).signCount()).isZero();

        // stored 0, new 5 -> allowed and advances to 5.
        byte[] fiveAuth = WebAuthnTestFixtures.assertionAuthData(RP_ID, flags, 5);
        byte[] fiveSig = WebAuthnTestFixtures.signEs256Der(ec, fiveAuth, clientDataJson);
        assertThat(WebAuthnCrypto.verifyAssertion(clientDataJson, clientData, fiveAuth, fiveSig,
                credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 0).signCount()).isEqualTo(5);

        // stored 5, new 6 -> allowed.
        byte[] sixAuth = WebAuthnTestFixtures.assertionAuthData(RP_ID, flags, 6);
        byte[] sixSig = WebAuthnTestFixtures.signEs256Der(ec, sixAuth, clientDataJson);
        assertThat(WebAuthnCrypto.verifyAssertion(clientDataJson, clientData, sixAuth, sixSig,
                credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 5).signCount()).isEqualTo(6);

        // stored 5, new 5 or 4 -> replay/clone rejected.
        failure("sign-count", () -> WebAuthnCrypto.verifyAssertion(clientDataJson, clientData,
                fiveAuth, fiveSig, credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 5));
        failure("sign-count", () -> WebAuthnCrypto.verifyAssertion(clientDataJson, clientData,
                fiveAuth, fiveSig, credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 6));

        // stored >0 with new 0 -> clone rejected.
        failure("sign-count", () -> WebAuthnCrypto.verifyAssertion(clientDataJson, clientData,
                zeroAuth, zeroSig, credentialId, CHALLENGE, ORIGINS, RP_ID, cose, 1));
    }

    @Test
    void es256SignatureConversionValidatesDerAndRawForms() throws Exception {
        byte[] raw = new byte[64];
        raw[31] = 0x01;
        raw[63] = 0x02;
        byte[] der = WebAuthnCrypto.es256SignatureForJca(raw);
        assertThat(der[0]).isEqualTo((byte) 0x30);
        assertThat(WebAuthnCrypto.es256SignatureForJca(der)).isEqualTo(der);

        // Minimal DER for r=1, s=2 is returned unchanged.
        byte[] canonical = new byte[]{0x30, 0x06, 0x02, 0x01, 0x01, 0x02, 0x01, 0x02};
        assertThat(WebAuthnCrypto.es256SignatureForJca(canonical)).isSameAs(canonical);

        List<byte[]> malformed = List.of(
                new byte[]{0x31, 0x06, 0x02, 0x01, 0x01, 0x02, 0x01, 0x02},
                new byte[]{0x30, 0x07, 0x02, 0x01, 0x01, 0x02, 0x01, 0x02},
                new byte[]{0x30, 0x06, 0x02, 0x01, (byte) 0x80, 0x02, 0x01, 0x02},
                new byte[]{0x30, 0x07, 0x02, 0x02, 0x00, 0x01, 0x02, 0x01, 0x02},
                new byte[]{0x30, 0x06, 0x02, 0x00, 0x02, 0x02, 0x01, 0x02},
                new byte[]{0x30, 0x03, 0x02, 0x01, 0x01});
        for (byte[] bad : malformed) {
            GeneralSecurityException thrown = catchThrowableOfType(GeneralSecurityException.class,
                    () -> WebAuthnCrypto.es256SignatureForJca(bad));
            assertThat(thrown).isNotNull();
        }
    }

    @Test
    void base64UrlIsCanonicalAndAaguidMappingRoundTrips() throws Exception {
        byte[] bytes = new byte[]{0x00, 0x01, 0x02, (byte) 0xFF};
        String encoded = WebAuthnCrypto.encodeBase64Url(bytes);
        assertThat(encoded).doesNotContain("=", "+", "/");
        assertThat(WebAuthnCrypto.decodeBase64Url(encoded, 16)).isEqualTo(bytes);
        assertThat(WebAuthnCrypto.decodeBase64Url(encoded + "=", 16)).isEqualTo(bytes);
        assertThat(WebAuthnCrypto.decodeBase64Url("AA", 16)).isEqualTo(new byte[]{0x00});
        assertThat(WebAuthnCrypto.decodeBase64Url("AAA", 16)).isEqualTo(new byte[]{0x00, 0x00});

        for (String bad : new String[]{"", "A", "AB", "AA+A", "AA/A", " AA", "AA ", "AA===", "A!AA"}) {
            failure("malformed-request", () -> WebAuthnCrypto.decodeBase64Url(bad, 16));
        }
        failure("payload-too-large", () -> WebAuthnCrypto.decodeBase64Url("AAAAAAAAAAAAAAAA", 10));
        failure("malformed-request", () -> WebAuthnCrypto.decodeBase64Url(null, 16));

        assertThat(WebAuthnCrypto.aaguidToUuid(new byte[16])).isNull();
        assertThat(WebAuthnCrypto.aaguidToUuid(null)).isNull();
        assertThat(WebAuthnCrypto.aaguidToUuid(new byte[15])).isNull();
        byte[] aaguid = new byte[]{0x01, 0x23, 0x45, 0x67, (byte) 0x89, (byte) 0xAB,
                (byte) 0xCD, (byte) 0xEF, 0x01, 0x23, 0x45, 0x67, (byte) 0x89, (byte) 0xAB,
                (byte) 0xCD, (byte) 0xEF};
        assertThat(WebAuthnCrypto.aaguidToUuid(aaguid))
                .isEqualTo(UUID.fromString("01234567-89ab-cdef-0123-456789abcdef"));

        UUID userId = UUID.fromString("f47ac10b-58cc-4372-a567-0e02b2c3d479");
        byte[] uuidBytes = WebAuthnCrypto.uuidBytes(userId);
        assertThat(uuidBytes).hasSize(16);
        assertThat(WebAuthnCrypto.aaguidToUuid(uuidBytes)).isEqualTo(userId);
    }

    private static byte[] concat(byte[]... parts) {
        int length = 0;
        for (byte[] part : parts) {
            length += part.length;
        }
        byte[] result = new byte[length];
        int offset = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, result, offset, part.length);
            offset += part.length;
        }
        return result;
    }
}
