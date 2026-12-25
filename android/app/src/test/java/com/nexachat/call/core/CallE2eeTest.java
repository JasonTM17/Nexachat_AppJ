package com.nexachat.call.core;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
public final class CallE2eeTest {
    // Fixed P-256 vector shared with the web implementation (site/social/call-e2ee.js):
    // generated with WebCrypto and derived through deriveRawCallE2eeKeys().
    private static final String CONVERSATION_ID = "11111111-2222-4333-8444-555555555555";
    private static final String CALL_ID = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee";
    private static final String SCOPE =
            "1:1|" + CONVERSATION_ID + "|" + CALL_ID;
    private static final String PUB_A =
            "BEIPIBV2RVmt3FsxtRUUygi2TeOiDCMDCADeQt37grTfah5yzyCT1MwxfJqmh0PAEb-TZLTzCOpGNV7cUtD-TPw";
    private static final String PUB_B =
            "BLGmWxlK4dMHiEx07KMjJPaukTit_nAIfF8VeBibVYl4u8Rv4bGZ5amN-2sYeojS8Ye1pTLXzAeGXmYBCIEQLz8";
    private static final String PKCS8_A =
            "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQghamLYXaVhQv39H3LwXdFi5/IX9BJGVyEPkFJTyiPu8ahRANCAARCDyAVdkVZrdxbMbUVFMoItk3jogwjAwgA3kLd+4K032oecs8gk9TMMXyapodDwBG/k2S08wjqRjVe3FLQ/kz8";
    private static final String PKCS8_B =
            "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQg6Il0xmawgtQZ4SDsbz2buB2qYysv9azdhBxBlQB3PjihRANCAASxplsZSuHTB4hMdOyjIyT2rpE4rf5wCHxfFXgYm1WJeLvEb+GxmeWpjftrGHqI0vGHtaUy18wHhl5mAQiBEC8/";
    private static final String KEY_A_TO_B =
            "29a3952a81fc62834ad90cae22ad3572da29c58fb6ce2c95c2a5232b63c94e15";
    private static final String KEY_B_TO_A =
            "c1af56468a056e9185513f99d8e65b145281999d710ffb5a2cb393447a7fc255";
    private static final String SAS = "B611-B473";
    private static final String TRANSCRIPT =
            "nexachat-call-e2ee-v1|android-v1|" + SCOPE + "|a:" + PUB_A + "|b:" + PUB_B;

    // Second fixed vector: the same web-v1 inputs/expected outputs the web implementation
    // passes in tools/site-tests/call-e2ee.test.mjs. Provenance: JWK private keys A/B below,
    // PKCS#8 DER base64 is the same key material re-encoded for java.security.
    private static final String WEB_PUB_A =
            "BB-mnuL8eERZKN3wtt8TTVgOQtU8KwgmN9ePdic2UTDxRP00IW0WJqj0-RndGp6WwICKEZFS-6Pof0D8pqtM-_4";
    private static final String WEB_PUB_B =
            "BNSytj3cQPf-z70_qqpfWi8CZueMAGyCaHFZXgZqMW20rLXXeZADGFkm7VGZYJ3AIHCgl7-6nwubGgtYp9GM4c8";
    private static final String WEB_PKCS8_A =
            "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQg1QAW245brEZrOvtyinfxIcIwPuz7jqd/Gt8iMr4aACyhRANCAAQfpp7i/HhEWSjd8LbfE01YDkLVPCsIJjfXj3YnNlEw8UT9NCFtFiao9PkZ3RqelsCAihGRUvuj6H9A/KarTPv+";
    private static final String WEB_PKCS8_B =
            "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgJ5y0bLQtaGwRVLcPO8boyVqEgJxA3pa5r+IfDBAA79GhRANCAATUsrY93ED3/s+9P6qqX1ovAmbnjABsgmhxWV4GajFttKy113mQAxhZJu1RmWCdwCBwoJe/up8LmxoLWKfRjOHP";
    private static final String WEB_SCOPE =
            "1:1|11111111-1111-4111-8111-111111111111|22222222-2222-4222-8222-222222222222";
    private static final String WEB_TRANSCRIPT =
            "nexachat-call-e2ee-v1|web-v1|" + WEB_SCOPE
                    + "|a:" + WEB_PUB_A + "|b:" + WEB_PUB_B;
    private static final String WEB_KEY_A_TO_B =
            "298204a7ea7784659d31a8eadd8f0583361c496b8b76c8ecf370ee96fd016e4b";
    private static final String WEB_KEY_B_TO_A =
            "91409f21fd8b13bc6cc64789478c19625c9b2055711d2fa2bae5cd9a6b97e573";
    private static final String WEB_SAS = "F609-E467";

