package com.nexachat.feature.chat.adapter;

import com.nexachat.core.ui.components.DateSeparatorLabels;
import com.nexachat.core.ui.components.MessageGroupPosition;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.model.DeliveryStatus;
import com.nexachat.data.support.GroupMember;
import com.nexachat.feature.chat.model.ReceiptSummary;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
public final class MessageListMapperTest {

    @Test
    public void insertsDateSeparatorOnDayBoundary() {
        long day1 = 1_704_067_200_000L;
        long day2 = day1 + 86_400_000L;
        ChatMessage first = msg("a", day1, false);
        ChatMessage second = msg("b", day2, false);
        DateSeparatorLabels labels = new DateSeparatorLabels("Today", "Yesterday");
        List<MessageListItem> rows = MessageListMapper.buildDisplayItems(
                Arrays.asList(first, second),
                false,
                0L,
                null,
                labels,
                day2
        );
        assertEquals(4, rows.size());
        assertEquals(MessageListItem.Kind.DATE_SEPARATOR, rows.get(0).getKind());
        assertEquals(MessageListItem.Kind.MESSAGE, rows.get(1).getKind());
        assertEquals(MessageListItem.Kind.DATE_SEPARATOR, rows.get(2).getKind());
        assertEquals(MessageListItem.Kind.MESSAGE, rows.get(3).getKind());
    }

    @Test
    public void groupsOnlyRedundantIncomingTimestampsAndRebindsWhenMinuteChanges() {
        long start = 1_704_067_200_000L;
        DateSeparatorLabels labels = new DateSeparatorLabels("Today", "Yesterday");
        ChatMessage first = msg("one", 1L, start, false);
        ChatMessage second = msg("two", 2L, start + 1_000, false);
        List<MessageListItem> run = MessageListMapper.buildDisplayItems(
                List.of(first, second), false, 0L, null, labels, start);
        assertTrue(run.get(1).sharesNextTimestamp());
        assertEquals(false, run.get(2).sharesNextTimestamp());
        List<MessageListItem> later = MessageListMapper.buildDisplayItems(
                List.of(first, msg("two", 2L, start + 60_000, false)), false, 0L, null, labels, start);
        assertEquals(false, later.get(1).sharesNextTimestamp());
        assertEquals(false, new MessageListDiffCallback().areContentsTheSame(run.get(1), later.get(1)));
        List<MessageListItem> unread = MessageListMapper.buildDisplayItems(
                List.of(first, second), false, 0L, 0L, null, labels, start, 1, 1, Collections.emptySet());
        assertEquals(false, unread.get(1).sharesNextTimestamp());
        List<MessageListItem> mine = MessageListMapper.buildDisplayItems(
                List.of(msg("a", 1L, start, true), msg("b", 2L, start, true)),
                false, 0L, null, labels, start);
        assertEquals(false, mine.get(1).sharesNextTimestamp());
    }

    @Test
    public void marksOnlyStarredMessages() {
        long day = 1_704_067_200_000L;
        ChatMessage plain = msg("plain", 1L, day, false);
        ChatMessage saved = msg("saved", 2L, day, false);
        List<MessageListItem> rows = MessageListMapper.buildDisplayItems(
                Arrays.asList(plain, saved),
                false,
                0L,
                0L,
                null,
                new DateSeparatorLabels("Today", "Yesterday"),
                day,
                -1,
                0,
                Collections.singleton("saved"));
        assertEquals(3, rows.size());
        assertEquals(false, rows.get(1).isStarred());
        assertEquals(true, rows.get(2).isStarred());
    }

    @Test
    public void insertsUnreadDividerAfterDateSeparatorOnNewDay() {
        long day1 = 1_704_067_200_000L;
        long day2 = day1 + 86_400_000L;
        ChatMessage read = msg("read", 1L, day1, false);
        ChatMessage unread = msg("unread", 2L, day2, false);
        List<MessageListItem> rows = MessageListMapper.buildDisplayItems(
                Arrays.asList(read, unread),
                false,
                0L,
                0L,
                null,
                new DateSeparatorLabels("Today", "Yesterday"),
                day2,
                1,
                1);
        assertEquals(5, rows.size());
        assertEquals(MessageListItem.Kind.DATE_SEPARATOR, rows.get(0).getKind());
        assertEquals(MessageListItem.Kind.MESSAGE, rows.get(1).getKind());
        assertEquals(MessageListItem.Kind.DATE_SEPARATOR, rows.get(2).getKind());
        assertEquals(MessageListItem.Kind.UNREAD_DIVIDER, rows.get(3).getKind());
        assertEquals(1, rows.get(3).getUnreadDividerCount());
        assertEquals(MessageListItem.Kind.MESSAGE, rows.get(4).getKind());
    }

