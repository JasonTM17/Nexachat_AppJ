package com.nexachat.feature.chat.model;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import com.nexachat.R;
import com.nexachat.core.ui.components.MessageGroupPosition;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.model.DeliveryStatus;
import java.util.Collections;
import java.util.List;
import org.junit.Test;
public final class ChatBubbleRulesTest {

    @Test
    public void senderNamePaletteIndexIsStableAndBounded() {
        assertEquals(4, ChatBubbleRules.resolveSenderPaletteIndex("sender-42"));
        assertEquals(7, ChatBubbleRules.resolveSenderPaletteIndex("alice-7"));
        assertEquals(4, ChatBubbleRules.resolveSenderPaletteIndex("peer-99"));
        assertEquals(4, ChatBubbleRules.resolveSenderPaletteIndex("sender-42"));

        assertEquals(0, ChatBubbleRules.resolveSenderPaletteIndex(null));
        assertTrue(ChatBubbleRules.resolveSenderPaletteIndex("boundary-x") >= 0);
        assertTrue(ChatBubbleRules.resolveSenderPaletteIndex("boundary-x")
                < ChatBubbleRules.SENDER_PALETTE_SIZE);
    }

    @Test
    public void uuidShapedSenderIdsDoNotCollapseOntoOnePaletteSlot() {
        // Modulo 8 reads only the low 3 bits of String.hashCode(); sequential
        // UUIDs all landed on one slot before the spreader was added.
        java.util.Set<Integer> slots = new java.util.HashSet<>();
        slots.add(ChatBubbleRules.resolveSenderPaletteIndex(
                "11111111-1111-4111-8111-111111111111"));
        slots.add(ChatBubbleRules.resolveSenderPaletteIndex(
                "22222222-2222-4222-8222-222222222222"));
        slots.add(ChatBubbleRules.resolveSenderPaletteIndex(
                "33333333-3333-4333-8333-333333333333"));
        slots.add(ChatBubbleRules.resolveSenderPaletteIndex(
                "44444444-4444-4444-8444-444444444444"));
        assertTrue("sequential UUIDs must color at least three senders distinctly",
                slots.size() >= 3);
    }

    @Test
    public void bubbleRowPaddingKeepsRunsTightAndGroupsSeparated() {
        // 1dp + 1dp inside a same-sender run, 5dp + 5dp between sender groups.
        assertEquals(5, ChatBubbleRules.bubbleRowPaddingTopDp(MessageGroupPosition.SINGLE));
        assertEquals(5, ChatBubbleRules.bubbleRowPaddingBottomDp(MessageGroupPosition.SINGLE));
        assertEquals(5, ChatBubbleRules.bubbleRowPaddingTopDp(MessageGroupPosition.FIRST));
        assertEquals(1, ChatBubbleRules.bubbleRowPaddingBottomDp(MessageGroupPosition.FIRST));
        assertEquals(1, ChatBubbleRules.bubbleRowPaddingTopDp(MessageGroupPosition.MIDDLE));
        assertEquals(1, ChatBubbleRules.bubbleRowPaddingBottomDp(MessageGroupPosition.MIDDLE));
        assertEquals(1, ChatBubbleRules.bubbleRowPaddingTopDp(MessageGroupPosition.LAST));
        assertEquals(5, ChatBubbleRules.bubbleRowPaddingBottomDp(MessageGroupPosition.LAST));

        int insideRun = ChatBubbleRules.bubbleRowPaddingBottomDp(MessageGroupPosition.FIRST)
                + ChatBubbleRules.bubbleRowPaddingTopDp(MessageGroupPosition.MIDDLE);
        int betweenGroups = ChatBubbleRules.bubbleRowPaddingBottomDp(MessageGroupPosition.LAST)
                + ChatBubbleRules.bubbleRowPaddingTopDp(MessageGroupPosition.FIRST);
        assertEquals("adjacent same-sender bubbles stay 2dp apart", 2, insideRun);
        assertEquals("sender groups breathe 10dp apart", 10, betweenGroups);
        assertTrue(betweenGroups >= 4 * insideRun);
    }