    @Test
    public void webV1VectorMatchesWebImplementationByteForByte() throws Exception {
        assertTrue(CallE2ee.isValidPublicKey(WEB_PUB_A));
        assertTrue(CallE2ee.isValidPublicKey(WEB_PUB_B));
        assertEquals(WEB_TRANSCRIPT, CallE2ee.transcript("web-v1", WEB_SCOPE, WEB_PUB_A, WEB_PUB_B));

        KeyFactory factory = KeyFactory.getInstance("EC");
        PrivateKey privateA = factory.generatePrivate(
                new PKCS8EncodedKeySpec(Base64.getDecoder().decode(WEB_PKCS8_A)));
        PrivateKey privateB = factory.generatePrivate(
                new PKCS8EncodedKeySpec(Base64.getDecoder().decode(WEB_PKCS8_B)));

        CallE2ee.Material roleA = CallE2ee.derive(
                privateA, WEB_PUB_A, WEB_PUB_B, true, "web-v1", WEB_SCOPE);
        CallE2ee.Material roleB = CallE2ee.derive(
                privateB, WEB_PUB_B, WEB_PUB_A, false, "web-v1", WEB_SCOPE);

        assertEquals("keyAtoB", WEB_KEY_A_TO_B, hex(roleA.getSendKey()));
        assertEquals("keyBtoA", WEB_KEY_B_TO_A, hex(roleA.getReceiveKey()));
        assertEquals("keyBtoA", WEB_KEY_B_TO_A, hex(roleB.getSendKey()));
        assertEquals("keyAtoB", WEB_KEY_A_TO_B, hex(roleB.getReceiveKey()));
        assertEquals("SAS", WEB_SAS, roleA.getCode());
        assertEquals("SAS", WEB_SAS, roleB.getCode());
    }

    @Test
    public void deterministicVectorMatchesWebImplementation() throws Exception {
        KeyFactory factory = KeyFactory.getInstance("EC");
        PrivateKey privateA = factory.generatePrivate(
                new PKCS8EncodedKeySpec(Base64.getDecoder().decode(PKCS8_A)));
        PrivateKey privateB = factory.generatePrivate(
                new PKCS8EncodedKeySpec(Base64.getDecoder().decode(PKCS8_B)));

        assertEquals(TRANSCRIPT, CallE2ee.transcript("android-v1", SCOPE, PUB_A, PUB_B));

        CallE2ee.Material caller = CallE2ee.derive(
                privateA, PUB_A, PUB_B, true, "android-v1", SCOPE);
        CallE2ee.Material callee = CallE2ee.derive(
                privateB, PUB_B, PUB_A, false, "android-v1", SCOPE);

        assertEquals(KEY_A_TO_B, hex(caller.getSendKey()));
        assertEquals(KEY_B_TO_A, hex(caller.getReceiveKey()));
        assertEquals(KEY_B_TO_A, hex(callee.getSendKey()));
        assertEquals(KEY_A_TO_B, hex(callee.getReceiveKey()));
        assertEquals(SAS, caller.getCode());
        assertEquals(SAS, callee.getCode());
    }

    @Test
    public void prepareAndCompleteHandshakeProducesMirroredKeysAndSameSas() throws Exception {
        CallE2ee.CallerInvite invite = CallE2ee.prepareCallerInvite(CONVERSATION_ID, CALL_ID);
        CallSignal.E2ee offer = invite.getOffer();
        assertTrue(CallE2ee.isValidInviteOffer(offer));
        assertTrue(CallE2ee.supportsAndroidMode(offer));
        assertEquals(Integer.valueOf(1), offer.getV());
        assertEquals(List.of("android-v1"), offer.getModes());
        assertFalse(offer.isRequired());
        assertEquals(87, offer.getPub().length());
        assertTrue(CallE2ee.isValidPublicKey(offer.getPub()));

        CallE2ee.Accepter accepter = CallE2ee.prepareAccepter(CONVERSATION_ID, CALL_ID, offer);
        CallSignal.E2ee answer = accepter.getAnswer();
        assertTrue(CallE2ee.isValidAccept(answer));
        assertEquals(Integer.valueOf(1), answer.getV());
        assertEquals("android-v1", answer.getMode());
        assertTrue(CallE2ee.isValidPublicKey(answer.getPub()));
        assertEquals(87, answer.getPub().length());

        CallE2ee.Material caller =
                CallE2ee.completeCaller(invite, CONVERSATION_ID, CALL_ID, answer);
        CallE2ee.Material callee = accepter.getMaterial();

        assertArrayEquals(caller.getSendKey(), callee.getReceiveKey());
        assertArrayEquals(caller.getReceiveKey(), callee.getSendKey());
        assertEquals(caller.getCode(), callee.getCode());
        assertTrue(caller.getCode().matches("[0-9A-F]{4}-[0-9A-F]{4}"));
        assertFalse(Arrays.equals(caller.getSendKey(), caller.getReceiveKey()));
        assertFalse(PUB_A.equals(answer.getPub()));
    }