    @Test
    public void insertsUnreadDividerBeforeFirstUnreadMessage() {
        ChatMessage read = msg("read", 1L, 1L, false);
        ChatMessage unread = msg("unread", 2L, 2L, false);
        List<MessageListItem> rows = MessageListMapper.buildDisplayItems(
                Arrays.asList(read, unread),
                false,
                0L,
                0L,
                null,
                new DateSeparatorLabels("T", "Y"),
                100_000L,
                1,
                1);
        assertEquals(4, rows.size());
        assertEquals(MessageListItem.Kind.DATE_SEPARATOR, rows.get(0).getKind());
        assertEquals(MessageListItem.Kind.MESSAGE, rows.get(1).getKind());
        assertEquals(MessageListItem.Kind.UNREAD_DIVIDER, rows.get(2).getKind());
        assertEquals(1, rows.get(2).getUnreadDividerCount());
        assertEquals(MessageListItem.Kind.MESSAGE, rows.get(3).getKind());
    }

    @Test
    public void groupChatShowsSenderOnFirstInCluster() {
        ChatMessage first = msg("a", 1L, false);
        ChatMessage second = msg("b", 60_000L, false);
        List<MessageListItem> rows = MessageListMapper.buildDisplayItems(
                Arrays.asList(first, second),
                true,
                0L,
                null,
                new DateSeparatorLabels("T", "Y"),
                100_000L
        );
        List<MessageListItem> messages = rows.stream()
                .filter(i -> i.getKind() == MessageListItem.Kind.MESSAGE)
                .toList();
        assertEquals(2, messages.size());
        assertEquals(MessageGroupPosition.FIRST, messages.get(0).getGroupPosition());
        assertEquals(MessageGroupPosition.LAST, messages.get(1).getGroupPosition());
        assertTrue(messages.get(0).shouldShowSenderName());
        org.junit.Assert.assertFalse(messages.get(1).shouldShowSenderName());
    }

    @Test
    public void groupReceiptSummaryAttachesOnlyToLatestEligibleOwnMessage() {
        long day = 1_704_067_200_000L;
        ChatMessage peer = receiptMsg("peer-1", 3L, day, false, DeliveryStatus.SENT, MessageDto.TYPE_TEXT, null);
        ChatMessage oldOwn = receiptMsg("own-old", 4L, day + 1_000, true, DeliveryStatus.SENT, MessageDto.TYPE_TEXT, null);
        ChatMessage peer2 = receiptMsg("peer-2", 5L, day + 2_000, false, DeliveryStatus.SENT, MessageDto.TYPE_TEXT, null);
        ChatMessage lastOwn = receiptMsg("own-last", 8L, day + 3_000, true, DeliveryStatus.SENT, MessageDto.TYPE_TEXT, null);
        List<GroupMember> members = List.of(
                new GroupMember("me", "Me", null, null, "ADMIN", 8L, 8L),
                new GroupMember("u-an", "An", null, null, "MEMBER", 8L, 8L),
                new GroupMember("u-binh", "Binh", null, null, "MEMBER", 4L, 4L),
                new GroupMember("u-hidden", "Hidden", null, null, "MEMBER", null, null));

        List<MessageListItem> rows = MessageListMapper.buildDisplayItems(
                List.of(peer, oldOwn, peer2, lastOwn), true, 0L, 0L, null,
                new DateSeparatorLabels("T", "Y"), day, -1, 0, Set.of(), true, "me", members);
        List<MessageListItem> messages = messageRows(rows);

        assertEquals(4, messages.size());
        assertNull(messages.get(0).getReceiptSummary());
        assertNull("earlier eligible own message stays uncluttered",
                messages.get(1).getReceiptSummary());
        assertNull(messages.get(2).getReceiptSummary());
        ReceiptSummary summary = messages.get(3).getReceiptSummary();
        assertNotNull(summary);
        assertEquals(List.of("An"), summary.getSeenNames());
        assertEquals(List.of("Binh"), summary.getUnseenNames());
        assertTrue(messages.get(3).isSeenReceipt() == false);
        assertTrue(messages.get(3).isDeliveredReceipt() == false);
    }

