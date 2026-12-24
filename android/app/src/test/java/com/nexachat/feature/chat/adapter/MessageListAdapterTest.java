package com.nexachat.feature.chat.adapter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import android.view.View;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.ListUpdateCallback;
import com.nexachat.R;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.network.dto.MessageMention;
import com.nexachat.core.ui.components.MessageGroupPosition;
import com.nexachat.data.model.ChatColor;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.model.DeliveryStatus;
import com.nexachat.data.support.GroupMember;
import com.nexachat.data.support.ReactionChip;
import com.nexachat.feature.chat.viewmodel.TranslationUiState;
import com.nexachat.feature.chat.ui.MessageActionListener;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.Test;
/** Adapter payload notifications and partial/full dispatch without Android loopers. */
public final class MessageListAdapterTest {

    private static final class Change {
        final int position;
        final int count;
        @Nullable final Object payload;

        Change(int position, int count, @Nullable Object payload) {
            this.position = position;
            this.count = count;
            this.payload = payload;
        }
    }

    private static final class Harness {
        final MessageBubbleBinder binder = mock(MessageBubbleBinder.class);
        final MessageListAdapter adapter;
        final List<Change> changes = new ArrayList<>();
        int moves;

        Harness() {
            ListUpdateCallback callback = new ListUpdateCallback() {
                @Override
                public void onInserted(int position, int count) {
                    changes.add(new Change(position, count, null));
                }

                @Override
                public void onRemoved(int position, int count) {
                    changes.add(new Change(position, count, null));
                }

                @Override
                public void onMoved(int fromPosition, int toPosition) {
                    moves += 1;
                    changes.add(new Change(fromPosition, 1, null));
                }

                @Override
                public void onChanged(int position, int count, @Nullable Object payload) {
                    changes.add(new Change(position, count, payload));
                }
            };
            adapter = new MessageListAdapter(
                    new SimpleDateFormat("HH:mm", Locale.US),
                    id -> null,
                    mock(MessageActionListener.class),
                    null, null,
                    binder,
                    Runnable::run,
                    Runnable::run,
                    callback);
        }

        void clear() {
            changes.clear();
            moves = 0;
        }
    }

    @Test
    public void reorderingRowsDiffsWithoutMoveDetectionAndKeepsTheNewOrder() {
        Harness h = new Harness();
        ChatMessage a = msg("m-1", "first", true, DeliveryStatus.SENT, null, List.of(), List.of());
        ChatMessage b = msg("m-2", "second", true, DeliveryStatus.SENT, null, List.of(), List.of());
        h.adapter.submitList(List.of(item(a), item(b)));
        h.clear();

        h.adapter.submitList(List.of(item(b), item(a)));
        assertEquals(2, h.adapter.getItemCount());
        assertEquals("m-2", h.adapter.getCurrentList().get(0).getMessage().getId());
        assertEquals("m-1", h.adapter.getCurrentList().get(1).getMessage().getId());
        assertEquals("chat diff must not pay for move detection", 0, h.moves);
        assertTrue("structural changes still dispatch removal/insertion", h.changes.size() >= 2);
    }

    @Test
    public void submitListDispatchesReactionPayloadAndFallsBackForStructuralChange() {
        Harness h = new Harness();
        ChatMessage base = msg("m-1", "hello", true, DeliveryStatus.SENT, null, List.of(), List.of());
        h.adapter.submitList(List.of(item(base)));
        assertEquals(1, h.adapter.getItemCount());
        h.clear();

        ChatMessage reacted = msg("m-1", "hello", true, DeliveryStatus.SENT, null,
                List.of(new ReactionChip("👍", 1, true)), List.of());
        h.adapter.submitList(List.of(item(reacted)));
        assertEquals(1, h.changes.size());
        assertEquals(MessageRowPayload.REACTIONS, h.changes.get(0).payload);
        h.clear();

        ChatMessage attachmentAdded = msg("m-1", "hello", true, DeliveryStatus.SENT, null,
                List.of(new ReactionChip("👍", 1, true)),
                List.of(new AttachmentDto("att-1", "a.png", "image/png", 10L)));
        h.adapter.submitList(List.of(item(attachmentAdded)));
        assertEquals(1, h.changes.size());
        assertNull("structural attachment change must use full-bind fallback",
                h.changes.get(0).payload);
    }

    @Test
    public void partialPayloadDispatchesToBinderAndUnknownPayloadFallsBackToFullBind() {
        Harness h = new Harness();
        ChatMessage message = msg("m-1", "hello", true, DeliveryStatus.SENT, null, List.of(), List.of());
        MessageListItem row = item(message);
        h.adapter.submitList(List.of(row));
        View root = mockRoot();
        MessageListAdapter.MessageViewHolder holder =
                new MessageListAdapter.MessageViewHolder(root);

        h.adapter.onBindViewHolder(holder, 0, List.<Object>of(MessageRowPayload.META));
        verify(h.binder).bindPartial(eq(holder.rowViews), eq(row), eq(MessageRowPayload.META));
        verify(h.binder, never()).bindMessageRow(any(MessageRowViews.class), any());

        clearInvocations(h.binder);
        h.adapter.onBindViewHolder(holder, 0, List.of());
        verify(h.binder).bindMessageRow(eq(holder.rowViews), eq(row));

        clearInvocations(h.binder);
        h.adapter.onBindViewHolder(holder, 0, List.<Object>of("unknown-payload"));
        verify(h.binder).bindMessageRow(eq(holder.rowViews), eq(row));
        verify(h.binder, never()).bindPartial(any(), any(), any());
    }