    @Test
    public void tailCornerOnlyTucksTheLastOrSingleBubbleOnTheSenderSide() {
        for (boolean tailOnRight : new boolean[] {true, false}) {
            int bottomSenderCorner = tailOnRight ? 2 : 3;
            for (MessageGroupPosition position : MessageGroupPosition.values()) {
                boolean[] tail = ChatBubbleRules.bubbleTailCorners(position, tailOnRight);
                boolean expected = position == MessageGroupPosition.SINGLE
                        || position == MessageGroupPosition.LAST;
                for (int corner = 0; corner < 4; corner++) {
                    assertEquals(position + " right=" + tailOnRight + " corner=" + corner,
                            expected && corner == bottomSenderCorner, tail[corner]);
                }
            }
        }
    }

    @Test
    public void tailCornerMirrorsForRtlAndNeverCollidesWithMergedJoins() {
        for (MessageGroupPosition position : MessageGroupPosition.values()) {
            for (boolean tailOnRight : new boolean[] {true, false}) {
                boolean[] merged = ChatBubbleRules.bubbleMergedCorners(position, tailOnRight);
                boolean[] tail = ChatBubbleRules.bubbleTailCorners(position, tailOnRight);
                for (int corner = 0; corner < 4; corner++) {
                    assertFalse(position + " cannot be both joined and tail",
                            merged[corner] && tail[corner]);
                }
            }
        }
        assertArrayEquals(new boolean[] {false, false, true, false},
                ChatBubbleRules.bubbleTailCorners(MessageGroupPosition.SINGLE, true));
        assertArrayEquals(new boolean[] {false, false, false, true},
                ChatBubbleRules.bubbleTailCorners(MessageGroupPosition.SINGLE, false));
        assertArrayEquals(new boolean[] {false, false, false, true},
                ChatBubbleRules.bubbleTailCorners(MessageGroupPosition.LAST, false));
        assertArrayEquals(new boolean[] {false, false, true, false},
                ChatBubbleRules.bubbleTailCorners(MessageGroupPosition.LAST, true));
        assertArrayEquals(new boolean[] {false, false, false, false},
                ChatBubbleRules.bubbleTailCorners(MessageGroupPosition.FIRST, true));
        assertArrayEquals(new boolean[] {false, false, false, false},
                ChatBubbleRules.bubbleTailCorners(MessageGroupPosition.MIDDLE, false));
    }

    @Test
    public void cornerRadiiApplyOuterJoinAndTailPolicy() {
        float outer = 22f;
        float join = 10f;
        float tail = 8f;
        // Order: TL, TR, BR, BL (each pair duplicated for GradientDrawable).
        assertArrayEquals(new float[] {22, 22, 22, 22, 8, 8, 22, 22},
                ChatBubbleRules.bubbleCornerRadii(MessageGroupPosition.SINGLE, true, outer, join, tail), 0.001f);
        assertArrayEquals(new float[] {22, 22, 22, 22, 22, 22, 8, 8},
                ChatBubbleRules.bubbleCornerRadii(MessageGroupPosition.SINGLE, false, outer, join, tail), 0.001f);
        assertArrayEquals(new float[] {22, 22, 22, 22, 10, 10, 22, 22},
                ChatBubbleRules.bubbleCornerRadii(MessageGroupPosition.FIRST, true, outer, join, tail), 0.001f);
        assertArrayEquals(new float[] {22, 22, 10, 10, 10, 10, 22, 22},
                ChatBubbleRules.bubbleCornerRadii(MessageGroupPosition.MIDDLE, true, outer, join, tail), 0.001f);
        assertArrayEquals(new float[] {22, 22, 10, 10, 8, 8, 22, 22},
                ChatBubbleRules.bubbleCornerRadii(MessageGroupPosition.LAST, true, outer, join, tail), 0.001f);
        // Incoming tail sits on the left; RTL mirrors it to the right.
        assertArrayEquals(new float[] {22, 22, 22, 22, 22, 22, 10, 10},
                ChatBubbleRules.bubbleCornerRadii(MessageGroupPosition.FIRST, false, outer, join, tail), 0.001f);
        assertArrayEquals(new float[] {10, 10, 22, 22, 22, 22, 8, 8},
                ChatBubbleRules.bubbleCornerRadii(MessageGroupPosition.LAST, false, outer, join, tail), 0.001f);
        assertArrayEquals(new float[] {22, 22, 22, 22, 22, 22, 8, 8},
                ChatBubbleRules.bubbleCornerRadii(MessageGroupPosition.SINGLE, false, outer, join, tail), 0.001f);
        // Every outer corner stays rounded: no square tails.
        for (MessageGroupPosition position : MessageGroupPosition.values()) {
            for (boolean tailOnRight : new boolean[] {true, false}) {
                for (float radius : ChatBubbleRules.bubbleCornerRadii(
                        position, tailOnRight, outer, join, tail)) {
                    assertTrue("corners must stay visibly rounded, was " + radius, radius >= 7.9f);
                }
            }
        }
    }