    @Test
    public void failingSystemDeletedAndSendingRowsNeverCarryReceiptSummaryAndFallBackToEarlierEligibleOwn() {
        long day = 1_704_067_200_000L;
        ChatMessage eligible = receiptMsg("own-sent", 5L, day, true, DeliveryStatus.SENT, MessageDto.TYPE_TEXT, null);
        ChatMessage deleted = receiptMsg("own-deleted", 6L, day + 1_000, true, DeliveryStatus.SENT, MessageDto.TYPE_TEXT, day + 9_000);
        ChatMessage system = receiptMsg("own-system", 7L, day + 2_000, true, DeliveryStatus.SENT, "SYSTEM", null);
        ChatMessage failed = receiptMsg("own-failed", null, day + 3_000, true, DeliveryStatus.FAILED, MessageDto.TYPE_TEXT, null);
        ChatMessage sending = receiptMsg("own-sending", null, day + 4_000, true, DeliveryStatus.SENDING, MessageDto.TYPE_TEXT, null);
        ChatMessage peerAfter = receiptMsg("peer-after", 9L, day + 5_000, false, DeliveryStatus.SENT, MessageDto.TYPE_TEXT, null);
        List<GroupMember> members = List.of(
                new GroupMember("me", "Me", null, null, "ADMIN", 9L, null),
                new GroupMember("u-an", "An", null, null, "MEMBER", 5L, null),
                new GroupMember("u-binh", "Binh", null, null, "MEMBER", 2L, null));

        List<MessageListItem> rows = MessageListMapper.buildDisplayItems(
                List.of(eligible, deleted, system, failed, sending, peerAfter), true, 0L, 0L, null,
                new DateSeparatorLabels("T", "Y"), day, -1, 0, Set.of(), true, "me", members);
        List<MessageListItem> messages = messageRows(rows);

        assertEquals(6, messages.size());
        ReceiptSummary summary = messages.get(0).getReceiptSummary();
        assertNotNull("the earlier eligible own row owns the summary", summary);
        assertEquals(List.of("An"), summary.getSeenNames());
        assertEquals(List.of("Binh"), summary.getUnseenNames());
        for (int index = 1; index < messages.size(); index++) {
            assertNull(messages.get(index).getMessage().getId(), messages.get(index).getReceiptSummary());
        }
    }

    @Test
    public void directChatAndLegacyOrHiddenRostersKeepExistingReceiptBehavior() {
        long day = 1_704_067_200_000L;
        ChatMessage own = receiptMsg("own", 5L, day, true, DeliveryStatus.SENT, MessageDto.TYPE_TEXT, null);
        List<GroupMember> members = List.of(
                new GroupMember("u-an", "An", null, null, "MEMBER", 9L, null));

        List<MessageListItem> direct = messageRows(MessageListMapper.buildDisplayItems(
                List.of(own), false, 5L, 0L, null, new DateSeparatorLabels("T", "Y"), day,
                -1, 0, Set.of(), true, "me", members));
        assertNull("direct chat never gets a group summary", direct.get(0).getReceiptSummary());
        assertTrue("direct seen tick/avatar rule is unchanged", direct.get(0).isSeenReceipt());

        List<MessageListItem> showSeenOff = messageRows(MessageListMapper.buildDisplayItems(
                List.of(own), true, 0L, 0L, null, new DateSeparatorLabels("T", "Y"), day,
                -1, 0, Set.of(), false, "me", members));
        assertNull(showSeenOff.get(0).getReceiptSummary());

        List<GroupMember> legacy = List.of(
                new GroupMember("u-an", "An", null, null, "MEMBER", null, null),
                new GroupMember("me", "Me", null, null, "ADMIN", null, null));
        List<MessageListItem> legacyRows = messageRows(MessageListMapper.buildDisplayItems(
                List.of(own), true, 0L, 0L, null, new DateSeparatorLabels("T", "Y"), day,
                -1, 0, Set.of(), true, "me", legacy));
        assertNull("legacy members without watermarks show no summary", legacyRows.get(0).getReceiptSummary());

        List<MessageListItem> emptyRoster = messageRows(MessageListMapper.buildDisplayItems(
                List.of(own), true, 0L, 0L, null, new DateSeparatorLabels("T", "Y"), day,
                -1, 0, Set.of(), true, "me", List.of()));
        assertNull(emptyRoster.get(0).getReceiptSummary());
    }

    private static List<MessageListItem> messageRows(List<MessageListItem> rows) {
        return rows.stream()
                .filter(item -> item.getKind() == MessageListItem.Kind.MESSAGE)
                .toList();
    }

    private static ChatMessage receiptMsg(
            String id, Long seq, long at, boolean mine, DeliveryStatus status,
            String type, Long deletedAt) {
        return new ChatMessage(
                id, "conv", seq, mine ? "me" : "peer", mine ? "Me" : "Peer",
                type, "text", null, null, null, at, null, status, mine,
                Collections.emptyList(), Collections.emptyList(), null, deletedAt);
    }

    private static ChatMessage msg(String id, long at, boolean mine) {
        return msg(id, 1L, at, mine);
    }

    private static ChatMessage msg(String id, long seq, long at, boolean mine) {
        return new ChatMessage(
                id,
                "conv",
                seq,
                "peer",
                "Peer",
                MessageDto.TYPE_TEXT,
                "text",
                null,
                null,
                null,
                at,
                null,
                DeliveryStatus.SENT,
                mine,
                Collections.emptyList(),
                Collections.emptyList(),
                null,
                null
        );
    }
}
