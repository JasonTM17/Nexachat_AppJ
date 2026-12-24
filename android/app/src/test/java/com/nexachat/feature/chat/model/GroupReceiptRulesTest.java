package com.nexachat.feature.chat.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import com.nexachat.R;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.model.DeliveryStatus;
import com.nexachat.data.support.GroupMember;
import com.nexachat.core.network.dto.MessageDto;
import java.util.List;
import org.junit.Test;
/** Pure per-member group read-receipt rules: summary, merge, realtime and memo signature. */
public final class GroupReceiptRulesTest {

    private static GroupMember member(String id, String name, Long readSeq) {
        return new GroupMember(id, name, null, null, "MEMBER", readSeq, null);
    }

    private static ChatMessage message(String id, Long seq, boolean mine, DeliveryStatus status) {
        return new ChatMessage(
                id, "c1", seq, mine ? "me" : "peer", mine ? "Me" : "Peer",
                MessageDto.TYPE_TEXT, "hello", null, null, null, 1_000L, null, status, mine,
                List.of(), List.of(), null, null);
    }

    private static ChatMessage message(
            String id, Long seq, boolean mine, DeliveryStatus status, String type, Long deletedAt) {
        return new ChatMessage(
                id, "c1", seq, mine ? "me" : "peer", mine ? "Me" : "Peer",
                type, "hello", null, null, null, 1_000L, null, status, mine,
                List.of(), List.of(), null, deletedAt);
    }

    private static final List<GroupMember> ROSTER = List.of(
            member("me", "Me", 0L), // self row even if a malformed server leaks a watermark
            member("u-an", "An", 10L),
            member("u-binh", "Binh", 5L),
            member("u-cuong", "  ", 0L),
            member("u-hidden", "Hidden", null),
            member("u-null-name", "", 3L));

    @Test
    public void summaryPartitionsVisibleMembersIntoSeenAndUnseenExcludingHiddenAndSelf() {
        ChatMessage own = message("m1", 7L, true, DeliveryStatus.SENT);
        ReceiptSummary summary = GroupReceiptRules.summaryFor(
                true, true, "me", own, ROSTER);

        assertNotNull(summary);
        assertEquals(List.of("An"), summary.getSeenNames());
        assertEquals(List.of("Binh", "u-cuong", "u-null-name"), summary.getUnseenNames());
        assertEquals("An", GroupReceiptRules.joinNames(summary.getSeenNames()));
        assertEquals("Binh, u-cuong, u-null-name",
                GroupReceiptRules.joinNames(summary.getUnseenNames()));
        assertEquals(R.string.receipt_seen_and_unseen,
                GroupReceiptRules.receiptTemplateRes(summary));
    }

    @Test
    public void allSeenAndNoneSeenSelectTheSingleSidedFormats() {
        List<GroupMember> allSeen = List.of(member("u-an", "An", 10L), member("u-binh", "Binh", 7L));
        ReceiptSummary seenOnly = GroupReceiptRules.summaryFor(
                true, true, "me", message("m1", 7L, true, DeliveryStatus.READ), allSeen);
        assertNotNull(seenOnly);
        assertTrue(seenOnly.getUnseenNames().isEmpty());
        assertEquals(List.of("An", "Binh"), seenOnly.getSeenNames());
        assertEquals(R.string.receipt_seen_names,
                GroupReceiptRules.receiptTemplateRes(seenOnly));

        List<GroupMember> noneSeen = List.of(member("u-an", "An", 0L), member("u-binh", "Binh", 2L));
        ReceiptSummary unseenOnly = GroupReceiptRules.summaryFor(
                true, true, "me", message("m1", 7L, true, DeliveryStatus.DELIVERED), noneSeen);
        assertNotNull(unseenOnly);
        assertTrue(unseenOnly.getSeenNames().isEmpty());
        assertEquals(List.of("An", "Binh"), unseenOnly.getUnseenNames());
        assertEquals(R.string.receipt_unseen_names,
                GroupReceiptRules.receiptTemplateRes(unseenOnly));
    }

    @Test
    public void hiddenSelfAndZeroVisibleMembersProduceNoSummary() {
        ChatMessage own = message("m1", 7L, true, DeliveryStatus.SENT);
        assertNull("only hidden members", GroupReceiptRules.summaryFor(
                true, true, "me", own,
                List.of(member("u-hidden", "Hidden", null), member("me", "Me", 9L))));
        assertNull("only self", GroupReceiptRules.summaryFor(
                true, true, "me", own, List.of(member("me", "Me", 9L))));
        assertNull("empty roster", GroupReceiptRules.summaryFor(true, true, "me", own, List.of()));
        assertNull("null roster", GroupReceiptRules.summaryFor(true, true, "me", own, null));
    }