    @Test
    public void surfacePolicyKeepsGradientOutlineAndErrorStatesMutuallyExclusive() {
        assertTrue(ChatBubbleRules.usesOutgoingGradient(true, DeliveryStatus.SENT, false, false));
        assertTrue(ChatBubbleRules.usesOutgoingGradient(true, DeliveryStatus.READ, false, false));
        assertFalse("failed bubbles use the error role, not the selected gradient",
                ChatBubbleRules.usesOutgoingGradient(true, DeliveryStatus.FAILED, false, false));
        assertFalse("pulsing rows keep the tertiary container",
                ChatBubbleRules.usesOutgoingGradient(true, DeliveryStatus.SENT, true, false));
        assertFalse("tombstones keep their own outline treatment",
                ChatBubbleRules.usesOutgoingGradient(true, DeliveryStatus.SENT, false, true));
        assertFalse(ChatBubbleRules.usesOutgoingGradient(false, DeliveryStatus.SENT, false, false));

        assertTrue(ChatBubbleRules.usesIncomingOutline(false, DeliveryStatus.SENT, false, false));
        assertFalse(ChatBubbleRules.usesIncomingOutline(false, DeliveryStatus.FAILED, false, false));
        assertFalse(ChatBubbleRules.usesIncomingOutline(false, DeliveryStatus.SENT, true, false));
        assertFalse(ChatBubbleRules.usesIncomingOutline(false, DeliveryStatus.SENT, false, true));
        assertFalse(ChatBubbleRules.usesIncomingOutline(true, DeliveryStatus.SENT, false, false));

        assertTrue(ChatBubbleRules.usesErrorOutline(DeliveryStatus.FAILED, false, false));
        assertFalse(ChatBubbleRules.usesErrorOutline(DeliveryStatus.FAILED, true, false));
        assertFalse(ChatBubbleRules.usesErrorOutline(DeliveryStatus.FAILED, false, true));
        assertFalse(ChatBubbleRules.usesErrorOutline(DeliveryStatus.SENT, false, false));
    }

    @Test
    public void senderAvatarRidesOnTheLastOrSingleBubbleOnly() {
        assertTrue(ChatBubbleRules.showsSenderAvatar(MessageGroupPosition.LAST));
        assertTrue(ChatBubbleRules.showsSenderAvatar(MessageGroupPosition.SINGLE));
        assertFalse(ChatBubbleRules.showsSenderAvatar(MessageGroupPosition.FIRST));
        assertFalse(ChatBubbleRules.showsSenderAvatar(MessageGroupPosition.MIDDLE));
        assertEquals(0.80f, ChatBubbleRules.outgoingMetaAlpha(), 0.0001f);
        assertTrue("translucent white stays in the 78-85% band",
                ChatBubbleRules.outgoingMetaAlpha() >= 0.78f
                        && ChatBubbleRules.outgoingMetaAlpha() <= 0.85f);
    }