    @Test
    public void chatColorPausedReasonAndTranslationsOnlyNotifyAffectedRows() {
        Harness h = new Harness();
        ChatMessage mine = msg("m-mine", "mine", true, DeliveryStatus.SENT, null, List.of(), List.of());
        ChatMessage peer = msg("m-peer", "peer", false, DeliveryStatus.SENT, null, List.of(), List.of());
        ChatMessage failed = msg("m-failed", "failed", true, DeliveryStatus.FAILED, null, List.of(), List.of());
        h.adapter.submitList(List.of(item(mine), item(peer), item(failed)));
        h.clear();

        h.adapter.setChatColor(ChatColor.BLUE);
        assertEquals(2, h.changes.size());
        assertTrue(h.changes.stream().allMatch(c -> c.payload == MessageRowPayload.COLORS));
        assertEquals(List.of(0, 2), h.changes.stream().map(c -> c.position).toList());
        h.clear();
        h.adapter.setChatColor(ChatColor.BLUE);
        assertTrue("same chat color is a no-op", h.changes.isEmpty());

        h.adapter.setPausedFailReason(R.string.e2ee_failed_keyset_changed);
        assertEquals(1, h.changes.size());
        assertEquals(2, h.changes.get(0).position);
        assertEquals(MessageRowPayload.STATUS, h.changes.get(0).payload);
        h.clear();

        h.adapter.setTranslations(Map.of(
                "m-peer", TranslationUiState.ready("xin chào", "vi", "en")));
        assertEquals(1, h.changes.size());
        assertEquals(1, h.changes.get(0).position);
        assertEquals(MessageRowPayload.TRANSLATION, h.changes.get(0).payload);
        h.clear();
        h.adapter.setTranslations(Map.of(
                "m-peer", TranslationUiState.ready("xin chào", "vi", "en")));
        assertTrue("same translations are a no-op", h.changes.isEmpty());
    }

    @Test
    public void peerProfileWallpaperGroupMembersAndCurrentUserNotifyOnlyRelevantRows() {
        Harness h = new Harness();
        ChatMessage plain = msg("m-1", "hello", true, DeliveryStatus.SENT, null, List.of(), List.of());
        ChatMessage mentioned = new ChatMessage(
                "m-2", "c1", 2L, "peer-1", "Peer", MessageDto.TYPE_TEXT, "@you hi",
                null, null, null, 1_000L, "cm-m-2", DeliveryStatus.SENT, false,
                List.of(), List.of(), null, null,
                List.of(new MessageMention("me-1", 0, 4)), false);
        h.adapter.submitList(List.of(item(plain), item(mentioned)));
        h.clear();

        h.adapter.setWallpaperActive(true);
        assertEquals(2, h.changes.size());
        assertTrue(h.changes.stream().allMatch(c -> c.payload == MessageRowPayload.META));
        h.clear();

        h.adapter.setPeerSeenProfile("Peer", "avatar", false);
        assertEquals(2, h.changes.size());
        assertTrue(h.changes.stream().allMatch(c -> c.payload == MessageRowPayload.SENDER));
        h.clear();

        GroupMember member = new GroupMember("u-1", "An", null, null, null);
        h.adapter.setGroupMembers(List.of(member));
        assertEquals(2, h.changes.size());
        assertTrue(h.changes.stream().allMatch(c -> c.payload == MessageRowPayload.SENDER));
        h.clear();
        h.adapter.setGroupMembers(List.of(new GroupMember("u-1", "An", null, null, null)));
        assertTrue("identical group member list is a no-op", h.changes.isEmpty());

        h.adapter.setCurrentUserId("me-1");
        assertEquals(1, h.changes.size());
        assertEquals(1, h.changes.get(0).position);
        assertEquals(MessageRowPayload.MENTIONS, h.changes.get(0).payload);
    }

    private static MessageListItem item(ChatMessage message) {
        return MessageListItem.message(message, MessageGroupPosition.SINGLE,
                false, false, false, false, false, false);
    }

    private static View mockRoot() {
        View root = mock(View.class);
        when(root.getTag(anyInt())).thenReturn(null);
        when(root.findViewById(anyInt())).thenReturn(null);
        return root;
    }

    private static ChatMessage msg(String id, String content, boolean mine, DeliveryStatus status,
            Long editedAt, List<ReactionChip> reactions, List<AttachmentDto> attachments) {
        return new ChatMessage(id, "c1", 2L, mine ? "me-1" : "peer-1",
                mine ? "Me" : "Peer", MessageDto.TYPE_TEXT, content,
                null, null, null, 1_000L, "cm-" + id, status, mine,
                attachments, reactions, editedAt, null);
    }
}
