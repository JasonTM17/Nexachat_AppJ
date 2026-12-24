package com.nexachat.feature.bot.owner;


import com.nexachat.feature.bot.owner.dto.FreshBotCredentialDto;
import com.nexachat.feature.bot.owner.model.FreshTokenEvent;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.DeliveryDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.OwnerBotDto;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public final class FreshTokenEventTest {
    private static final String BOT_ID = "11111111-1111-4111-8111-111111111111";
    private static final String OP_ID = "22222222-2222-4222-8222-222222222222";
    private static final FreshTokenEvent.Scope SCOPE =
            new FreshTokenEvent.Scope(4L, BOT_ID, OP_ID);

    @Test public void receiptNonReplay() {
        FreshBotCredentialDto dto = new FreshBotCredentialDto(validBot(), "nxb_receipt_token_123", 1L);
        FreshTokenEvent event = FreshTokenEvent.fromCredential(SCOPE, dto);
        assertNotNull(event);
        assertTrue("credential token ref consumed by event", dto.isConsumed());
        assertNull("consumed credential cannot build a second event",
                FreshTokenEvent.fromCredential(SCOPE, dto));
        assertFalse(event.toString().contains("nxb_receipt_token_123"));
        assertFalse(event.toString().contains("receipt_token"));

        char[] taken = event.take(SCOPE);
        assertNotNull(taken);
        assertEquals("nxb_receipt_token_123", new String(taken));
        Arrays.fill(taken, '\0');
        assertNull("receipt cannot replay after first consume", event.take(SCOPE));
        assertNull(event.take(4L, BOT_ID, OP_ID));
        assertTrue(event.isConsumed());
        assertFalse(event.toString().contains("nxb_receipt_token_123"));

        assertFalse("event must not be serializable",
                java.io.Serializable.class.isAssignableFrom(FreshTokenEvent.class));
        for (Field field : FreshTokenEvent.class.getDeclaredFields()) {
            if ("token".equals(field.getName())) {
                assertEquals("token must be an owned char buffer, not an immutable String",
                        char[].class, field.getType());
                assertFalse(Modifier.isStatic(field.getModifiers()));
            }
            assertFalse("no static token storage", Modifier.isStatic(field.getModifiers())
                    && field.getName().toLowerCase(java.util.Locale.ROOT).contains("token"));
        }
    }

    @Test public void scopeMismatchScrubsEventSoStaleConsumersCannotReplay() {
        FreshTokenEvent wrongEpoch = new FreshTokenEvent(SCOPE, "secret_a".toCharArray());
        assertNull(wrongEpoch.take(new FreshTokenEvent.Scope(5L, BOT_ID, OP_ID)));
        assertNull("mismatched epoch spends/scrubs the event", wrongEpoch.take(SCOPE));

        FreshTokenEvent wrongBot = new FreshTokenEvent(SCOPE, "secret_b".toCharArray());
        assertNull(wrongBot.take(new FreshTokenEvent.Scope(4L, "other-bot", OP_ID)));
        assertNull(wrongBot.take(SCOPE));

        FreshTokenEvent wrongOp = new FreshTokenEvent(SCOPE, "secret_c".toCharArray());
        assertNull(wrongOp.take(new FreshTokenEvent.Scope(4L, BOT_ID, "other-op")));
        assertNull(wrongOp.take(SCOPE));

        FreshTokenEvent nullScope = new FreshTokenEvent(SCOPE, "secret_d".toCharArray());
        assertNull(nullScope.take(4L, BOT_ID, null));
        assertNull(nullScope.take(SCOPE));

        FreshTokenEvent matching = new FreshTokenEvent(SCOPE, null, "secret_e".toCharArray());
        assertEquals("secret_e", new String(matching.take(4L, BOT_ID, OP_ID)));
    }

    @Test public void backgroundDismissDestroyAndSessionScrubToken() {
        String[] labels = {"background", "dismiss", "destroy", "session"};
        for (String label : labels) {
            FreshTokenEvent event = new FreshTokenEvent(SCOPE, ("secret_" + label).toCharArray());
            switch (label) {
                case "background": event.onBackground(); break;
                case "dismiss": event.dismiss(); break;
                case "destroy": event.onDestroy(); break;
                default: event.onSessionChanged(); break;
            }
            assertTrue(event.isCleared());
            assertNull(event.take(SCOPE));
            assertFalse(event.toString().contains("secret_" + label));
            assertTrue(event.toString().contains("<cleared>"));
        }
        FreshTokenEvent cleared = new FreshTokenEvent(SCOPE, new char[0]);
        assertNull(cleared.take(SCOPE));
        assertTrue(cleared.isConsumed());
    }

    @Test public void uncertainOperationRequiresExplicitNewRotateNotReplay() {
        FreshBotCredentialDto dto = new FreshBotCredentialDto(validBot(), "lost_token", 2L);
        FreshTokenEvent first = FreshTokenEvent.fromCredential(SCOPE, dto);
        assertNotNull(first);
        // Receipt was lost/backgrounded before the token was shown/used.
        first.onBackground();
        assertNull(first.take(SCOPE));
        assertNull("lost token cannot be replayed from the consumed credential",
                FreshTokenEvent.fromCredential(SCOPE, dto));

        // Explicit rotate produces a new operation-bound event only.
        FreshTokenEvent.Scope rotatedScope =
                new FreshTokenEvent.Scope(4L, BOT_ID, "33333333-3333-4333-8333-333333333333");
        FreshBotCredentialDto rotatedDto =
                new FreshBotCredentialDto(validBot(), "rotated_new_token", 3L);
        FreshTokenEvent rotated = FreshTokenEvent.fromCredential(rotatedScope, rotatedDto);
        assertNotNull(rotated);
        assertNull("old scope cannot consume new rotation event", rotated.take(SCOPE));
        FreshTokenEvent fresh = FreshTokenEvent.fromCredential(rotatedScope,
                new FreshBotCredentialDto(validBot(), "explicit_rotate_token", 4L));
        assertNotNull(fresh);
        char[] taken = fresh.take(rotatedScope);
        assertNotNull(taken);
        assertEquals("explicit_rotate_token", new String(taken));
        Arrays.fill(taken, '\0');
    }

    private static OwnerBotDto validBot() {
        DeliveryDto delivery = new DeliveryDto("POLLING", null, false, 0L, 0L,
                null, null, null, null, 0L);
        return new OwnerBotDto(BOT_ID, "my_test_bot", "My Bot", "Desc", true,
                List.of(), 3L, true, 2L, "2026-12-23T00:00:00Z", delivery);
    }
}