    @Test
    public void mergedCornersStackRunOnTheSenderSide() {
        // Corner pair order: [topLeft, topRight, bottomRight, bottomLeft].
        assertArrayEquals(
                new boolean[]{false, false, false, false},
                ChatBubbleRules.bubbleMergedCorners(MessageGroupPosition.SINGLE, true));
        assertArrayEquals(
                new boolean[]{false, false, false, false},
                ChatBubbleRules.bubbleMergedCorners(MessageGroupPosition.SINGLE, false));

        assertArrayEquals(
                new boolean[]{false, false, true, false},
                ChatBubbleRules.bubbleMergedCorners(MessageGroupPosition.FIRST, true));
        assertArrayEquals(
                new boolean[]{false, true, true, false},
                ChatBubbleRules.bubbleMergedCorners(MessageGroupPosition.MIDDLE, true));
        assertArrayEquals(
                new boolean[]{false, true, false, false},
                ChatBubbleRules.bubbleMergedCorners(MessageGroupPosition.LAST, true));

        assertArrayEquals(
                new boolean[]{false, false, false, true},
                ChatBubbleRules.bubbleMergedCorners(MessageGroupPosition.FIRST, false));
        assertArrayEquals(
                new boolean[]{true, false, false, true},
                ChatBubbleRules.bubbleMergedCorners(MessageGroupPosition.MIDDLE, false));
        assertArrayEquals(
                new boolean[]{true, false, false, false},
                ChatBubbleRules.bubbleMergedCorners(MessageGroupPosition.LAST, false));
    }

    @Test
    public void mergedCornersNeverMergeTheInnerSide() {
        for (MessageGroupPosition position : MessageGroupPosition.values()) {
            boolean[] rightTail = ChatBubbleRules.bubbleMergedCorners(position, true);
            assertFalse(rightTail[0]);
            assertFalse(rightTail[3]);
            boolean[] leftTail = ChatBubbleRules.bubbleMergedCorners(position, false);
            assertFalse(leftTail[1]);
            assertFalse(leftTail[2]);
        }
    }

    @Test
    public void seenReceiptVisibleForOneOnOneChatsWhenMineAndRead() {
        // 1-1 chat: mine, seq <= peerReadSeq -> true
        assertTrue(ChatBubbleRules.isSeenReceiptVisible(false, true, 10L, 10L));
        assertTrue(ChatBubbleRules.isSeenReceiptVisible(false, true, 5L, 10L));

        // Group chat: watermark cannot attribute individual readers -> always false
        assertFalse(ChatBubbleRules.isSeenReceiptVisible(true, true, 10L, 10L));
        assertFalse(ChatBubbleRules.isSeenReceiptVisible(true, true, 8L, 12L));

        // When message seq exceeds peerReadSeq -> false
        assertFalse(ChatBubbleRules.isSeenReceiptVisible(false, true, 11L, 10L));
        assertFalse(ChatBubbleRules.isSeenReceiptVisible(true, true, 15L, 10L));

        // When not mine -> false
        assertFalse(ChatBubbleRules.isSeenReceiptVisible(false, false, 5L, 10L));
        assertFalse(ChatBubbleRules.isSeenReceiptVisible(true, false, 5L, 10L));

        // Edge case: messageSeq null or <= 0 -> false
        assertFalse(ChatBubbleRules.isSeenReceiptVisible(false, true, null, 10L));
        assertFalse(ChatBubbleRules.isSeenReceiptVisible(false, true, 0L, 10L));
    }