    @Test
    public void privacyDirectAndIneligibleMessagesNeverCarrySummary() {
        List<GroupMember> roster = List.of(member("u-an", "An", 10L));
        assertNull("showSeen off", GroupReceiptRules.summaryFor(
                true, false, "me", message("m1", 1L, true, DeliveryStatus.SENT), roster));
        assertNull("direct chat", GroupReceiptRules.summaryFor(
                false, true, "me", message("m1", 1L, true, DeliveryStatus.SENT), roster));

        assertNull(GroupReceiptRules.summaryFor(
                true, true, "me", message("peer", 1L, false, DeliveryStatus.SENT), roster));
        assertNull(GroupReceiptRules.summaryFor(
                true, true, "me",
                message("deleted", 3L, true, DeliveryStatus.SENT, MessageDto.TYPE_TEXT, 2_000L),
                roster));
        assertNull(GroupReceiptRules.summaryFor(
                true, true, "me",
                message("system", 3L, true, DeliveryStatus.SENT, "SYSTEM", null), roster));
        ChatMessage callNotice = new ChatMessage(
                "call", "c1", 3L, "me", "Me", MessageDto.TYPE_TEXT, "CALL|ENDED|12",
                null, null, null, 1_000L, null, DeliveryStatus.SENT, true,
                List.of(), List.of(), null, null);
        assertNull(GroupReceiptRules.summaryFor(true, true, "me", callNotice, roster));
        assertNull(GroupReceiptRules.summaryFor(
                true, true, "me", message("no-seq", null, true, DeliveryStatus.SENT), roster));
        assertNull(GroupReceiptRules.summaryFor(
                true, true, "me", message("zero-seq", 0L, true, DeliveryStatus.SENT), roster));
        assertNull(GroupReceiptRules.summaryFor(
                true, true, "me", message("failed", 3L, true, DeliveryStatus.FAILED), roster));
        assertNull(GroupReceiptRules.summaryFor(
                true, true, "me", message("sending", null, true, DeliveryStatus.SENDING), roster));
        assertNull(GroupReceiptRules.summaryFor(true, true, "me", null, roster));
    }

    @Test
    public void eligibilityAcceptsOnlyLiveSentDeliveredOrReadOwnMessages() {
        assertTrue(GroupReceiptRules.isEligibleOwnMessage(
                message("sent", 1L, true, DeliveryStatus.SENT)));
        assertTrue(GroupReceiptRules.isEligibleOwnMessage(
                message("delivered", 1L, true, DeliveryStatus.DELIVERED)));
        assertTrue(GroupReceiptRules.isEligibleOwnMessage(
                message("read", 1L, true, DeliveryStatus.READ)));

        assertFalse(GroupReceiptRules.isEligibleOwnMessage(
                message("sending", null, true, DeliveryStatus.SENDING)));
        assertFalse(GroupReceiptRules.isEligibleOwnMessage(
                message("failed", 1L, true, DeliveryStatus.FAILED)));
        assertFalse(GroupReceiptRules.isEligibleOwnMessage(
                message("peer", 1L, false, DeliveryStatus.SENT)));
        assertFalse(GroupReceiptRules.isEligibleOwnMessage(
                message("zero", 0L, true, DeliveryStatus.SENT)));
        assertFalse(GroupReceiptRules.isEligibleOwnMessage(
                message("null-seq", null, true, DeliveryStatus.SENT)));
        assertFalse(GroupReceiptRules.isEligibleOwnMessage(
                message("deleted", 1L, true, DeliveryStatus.SENT, MessageDto.TYPE_TEXT, 5L)));
        assertFalse(GroupReceiptRules.isEligibleOwnMessage(
                message("system", 1L, true, DeliveryStatus.SENT, "SYSTEM", null)));
        assertFalse(GroupReceiptRules.isEligibleOwnMessage(null));
    }