    @Test
    public void callerIdentityIsConsumedEvenWhenCompleteFails() throws Exception {
        CallE2ee.CallerInvite invite = CallE2ee.prepareCallerInvite(CONVERSATION_ID, CALL_ID);
        CallE2ee.Accepter accepter =
                CallE2ee.prepareAccepter(CONVERSATION_ID, CALL_ID, invite.getOffer());
        CallSignal.E2ee tampered = CallSignal.E2ee.accept(
                1, "android-v1", PUB_A); // callee reused the caller key: still a valid accept shape
        CallE2ee.Material material =
                CallE2ee.completeCaller(invite, CONVERSATION_ID, CALL_ID, tampered);
        assertNotNull(material);
        material.destroy();
        assertThrows(CallE2ee.E2eeException.class,
                () -> CallE2ee.completeCaller(invite, CONVERSATION_ID, CALL_ID, accepter.getAnswer()));
    }

    @Test
    public void rejectsInvalidOrUnsupportedAnswers() throws Exception {
        CallE2ee.CallerInvite invite = CallE2ee.prepareCallerInvite(CONVERSATION_ID, CALL_ID);
        CallSignal.E2ee answer =
                CallE2ee.prepareAccepter(CONVERSATION_ID, CALL_ID, invite.getOffer()).getAnswer();

        // Mode was never offered by this android-v1 caller.
        CallE2ee.CallerInvite second = CallE2ee.prepareCallerInvite(CONVERSATION_ID, CALL_ID);
        assertThrows(CallE2ee.E2eeException.class, () -> CallE2ee.completeCaller(
                second, CONVERSATION_ID, CALL_ID,
                CallSignal.E2ee.accept(1, "web-v1", answer.getPub())));
        // Wrong version.
        CallE2ee.CallerInvite third = CallE2ee.prepareCallerInvite(CONVERSATION_ID, CALL_ID);
        assertThrows(CallE2ee.E2eeException.class, () -> CallE2ee.completeCaller(
                third, CONVERSATION_ID, CALL_ID,
                CallSignal.E2ee.accept(2, "android-v1", answer.getPub())));
        // Off-curve public key with valid encoding shape.
        String badPub = flipLastChar(answer.getPub());
        CallE2ee.CallerInvite fourth = CallE2ee.prepareCallerInvite(CONVERSATION_ID, CALL_ID);
        assertThrows(CallE2ee.E2eeException.class, () -> CallE2ee.completeCaller(
                fourth, CONVERSATION_ID, CALL_ID,
                CallSignal.E2ee.accept(1, "android-v1", badPub)));
        // Missing answer.
        CallE2ee.CallerInvite fifth = CallE2ee.prepareCallerInvite(CONVERSATION_ID, CALL_ID);
        assertThrows(CallE2ee.E2eeException.class,
                () -> CallE2ee.completeCaller(fifth, CONVERSATION_ID, CALL_ID, null));
        // Scope mismatch (different call id) still derives a different transcript, so a
        // valid shape from another call is rejected only when validation fails; verify
        // malformed scope is rejected before deriving.
        CallE2ee.CallerInvite sixth = CallE2ee.prepareCallerInvite(CONVERSATION_ID, CALL_ID);
        assertThrows(CallE2ee.E2eeException.class,
                () -> CallE2ee.completeCaller(sixth, " ", CALL_ID, answer));
    }