    @Test
    public void seenReceiptVisibleObeysShowSeenPrivacyRuleMatrix() {
        // When showSeen is true: behaves identically to standard seen rules
        assertTrue(ChatBubbleRules.isSeenReceiptVisible(false, true, 10L, 10L, true));
        assertTrue(ChatBubbleRules.isSeenReceiptVisible(false, true, 5L, 10L, true));
        assertFalse(ChatBubbleRules.isSeenReceiptVisible(true, true, 5L, 10L, true)); // group
        assertFalse(ChatBubbleRules.isSeenReceiptVisible(false, false, 5L, 10L, true)); // peer message
        assertFalse(ChatBubbleRules.isSeenReceiptVisible(false, true, 15L, 10L, true)); // unread seq

        // When showSeen is false: reciprocal privacy hides blue ticks entirely
        assertFalse(ChatBubbleRules.isSeenReceiptVisible(false, true, 10L, 10L, false));
        assertFalse(ChatBubbleRules.isSeenReceiptVisible(false, true, 5L, 10L, false));
        assertFalse(ChatBubbleRules.isSeenReceiptVisible(true, true, 5L, 10L, false));
        assertFalse(ChatBubbleRules.isSeenReceiptVisible(false, false, 5L, 10L, false));
        assertFalse(ChatBubbleRules.isSeenReceiptVisible(false, true, 15L, 10L, false));
    }

    @Test
    public void deliveredReceiptVisibleForOneOnOneChatsWhenMineAndDelivered() {
        // 1-1 chat: mine, seq <= peerDeliveredSeq -> true
        assertTrue(ChatBubbleRules.isDeliveredReceiptVisible(false, true, 10L, 10L));
        assertTrue(ChatBubbleRules.isDeliveredReceiptVisible(false, true, 3L, 10L));

        // Group chat: watermark cannot attribute individual delivery -> always false
        assertFalse(ChatBubbleRules.isDeliveredReceiptVisible(true, true, 10L, 10L));
        assertFalse(ChatBubbleRules.isDeliveredReceiptVisible(true, true, 4L, 10L));

        // When message seq exceeds peerDeliveredSeq -> false
        assertFalse(ChatBubbleRules.isDeliveredReceiptVisible(false, true, 11L, 10L));
        assertFalse(ChatBubbleRules.isDeliveredReceiptVisible(true, true, 20L, 10L));

        // When not mine -> false
        assertFalse(ChatBubbleRules.isDeliveredReceiptVisible(false, false, 5L, 10L));
        assertFalse(ChatBubbleRules.isDeliveredReceiptVisible(true, false, 5L, 10L));

        // Edge case: messageSeq null or <= 0 -> false
        assertFalse(ChatBubbleRules.isDeliveredReceiptVisible(false, true, null, 10L));
        assertFalse(ChatBubbleRules.isDeliveredReceiptVisible(false, true, 0L, 10L));
    }

    @Test
    public void resolveBubbleContainerRole() {
        assertEquals(BubbleContainerColorRole.ERROR,
                ChatBubbleRules.resolveBubbleContainerRole(DeliveryStatus.FAILED, true));
        assertEquals(BubbleContainerColorRole.ERROR,
                ChatBubbleRules.resolveBubbleContainerRole(DeliveryStatus.FAILED, false));
        assertEquals(BubbleContainerColorRole.MINE,
                ChatBubbleRules.resolveBubbleContainerRole(DeliveryStatus.SENT, true));
        assertEquals(BubbleContainerColorRole.PEER,
                ChatBubbleRules.resolveBubbleContainerRole(DeliveryStatus.SENT, false));
    }

    @Test
    public void messageReplyableAndRetryAffordance() {
        assertTrue(ChatBubbleRules.isMessageReplyable(DeliveryStatus.SENT));
        assertTrue(ChatBubbleRules.isMessageReplyable(DeliveryStatus.DELIVERED));
        assertTrue(ChatBubbleRules.isMessageReplyable(DeliveryStatus.READ));
        assertFalse(ChatBubbleRules.isMessageReplyable(DeliveryStatus.FAILED));
        assertFalse(ChatBubbleRules.isMessageReplyable(DeliveryStatus.SENDING));

        assertTrue(ChatBubbleRules.isRetryAffordanceVisible(DeliveryStatus.FAILED));
        assertFalse(ChatBubbleRules.isRetryAffordanceVisible(DeliveryStatus.SENT));
        assertFalse(ChatBubbleRules.isRetryAffordanceVisible(DeliveryStatus.DELIVERED));
    }

