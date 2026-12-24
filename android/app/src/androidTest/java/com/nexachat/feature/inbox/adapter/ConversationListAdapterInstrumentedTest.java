package com.nexachat.feature.inbox.adapter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import android.content.Context;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.chip.ChipGroup;
import com.nexachat.R;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.feature.label.model.ConversationLabel;
import com.nexachat.feature.label.model.LabelColor;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.FutureTask;
import org.junit.Test;
import org.junit.runner.RunWith;
@RunWith(AndroidJUnit4.class)
public final class ConversationListAdapterInstrumentedTest {
    @Test
    public void invalidatesOnlyRowsWhoseDraftChanged() throws Exception {
        onMain(() -> {
            ConversationListAdapter adapter = newAdapter();
            List<ConversationSummary> conversations = new ArrayList<>();
            for (int index = 0; index < 120; index++) {
                conversations.add(conversation("conversation-" + index));
            }
            adapter.submitList(conversations);
            RowChanges changes = new RowChanges();
            adapter.registerAdapterDataObserver(changes);

            adapter.setComposerDrafts(Map.of("conversation-38", "New draft"));
            assertEquals("Rows requested to update after one change", List.of(38), changes.positions);

            changes.positions.clear();
            adapter.setComposerDrafts(Map.of("conversation-79", "Moved draft", "hidden", "Other"));
            assertEquals("Rows requested to update after a removal and an addition",
                    List.of(38, 79), changes.positions);

            changes.positions.clear();
            adapter.setComposerDrafts(Map.of("conversation-79", "Moved draft", "hidden", "Edited"));
            assertTrue("An off-list draft has no rows to update", changes.positions.isEmpty());
        });
    }

    @Test
    public void draftPayloadUpdatesPreviewAndAnnouncementWithoutRecreatingLabelChips() throws Exception {
        onMain(() -> {
            ConversationListAdapter adapter = newAdapter();
            adapter.setLabelDefinitions(List.of(new ConversationLabel("label", "Team", LabelColor.BLUE, false)));
            adapter.submitList(List.of(conversation("first"), conversation("second")));
            RowChanges changes = new RowChanges();
            adapter.registerAdapterDataObserver(changes);

            Context context = new ContextThemeWrapper(
                    ApplicationProvider.getApplicationContext(), R.style.Theme_NexaChat_Views);
            ConversationListAdapter.Holder holder = adapter.onCreateViewHolder(new FrameLayout(context), 0);
            adapter.onBindViewHolder(holder, 0);
            TextView preview = holder.itemView.findViewById(R.id.preview);
            ChipGroup chips = holder.itemView.findViewById(R.id.labelChips);
            View originalChip = chips.getChildAt(0);
            assertNotNull(originalChip);
            String originalPreview = preview.getText().toString();
            assertTrue(originalPreview.contains("Latest message"));

            adapter.setComposerDrafts(Map.of("first", "Unsent change"));
            Object added = changes.payload;
            assertNotNull("Draft must use a partial bind", added);
            adapter.setComposerDrafts(Map.of("first", "Newest draft"));
            assertNotNull(changes.payload);
            adapter.onBindViewHolder(holder, 0, List.of(added, changes.payload));
            assertTrue(preview.getText().toString().contains("Newest draft"));
            assertTrue(holder.itemView.getContentDescription().toString().contains("Newest draft"));
            assertSame(originalChip, chips.getChildAt(0));

            adapter.setComposerDrafts(Map.of("second", "Second draft"));
            adapter.onBindViewHolder(holder, 0, List.of(changes.payload));
            assertEquals(originalPreview, preview.getText().toString());
            assertFalse(holder.itemView.getContentDescription().toString().contains("Newest draft"));
            assertSame(originalChip, chips.getChildAt(0));

            adapter.onViewRecycled(holder);
            adapter.onBindViewHolder(holder, 1);
            assertTrue(preview.getText().toString().contains("Second draft"));
        });
    }

    @Test
    public void groupCallBadgeUpdatesViaPartialBindAndFitsAtDoubleFontScale() throws Exception {
        onMain(() -> {
            ConversationListAdapter adapter = newAdapter();
            adapter.submitList(List.of(conversation("team")));
            RowChanges changes = new RowChanges();
            adapter.registerAdapterDataObserver(changes);

            Context base = ApplicationProvider.getApplicationContext();
            android.content.res.Configuration config = new android.content.res.Configuration(
                    base.getResources().getConfiguration());
            config.fontScale = 2.0f;
            Context scaled = new ContextThemeWrapper(
                    base.createConfigurationContext(config), R.style.Theme_NexaChat_Views);
            FrameLayout parent = new FrameLayout(scaled);
            ConversationListAdapter.Holder holder = adapter.onCreateViewHolder(parent, 0);
            adapter.onBindViewHolder(holder, 0);
            TextView badge = holder.itemView.findViewById(R.id.groupCallBadge);
            assertNotNull(badge);
            assertEquals(View.GONE, badge.getVisibility());

            adapter.setActiveGroupCalls(Map.of("team",
                    new com.nexachat.feature.groupcall.dto.GroupCallActiveDto(true, 2, true)));
            assertEquals(List.of(0), changes.positions);
            assertNotNull(changes.payload);
            adapter.onBindViewHolder(holder, 0, List.of(changes.payload));
            assertEquals(View.VISIBLE, badge.getVisibility());
            assertTrue(badge.getText().toString().contains("2"));
            assertTrue(holder.itemView.getContentDescription().toString().contains("Video call"));

            int widthPx = Math.round(320 * scaled.getResources().getDisplayMetrics().density);
            holder.itemView.measure(
                    View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            holder.itemView.layout(0, 0, holder.itemView.getMeasuredWidth(),
                    holder.itemView.getMeasuredHeight());
            assertTrue("group call badge must stay inside row bounds at 200% font scale",
                    badge.getRight() <= holder.itemView.getWidth());

            changes.positions.clear();
            adapter.setActiveGroupCalls(Map.of());
            assertEquals(List.of(0), changes.positions);
            adapter.onBindViewHolder(holder, 0, List.of(changes.payload));
            assertEquals(View.GONE, badge.getVisibility());
            assertFalse(holder.itemView.getContentDescription().toString().contains("Video call"));
        });
    }

    private static void onMain(Runnable action) throws Exception {
        FutureTask<Void> task = new FutureTask<>(action, null);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task);
        task.get();
    }

    private static ConversationListAdapter newAdapter() {
        return new ConversationListAdapter(new ConversationListAdapter.Listener() {
            @Override public void onConversationClick(String conversationId) {}
            @Override public void onConversationLongClick(ConversationSummary conversation) {}
        }, "me", "Just now", "Yesterday");
    }

    private static ConversationSummary conversation(String id) {
        return new ConversationSummary(id, "GROUP", id, "Latest message", "Someone",
                null, 1, 0, null, null, null, 0, 0,
                null, null, false, null, List.of("label"));
    }

    private static final class RowChanges extends RecyclerView.AdapterDataObserver {
        private final List<Integer> positions = new ArrayList<>();
        private Object payload;

        @Override
        public void onItemRangeChanged(int positionStart, int itemCount, Object payload) {
            this.payload = payload;
            for (int position = positionStart; position < positionStart + itemCount; position++) {
                positions.add(position);
            }
        }
    }
}