    @Test
    public void calleeAcceptsMixedOfferChoosingAndroidAndRejectsWebOnlyOffer() throws Exception {
        CallE2ee.CallerInvite invite = CallE2ee.prepareCallerInvite(CONVERSATION_ID, CALL_ID);
        String pub = invite.getOffer().getPub();

        CallSignal.E2ee webOnly = CallSignal.E2ee.invite(1, List.of("web-v1"), pub, false);
        assertTrue(CallE2ee.isValidInviteOffer(webOnly));
        assertFalse(CallE2ee.supportsAndroidMode(webOnly));
        assertThrows(CallE2ee.E2eeException.class,
                () -> CallE2ee.prepareAccepter(CONVERSATION_ID, CALL_ID, webOnly));

        CallSignal.E2ee mixed =
                CallSignal.E2ee.invite(1, List.of("web-v1", "android-v1"), pub, true);
        CallE2ee.Accepter accepter = CallE2ee.prepareAccepter(CONVERSATION_ID, CALL_ID, mixed);
        assertEquals("android-v1", accepter.getAnswer().getMode());
        CallE2ee.Material caller =
                CallE2ee.completeCaller(invite, CONVERSATION_ID, CALL_ID, accepter.getAnswer());
        assertArrayEquals(caller.getSendKey(), accepter.getMaterial().getReceiveKey());
        assertArrayEquals(caller.getReceiveKey(), accepter.getMaterial().getSendKey());
        assertEquals(caller.getCode(), accepter.getMaterial().getCode());
    }

    @Test
    public void offerAndAnswerShapeValidationMirrorsServerContract() throws Exception {
        String pub = CallE2ee.prepareCallerInvite(CONVERSATION_ID, CALL_ID).getOffer().getPub();
        assertTrue(CallE2ee.isValidPublicKey(pub));

        assertFalse(CallE2ee.isValidInviteOffer(null));
        assertFalse(CallE2ee.supportsAndroidMode(null));
        assertFalse(CallE2ee.isValidInviteOffer(CallSignal.E2ee.invite(2, List.of("android-v1"), pub, false)));
        assertFalse(CallE2ee.isValidInviteOffer(CallSignal.E2ee.invite(1, List.of(), pub, false)));
        assertFalse(CallE2ee.isValidInviteOffer(CallSignal.E2ee.invite(1, List.of("android-v1", "android-v1"), pub, false)));
        assertFalse(CallE2ee.isValidInviteOffer(CallSignal.E2ee.invite(1, List.of("web-v1", "android-v1", "web-v1"), pub, false)));
        assertFalse(CallE2ee.isValidInviteOffer(CallSignal.E2ee.invite(1, List.of("hologram-v1"), pub, false)));
        assertFalse(CallE2ee.isValidInviteOffer(CallSignal.E2ee.invite(1,
                List.of("web-v1", "android-v1", "web-v1", "android-v1", "web-v1"), pub, false)));
        List<String> withNull = Arrays.asList("android-v1", null);
        assertFalse(CallE2ee.isValidInviteOffer(CallSignal.E2ee.invite(1, withNull, pub, false)));
        assertFalse(CallE2ee.isValidInviteOffer(new CallSignal.E2ee(1, List.of("android-v1"), "android-v1", pub, false)));
        assertFalse(CallE2ee.isValidInviteOffer(CallSignal.E2ee.invite(1, List.of("android-v1"), "not-a-key", false)));
        assertTrue(CallE2ee.isValidInviteOffer(CallSignal.E2ee.invite(1, List.of("android-v1"), pub, true)));

        CallSignal.E2ee answer = CallSignal.E2ee.accept(1, "android-v1", pub);
        assertTrue(CallE2ee.isValidAccept(answer));
        assertFalse(CallE2ee.isValidAccept(null));
        assertFalse(CallE2ee.isValidAccept(CallSignal.E2ee.accept(2, "android-v1", pub)));
        assertFalse(CallE2ee.isValidAccept(CallSignal.E2ee.accept(1, "hologram-v1", pub)));
        assertFalse(CallE2ee.isValidAccept(CallSignal.E2ee.accept(1, "android-v1", flipLastChar(pub))));
        assertFalse(CallE2ee.isValidAccept(new CallSignal.E2ee(1, List.of("android-v1"), "android-v1", pub, null)));
        assertFalse(CallE2ee.isValidAccept(new CallSignal.E2ee(1, null, "android-v1", pub, true)));
        assertFalse(CallE2ee.isValidAccept(new CallSignal.E2ee(1, null, null, pub, null)));
    }