    @Test
    public void pausedConversationDisablesTheRetryAffordance() {
        assertFalse(ChatBubbleRules.isRetryAffordanceVisible(DeliveryStatus.FAILED, true));
        assertTrue(ChatBubbleRules.isRetryAffordanceVisible(DeliveryStatus.FAILED, false));
        assertFalse(ChatBubbleRules.isRetryAffordanceVisible(DeliveryStatus.SENT, false));
    }

    @Test
    public void pausedConversationLabelsOrdinaryFailuresWithoutARetryPromise() {
        // The pause suppressed the retry tap for every FAILED row, so the
        // label on a row the pause did not stamp must not say "Retry".
        assertEquals(R.string.message_not_sent,
                ChatBubbleRules.failedRowLabelRes(
                        DeliveryStatus.FAILED, false, R.string.e2ee_failed_keyset_changed));
        // Rows the pause itself failed keep their honest reason.
        assertEquals(R.string.e2ee_failed_keyset_changed,
                ChatBubbleRules.failedRowLabelRes(
                        DeliveryStatus.FAILED, true, R.string.e2ee_failed_keyset_changed));
        // With no pause active, the affordance is live and the label may retry.
        assertEquals(R.string.action_retry,
                ChatBubbleRules.failedRowLabelRes(DeliveryStatus.FAILED, true, 0));
        assertEquals(R.string.action_retry,
                ChatBubbleRules.failedRowLabelRes(DeliveryStatus.FAILED, false, 0));
        assertEquals(0,
                ChatBubbleRules.failedRowLabelRes(DeliveryStatus.SENT, false, 0));
    }

    @Test
    public void stagedUploadRejectionHasItsOwnLabelAndNoRetryAffordance() {
        ChatMessage tooLarge = failedAttachment(ChatMessage.AttachmentRejection.FILE_TOO_LARGE);
        ChatMessage format = failedAttachment(ChatMessage.AttachmentRejection.MIME_NOT_ALLOWED);
        ChatMessage legacy = failedAttachment(null);
        assertFalse(ChatBubbleRules.isRetryAffordanceVisible(tooLarge, false));
        assertFalse(ChatBubbleRules.isRetryAffordanceVisible(format, false));
        assertTrue(ChatBubbleRules.isRetryAffordanceVisible(legacy, false));
        assertTrue(ChatBubbleRules.canDiscardRejectedAttachment(tooLarge));
        assertTrue(ChatBubbleRules.canDiscardRejectedAttachment(format));
        assertFalse(ChatBubbleRules.canDiscardRejectedAttachment(legacy));
        assertFalse(ChatBubbleRules.canDiscardRejectedAttachment(testMessage("sent")));
        assertEquals(R.string.error_staged_attachment_too_large,
                ChatBubbleRules.failedRowLabelRes(tooLarge, 0));
        assertEquals(R.string.error_attachment_mime_not_allowed,
                ChatBubbleRules.failedRowLabelRes(format, R.string.e2ee_failed_keyset_changed));
        assertEquals(R.string.action_retry, ChatBubbleRules.failedRowLabelRes(legacy, 0));
    }

    private static ChatMessage failedAttachment(ChatMessage.AttachmentRejection rejection) {
        return new ChatMessage("staged", "c1", null, "", null, "TEXT", "clip.mp4",
                null, null, null, 100L, "staged", DeliveryStatus.FAILED, true,
                List.of(), List.of(), null, null, List.of(), false, false, false, false,
                false, null, rejection);
    }