    @Test
    public void mergeKeepsVisibleWatermarksMonotonicAndLetsFetchedNullHide() {
        List<GroupMember> existing = List.of(
                new GroupMember("u-an", "An", null, null, "MEMBER", 10L, 12L),
                new GroupMember("u-binh", "Binh", null, null, "MEMBER", 5L, null),
                new GroupMember("u-old", "Old", null, null, "MEMBER", 8L, 8L));
        List<GroupMember> fetched = List.of(
                new GroupMember("u-an", "An Renamed", null, null, "ADMIN", 6L, 15L),
                new GroupMember("u-binh", "Binh", null, null, "MEMBER", null, null),
                new GroupMember("u-new", "New", null, null, "MEMBER", 3L, null));

        List<GroupMember> merged = GroupReceiptRules.mergeWatermarks(existing, fetched);

        assertEquals(3, merged.size());
        GroupMember an = merged.get(0);
        assertEquals("An Renamed", an.getDisplayName());
        assertEquals("ADMIN", an.getRole());
        assertEquals(Long.valueOf(10L), an.getLastReadSeq());
        assertEquals(Long.valueOf(15L), an.getLastDeliveredSeq());
        GroupMember binh = merged.get(1);
        assertNull("a hidden fetched watermark clears the visible one", binh.getLastReadSeq());
        assertNull(binh.getLastDeliveredSeq());
        GroupMember fresh = merged.get(2);
        assertEquals(Long.valueOf(3L), fresh.getLastReadSeq());
        assertNull(fresh.getLastDeliveredSeq());
    }

    @Test
    public void readEventAdvancesOnlyMatchingVisibleMemberOfThisConversation() {
        List<GroupMember> roster = List.of(
                member("me", "Me", 99L),
                new GroupMember("u-an", "An", null, null, "MEMBER", 5L, 6L),
                member("u-hidden", "Hidden", null));

        List<GroupMember> advanced = GroupReceiptRules.applyReadEvent(
                roster, "c1", "c1", "me", "u-an", 8L);
        assertEquals(Long.valueOf(8L), advanced.get(1).getLastReadSeq());
        assertEquals("delivered watermark untouched", Long.valueOf(6L), advanced.get(1).getLastDeliveredSeq());
        assertEquals(Long.valueOf(99L), advanced.get(0).getLastReadSeq());

        assertSame("monotonic: lower event is a no-op",
                advanced, GroupReceiptRules.applyReadEvent(advanced, "c1", "c1", "me", "u-an", 7L));
        assertSame("equal watermark is a no-op",
                advanced, GroupReceiptRules.applyReadEvent(advanced, "c1", "c1", "me", "u-an", 8L));
        assertSame("hidden member ignored",
                roster, GroupReceiptRules.applyReadEvent(roster, "c1", "c1", "me", "u-hidden", 10L));
        assertSame("unknown user ignored",
                roster, GroupReceiptRules.applyReadEvent(roster, "c1", "c1", "me", "u-ghost", 10L));
        assertSame("self ignored",
                roster, GroupReceiptRules.applyReadEvent(roster, "c1", "c1", "me", "me", 100L));
        assertSame("other conversation ignored",
                roster, GroupReceiptRules.applyReadEvent(roster, "c2", "c1", "me", "u-an", 10L));
        assertSame("null conversation ignored",
                roster, GroupReceiptRules.applyReadEvent(roster, null, "c1", "me", "u-an", 10L));
        assertSame("null seq ignored",
                roster, GroupReceiptRules.applyReadEvent(roster, "c1", "c1", "me", "u-an", null));
        assertSame("null user ignored",
                roster, GroupReceiptRules.applyReadEvent(roster, "c1", "c1", "me", null, 10L));
    }

    @Test
    public void rosterSignatureChangesWithVisibilityViewerNamesAndWatermarks() {
        List<GroupMember> roster = List.of(member("u-an", "An", 5L), member("u-binh", "Binh", null));
        String baseline = GroupReceiptRules.rosterSignature(true, "me", roster);
        assertEquals(baseline, GroupReceiptRules.rosterSignature(
                true, "me", List.of(member("u-an", "An", 5L), member("u-binh", "Binh", null))));
        assertFalse(baseline.equals(GroupReceiptRules.rosterSignature(false, "me", roster)));
        assertFalse(baseline.equals(GroupReceiptRules.rosterSignature(true, "other", roster)));
        assertFalse(baseline.equals(GroupReceiptRules.rosterSignature(
                true, "me", List.of(member("u-an", "An", 6L), member("u-binh", "Binh", null)))));
        assertFalse(baseline.equals(GroupReceiptRules.rosterSignature(
                true, "me", List.of(member("u-an", "An", 5L), member("u-binh", "Bình", null)))));
        assertFalse(baseline.equals(GroupReceiptRules.rosterSignature(
                true, "me", List.of(member("u-an", "An", 5L), member("u-binh", "Binh", 1L)))));
    }
}
