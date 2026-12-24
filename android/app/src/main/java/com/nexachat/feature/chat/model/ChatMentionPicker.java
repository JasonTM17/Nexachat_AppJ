package com.nexachat.feature.chat.model;

import android.graphics.Typeface;
import android.text.Editable;
import android.text.Spannable;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.View;
import android.widget.EditText;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.nexachat.core.network.dto.MessageMention;
import com.nexachat.data.support.GroupMember;
import java.util.List;
import com.nexachat.feature.chat.adapter.MentionSuggestionAdapter;
/** One view lifecycle of the group mention suggestions and highlighted ranges. */
public final class ChatMentionPicker {
    private final RecyclerView list;
    private final MentionSuggestionAdapter adapter;
    @Nullable private MentionDraft.Query query;

    public ChatMentionPicker(RecyclerView list, MentionSuggestionAdapter adapter) {
        this.list = list;
        this.adapter = adapter;
        list.setLayoutManager(new LinearLayoutManager(list.getContext()));
        list.setAdapter(adapter);
        list.setNestedScrollingEnabled(false);
    }

    public boolean focusFirst() {
        return list.getVisibility() == View.VISIBLE && adapter.focusFirst();
    }

    public void dismiss() {
        query = null;
        list.setVisibility(View.GONE);
    }

    public void update(String text, int selectionStart, boolean group, List<GroupMember> members,
                @Nullable String viewerId, MentionDraft draft) {
        query = group ? MentionDraft.findActiveQuery(text, selectionStart) : null;
        if (query == null) {
            adapter.submit(List.of());
            list.setVisibility(View.GONE);
            return;
        }
        List<MentionPickerRules.Suggestion> suggestions = MentionPickerRules.suggestions(
                true, members, viewerId, query.getValue(), draft.getMentions(), draft.isMentionAll());
        adapter.submit(suggestions);
        list.setVisibility(suggestions.isEmpty() ? View.GONE : View.VISIBLE);
    }

    @Nullable
    public MentionDraft.Query takeQuery() {
        MentionDraft.Query active = query;
        query = null;
        return active;
    }

    public record Insertion(String text, MentionDraft draft, int cursor) {}

    public static Insertion insert(String text, MentionDraft draft, MentionDraft.Query mentionQuery,
                            MentionPickerRules.Suggestion suggestion) {
        String token = suggestion.isAll() ? MentionDraft.ALL_TOKEN : "@" + suggestion.getDisplayName();
        String insertion = token + " ";
        String nextText = text.substring(0, mentionQuery.getStart()) + insertion
                + text.substring(mentionQuery.getEnd());
        MentionDraft next = draft.afterEdit(mentionQuery.getStart(),
                mentionQuery.getEnd() - mentionQuery.getStart(), insertion.length(), nextText);
        if (suggestion.isAll()) {
            next = next.withMentionAll(nextText, mentionQuery.getStart());
        } else {
            next = next.withMention(nextText, suggestion.getUserId(), mentionQuery.getStart(), token.length());
        }
        int cursor = mentionQuery.getStart() + insertion.length();
        return new Insertion(nextText, next, cursor);
    }

    public static void highlight(EditText input, MentionDraft draft, int background, int foreground) {
        Editable editable = input.getText();
        for (BackgroundColorSpan span : editable.getSpans(0, editable.length(), BackgroundColorSpan.class)) editable.removeSpan(span);
        for (ForegroundColorSpan span : editable.getSpans(0, editable.length(), ForegroundColorSpan.class)) editable.removeSpan(span);
        for (StyleSpan span : editable.getSpans(0, editable.length(), StyleSpan.class)) editable.removeSpan(span);
        for (MessageMention mention : draft.getMentions()) {
            addMentionSpan(editable, mention.getOffset(), mention.getLength(), background, foreground);
        }
        if (draft.isMentionAll()) {
            addMentionSpan(editable, draft.getMentionAllOffset(), draft.getMentionAllLength(), background, foreground);
        }
    }

    /**
     * Identifies the highlight spans a draft would produce. Typing outside every
     * mention keeps the same key, so the composer can skip the span scan/rebuild
     * churn on each keystroke.
     */
    static String spanKey(MentionDraft draft, int background, int foreground) {
        StringBuilder key = new StringBuilder(64);
        key.append(background).append(':').append(foreground).append(':')
                .append(draft.isMentionAll()).append(':')
                .append(draft.getMentionAllOffset()).append(':')
                .append(draft.getMentionAllLength());
        for (MessageMention mention : draft.getMentions()) {
            key.append('|').append(mention.getOffset()).append(',').append(mention.getLength())
                    .append(',').append(mention.getUserId());
        }
        return key.toString();
    }

    private static void addMentionSpan(Editable editable, int start, int length, int background, int foreground) {
        if (!MentionDraft.isValidRange(editable.toString(), start, length)) return;
        editable.setSpan(new BackgroundColorSpan(background), start, start + length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        editable.setSpan(new ForegroundColorSpan(foreground), start, start + length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        editable.setSpan(new StyleSpan(Typeface.BOLD), start, start + length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
    }
}