    @Test
    public void reportOfferedOnlyForLivePeerMessages() {
        ChatMessage own = testMessage("own");
        assertTrue(own.getMine());
        assertFalse(ChatBubbleRules.shouldOfferReport(own));

        ChatMessage peer = new ChatMessage("peer", "c1", 1L, "u2", "Peer", "TEXT", "hi",
                null, null, null, 100L, null, DeliveryStatus.SENT, false,
                Collections.emptyList(), Collections.emptyList(), null, null);
        assertTrue(ChatBubbleRules.shouldOfferReport(peer));

        ChatMessage deletedPeer = new ChatMessage("del", "c1", 1L, "u2", "Peer", "TEXT", "hi",
                null, null, null, 100L, null, DeliveryStatus.SENT, false,
                Collections.emptyList(), Collections.emptyList(), null, 200L);
        assertFalse(ChatBubbleRules.shouldOfferReport(deletedPeer));

        ChatMessage failedPeer = new ChatMessage("fail", "c1", 1L, "u2", "Peer", "TEXT", "hi",
                null, null, null, 100L, null, DeliveryStatus.FAILED, false,
                Collections.emptyList(), Collections.emptyList(), null, null);
        assertFalse(ChatBubbleRules.shouldOfferReport(failedPeer));
        assertFalse(ChatBubbleRules.shouldOfferReport(null));
    }

    @Test
    public void actionMessageResolvesFromRetainedStateWhileRenderedListIsEmpty() {
        // Recreation restores the child sheet before the host view lifecycle
        // republishes its mirror: the rendered list is still the initial
        // empty state, and the retained ViewModel list is the only source
        // that already holds the message.
        ChatMessage m1 = testMessage("msg-1");
        ChatMessage m2 = testMessage("msg-2");

        assertSame(m2, ChatBubbleRules.findActionMessage(
                List.of(m1, m2), Collections.emptyList(), "msg-2"));
    }

    @Test
    public void actionMessageFallsBackToTheRenderedListWithoutARetainedState() {
        ChatMessage m1 = testMessage("msg-1");

        assertSame(m1, ChatBubbleRules.findActionMessage(
                null, List.of(m1), "msg-1"));
        assertNull(ChatBubbleRules.findActionMessage(
                null, List.of(m1), "msg-unknown"));
    }

    @Test
    public void actionMessagePrefersTheRetainedListOverTheRenderedMirror() {
        // The retained state is at least as fresh as the rendered mirror, so
        // a message absent from it is treated as gone rather than looked up
        // in the lagging mirror.
        ChatMessage stale = testMessage("msg-1");
        ChatMessage fresh = testMessage("msg-1");

        assertSame(fresh, ChatBubbleRules.findActionMessage(
                List.of(fresh), List.of(stale), "msg-1"));
        assertNull(ChatBubbleRules.findActionMessage(
                Collections.emptyList(), List.of(stale), "msg-1"));
        assertNull(ChatBubbleRules.findActionMessage(
                List.of(fresh), List.of(stale), "msg-unknown"));
    }

    @Test
    public void findMessageReversedIndexReturnsCorrectOffset() {
        ChatMessage m1 = new ChatMessage("msg-1", "c1", 1L, "u1", "User", "TEXT", "1",
                null, null, null, 100L, null, DeliveryStatus.SENT, true,
                Collections.emptyList(), Collections.emptyList(), null, null);
        ChatMessage m2 = new ChatMessage("msg-2", "c1", 2L, "u1", "User", "TEXT", "2",
                null, null, null, 200L, null, DeliveryStatus.SENT, true,
                Collections.emptyList(), Collections.emptyList(), null, null);

        List<ChatMessage> list = List.of(m1, m2);
        // Reversed index: m2 is index 0, m1 is index 1
        assertEquals(0, ChatBubbleRules.findMessageReversedIndex(list, "msg-2"));
        assertEquals(1, ChatBubbleRules.findMessageReversedIndex(list, "msg-1"));
        assertEquals(-1, ChatBubbleRules.findMessageReversedIndex(list, "msg-unknown"));
    }

    private static ChatMessage testMessage(String id) {
        return new ChatMessage(id, "c1", 1L, "u1", "User", "TEXT", "body " + id,
                null, null, null, 100L, null, DeliveryStatus.SENT, true,
                Collections.emptyList(), Collections.emptyList(), null, null);
    }
}