    @Test
    public void publicKeyValidationRejectsMalformedBase64PrefixAndOffCurvePoints() throws Exception {
        String pub = CallE2ee.prepareCallerInvite(CONVERSATION_ID, CALL_ID).getOffer().getPub();
        assertTrue(CallE2ee.isValidPublicKey(pub));

        assertFalse(CallE2ee.isValidPublicKey(null));
        assertFalse(CallE2ee.isValidPublicKey(""));
        assertFalse(CallE2ee.isValidPublicKey(pub.substring(0, 86)));
        assertFalse(CallE2ee.isValidPublicKey(pub + "A"));
        assertFalse(CallE2ee.isValidPublicKey(pub.substring(0, 86) + "="));
        assertFalse(CallE2ee.isValidPublicKey(pub.substring(0, 86) + "+"));
        assertFalse(CallE2ee.isValidPublicKey(flipLastChar(pub)));

        byte[] decoded = Base64.getUrlDecoder().decode(pub);
        byte[] compressedPrefix = decoded.clone();
        compressedPrefix[0] = 0x02;
        String wrongPrefix = Base64.getUrlEncoder().withoutPadding().encodeToString(compressedPrefix);
        assertEquals(87, wrongPrefix.length());
        assertFalse(CallE2ee.isValidPublicKey(wrongPrefix));

        byte[] shortKey = Arrays.copyOf(decoded, 64);
        assertFalse(CallE2ee.isValidPublicKey(
                Base64.getUrlEncoder().withoutPadding().encodeToString(shortKey)));
    }

    @Test
    public void materialDefensivelyCopiesKeysAndWipesOnDestroy() {
        byte[] send = new byte[32];
        byte[] receive = new byte[32];
        Arrays.fill(send, (byte) 0x11);
        Arrays.fill(receive, (byte) 0x22);
        CallE2ee.Material material = new CallE2ee.Material(send, receive, "ABCD-1234");

        send[0] = 0x7f;
        receive[0] = 0x7f;
        byte[] sendCopy = material.getSendKey();
        byte[] receiveCopy = material.getReceiveKey();
        assertEquals((byte) 0x11, sendCopy[0]);
        assertEquals((byte) 0x22, receiveCopy[0]);
        sendCopy[0] = 0x01;
        receiveCopy[0] = 0x01;
        assertEquals((byte) 0x11, material.getSendKey()[0]);
        assertEquals((byte) 0x22, material.getReceiveKey()[0]);

        material.destroy();
        assertArrayEquals(new byte[32], material.getSendKey());
        assertArrayEquals(new byte[32], material.getReceiveKey());
        assertEquals("ABCD-1234", material.getCode());

        assertThrows(IllegalArgumentException.class,
                () -> new CallE2ee.Material(new byte[31], new byte[32], "ABCD-1234"));
        assertThrows(IllegalArgumentException.class,
                () -> new CallE2ee.Material(new byte[32], new byte[32], null));
    }

    @Test
    public void scopeTranscriptAndLabelMatchTheProtocol() throws Exception {
        assertEquals("nexachat-call-e2ee-v1", CallE2ee.LABEL);
        assertEquals(1, CallE2ee.VERSION);
        assertEquals("android-v1", CallE2ee.MODE_ANDROID_V1);
        assertEquals("web-v1", CallE2ee.MODE_WEB_V1);
        assertEquals(4, CallE2ee.MAX_MODES);
        assertEquals("1:1|conv|call", CallE2ee.scopeFor("conv", "call"));
        assertThrows(CallE2ee.E2eeException.class, () -> CallE2ee.scopeFor("", "call"));
        assertThrows(CallE2ee.E2eeException.class, () -> CallE2ee.scopeFor("conv", null));
        assertThrows(CallE2ee.E2eeException.class,
                () -> CallE2ee.transcript("hologram-v1", SCOPE, PUB_A, PUB_B));
        assertEquals("nexachat-call-e2ee-v1".getBytes(StandardCharsets.UTF_8).length, 21);
    }

    private static String flipLastChar(String pub) {
        char last = pub.charAt(pub.length() - 1);
        char replacement = last == 'A' ? 'B' : 'A';
        return pub.substring(0, pub.length() - 1) + replacement;
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(String.format("%02x", value));
        return result.toString();
    }
}
