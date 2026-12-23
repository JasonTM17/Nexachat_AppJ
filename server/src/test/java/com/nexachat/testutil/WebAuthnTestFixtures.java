package com.nexachat.testutil;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared test fixtures for admin passkey tests: a tiny definite-length CBOR
 * encoder, EC P-256 / RSA key generation, COSE key and WebAuthn
 * registration/assertion payload builders and ES256 (DER and raw r||s) / RS256
 * assertion signing. Test-only; never used by production code.
 */
public final class WebAuthnTestFixtures {

    public static final int UP = 0x01;
    public static final int UV = 0x04;
    public static final int AT = 0x40;

    private WebAuthnTestFixtures() {
    }

    public static KeyPair ecP256() throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        return generator.generateKeyPair();
    }

    public static KeyPair rsa(int bits) throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(bits);
        return generator.generateKeyPair();
    }

    // ------------------------------------------------------------- CBOR encoder

    public static byte[] cbor(Object value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeCbor(out, value);
        return out.toByteArray();
    }

    private static void writeCbor(ByteArrayOutputStream out, Object value) {
        if (value == null) {
            out.write(0xF6);
        } else if (value instanceof Boolean bool) {
            out.write(bool ? 0xF5 : 0xF4);
        } else if (value instanceof Integer || value instanceof Long) {
            long number = ((Number) value).longValue();
            if (number >= 0) {
                writeTypeAndArgument(out, 0, number);
            } else {
                writeTypeAndArgument(out, 1, -1L - number);
            }
        } else if (value instanceof byte[] bytes) {
            writeTypeAndArgument(out, 2, bytes.length);
            out.writeBytes(bytes);
        } else if (value instanceof String text) {
            byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
            writeTypeAndArgument(out, 3, utf8.length);
            out.writeBytes(utf8);
        } else if (value instanceof List<?> list) {
            writeTypeAndArgument(out, 4, list.size());
            for (Object item : list) {
                writeCbor(out, item);
            }
        } else if (value instanceof Map<?, ?> map) {
            writeTypeAndArgument(out, 5, map.size());
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                writeCbor(out, entry.getKey());
                writeCbor(out, entry.getValue());
            }
        } else {
            throw new IllegalArgumentException("Unsupported CBOR test value: " + value.getClass());
        }
    }

    private static void writeTypeAndArgument(ByteArrayOutputStream out, int major, long argument) {
        int prefix = major << 5;
        if (argument < 24) {
            out.write(prefix | (int) argument);
        } else if (argument <= 0xFFL) {
            out.write(prefix | 24);
            out.write((int) argument);
        } else if (argument <= 0xFFFFL) {
            out.write(prefix | 25);
            out.write((int) (argument >>> 8) & 0xFF);
            out.write((int) argument & 0xFF);
        } else if (argument <= 0xFFFFFFFFL) {
            out.write(prefix | 26);
            for (int shift = 24; shift >= 0; shift -= 8) {
                out.write((int) (argument >>> shift) & 0xFF);
            }
        } else {
            out.write(prefix | 27);
            for (int shift = 56; shift >= 0; shift -= 8) {
                out.write((int) (argument >>> shift) & 0xFF);
            }
        }
    }

    // ----------------------------------------------------------- COSE key maps

    public static Map<Object, Object> coseMapEs256(ECPublicKey key) {
        Map<Object, Object> map = new LinkedHashMap<>();
        map.put(1L, 2L);
        map.put(3L, -7L);
        map.put(-1L, 1L);
        map.put(-2L, fixed32(key.getW().getAffineX()));
        map.put(-3L, fixed32(key.getW().getAffineY()));
        return map;
    }

    public static Map<Object, Object> coseMapRs256(RSAPublicKey key) {
        Map<Object, Object> map = new LinkedHashMap<>();
        map.put(1L, 3L);
        map.put(3L, -257L);
        map.put(-1L, unsigned(key.getModulus()));
        map.put(-2L, unsigned(key.getPublicExponent()));
        return map;
    }

    public static byte[] coseKeyEs256(ECPublicKey key) {
        return cbor(coseMapEs256(key));
    }

    public static byte[] coseKeyRs256(RSAPublicKey key) {
        return cbor(coseMapRs256(key));
    }

    public static byte[] coseKey(KeyPair keyPair, int algorithm) {
        if (algorithm == -7) {
            return coseKeyEs256((ECPublicKey) keyPair.getPublic());
        }
        if (algorithm == -257) {
            return coseKeyRs256((RSAPublicKey) keyPair.getPublic());
        }
        throw new IllegalArgumentException("Unsupported test algorithm " + algorithm);
    }

    public static byte[] unsigned(BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            byte[] trimmed = new byte[bytes.length - 1];
            System.arraycopy(bytes, 1, trimmed, 0, trimmed.length);
            return trimmed;
        }
        return bytes;
    }

    public static byte[] fixed32(BigInteger value) {
        byte[] source = unsigned(value);
        byte[] result = new byte[32];
        if (source.length > 32) {
            throw new IllegalArgumentException("Coordinate longer than 32 bytes");
        }
        System.arraycopy(source, 0, result, 32 - source.length, source.length);
        return result;
    }

    // -------------------------------------------------------------- authData

    public static byte[] authData(String rpId, int flags, long signCount,
                                  byte[] aaguid, byte[] credentialId, byte[] coseKey) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(sha256(rpId.getBytes(StandardCharsets.UTF_8)));
        out.write(flags & 0xFF);
        out.write((int) ((signCount >>> 24) & 0xFF));
        out.write((int) ((signCount >>> 16) & 0xFF));
        out.write((int) ((signCount >>> 8) & 0xFF));
        out.write((int) (signCount & 0xFF));
        if ((flags & AT) != 0 && credentialId != null) {
            byte[] guid = aaguid == null ? new byte[16] : aaguid;
            out.writeBytes(guid);
            out.write((credentialId.length >>> 8) & 0xFF);
            out.write(credentialId.length & 0xFF);
            out.writeBytes(credentialId);
            if (coseKey != null) {
                out.writeBytes(coseKey);
            }
        }
        return out.toByteArray();
    }

    public static byte[] registrationAuthData(String rpId, int flags, long signCount,
                                              byte[] aaguid, byte[] credentialId, byte[] coseKey) {
        return authData(rpId, flags, signCount, aaguid, credentialId, coseKey);
    }

    public static byte[] assertionAuthData(String rpId, int flags, long signCount) {
        return authData(rpId, flags, signCount, null, null, null);
    }

    public static byte[] attestationObjectNone(byte[] authData) {
        Map<Object, Object> map = new LinkedHashMap<>();
        map.put("fmt", "none");
        map.put("attStmt", new LinkedHashMap<>());
        map.put("authData", authData);
        return cbor(map);
    }

    public static byte[] attestationObject(byte[] authData, String fmt, Map<?, ?> attStmt) {
        Map<Object, Object> map = new LinkedHashMap<>();
        map.put("fmt", fmt);
        map.put("attStmt", attStmt);
        map.put("authData", authData);
        return cbor(map);
    }

    public static byte[] attestationObjectFor(KeyPair keyPair, int algorithm, byte[] credentialId,
                                              String rpId, int flags, long signCount, byte[] aaguid) {
        byte[] authData = registrationAuthData(rpId, flags, signCount, aaguid, credentialId,
                coseKey(keyPair, algorithm));
        return attestationObjectNone(authData);
    }

    // -------------------------------------------------------------- clientData

    public static byte[] clientDataJson(String type, String challenge, String origin) {
        return clientDataJson(type, challenge, origin, false);
    }

    public static byte[] clientDataJson(String type, String challenge, String origin, boolean crossOrigin) {
        String json = "{\"type\":\"" + type + "\",\"challenge\":\"" + challenge
                + "\",\"origin\":\"" + origin + "\",\"crossOrigin\":" + crossOrigin + "}";
        return json.getBytes(StandardCharsets.UTF_8);
    }

    // -------------------------------------------------------------- signatures

    public static byte[] signEs256Der(KeyPair keyPair, byte[] authData, byte[] clientDataJson)
            throws GeneralSecurityException {
        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(keyPair.getPrivate());
        signer.update(authData);
        signer.update(sha256(clientDataJson));
        return signer.sign();
    }

    /** Signs and returns the raw 64-byte {@code r || s} form some authenticators emit. */
    public static byte[] signEs256Raw(KeyPair keyPair, byte[] authData, byte[] clientDataJson)
            throws GeneralSecurityException {
        byte[] der = signEs256Der(keyPair, authData, clientDataJson);
        List<BigInteger> integers = parseDerIntegers(der);
        byte[] raw = new byte[64];
        byte[] r = fixed32(integers.get(0));
        byte[] s = fixed32(integers.get(1));
        System.arraycopy(r, 0, raw, 0, 32);
        System.arraycopy(s, 0, raw, 32, 32);
        return raw;
    }

    public static byte[] signRs256(KeyPair keyPair, byte[] authData, byte[] clientDataJson)
            throws GeneralSecurityException {
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(keyPair.getPrivate());
        signer.update(authData);
        signer.update(sha256(clientDataJson));
        return signer.sign();
    }

    public static List<BigInteger> parseDerIntegers(byte[] der) {
        int offset = 2;
        List<BigInteger> result = new ArrayList<>(2);
        for (int i = 0; i < 2; i++) {
            if ((der[offset] & 0xFF) != 0x02) {
                throw new IllegalArgumentException("Expected DER INTEGER");
            }
            int length = der[offset + 1] & 0xFF;
            byte[] magnitude = new byte[length];
            System.arraycopy(der, offset + 2, magnitude, 0, length);
            result.add(new BigInteger(1, magnitude));
            offset += 2 + length;
        }
        return result;
    }

    public static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (GeneralSecurityException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static String b64(byte[] bytes) {
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static byte[] aaguid(int fill) {
        byte[] bytes = new byte[16];
        java.util.Arrays.fill(bytes, (byte) fill);
        return bytes;
    }
}
