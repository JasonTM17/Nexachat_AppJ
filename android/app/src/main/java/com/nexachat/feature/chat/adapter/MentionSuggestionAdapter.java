package com.nexachat.feature.chat.adapter;

import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import com.nexachat.R;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import com.nexachat.feature.chat.model.MentionPickerRules;
/** Small inline picker. Every row meets the app's 48dp touch-target minimum. */
public final class MentionSuggestionAdapter extends RecyclerView.Adapter<MentionSuggestionAdapter.Holder> {
    private static final int MAX_ROWS = 5;
    private List<MentionPickerRules.Suggestion> items = List.of();
    private final Consumer<MentionPickerRules.Suggestion> onSelected;

    public MentionSuggestionAdapter(Consumer<MentionPickerRules.Suggestion> onSelected) {
        this.onSelected = onSelected;
        setHasStableIds(false);
    }

    public void submit(List<MentionPickerRules.Suggestion> suggestions) {
        // focusFirst() can run immediately after submit, so update the visible slots synchronously.
        List<MentionPickerRules.Suggestion> previous = items;
        items = suggestions == null ? List.of()
                : List.copyOf(suggestions.subList(0, Math.min(suggestions.size(), MAX_ROWS)));
        int common = Math.min(previous.size(), items.size());
        for (int i = 0; i < common; i++) {
            MentionPickerRules.Suggestion before = previous.get(i);
            MentionPickerRules.Suggestion after = items.get(i);
            if (before.isAll() != after.isAll()
                    || !Objects.equals(before.getUserId(), after.getUserId())
                    || !Objects.equals(before.getDisplayName(), after.getDisplayName())) {
                notifyItemChanged(i);
            }
        }
        if (previous.size() > common) notifyItemRangeRemoved(common, previous.size() - common);
        if (items.size() > common) notifyItemRangeInserted(common, items.size() - common);
    }

    public boolean focusFirst() {
        if (items.isEmpty()) return false;
        RecyclerView recycler = currentRecycler;
        if (recycler == null) return false;
        recycler.scrollToPosition(0);
        recycler.post(() -> {
            RecyclerView.ViewHolder holder = recycler.findViewHolderForAdapterPosition(0);
            if (holder != null) holder.itemView.requestFocus();
        });
        return true;
    }

    private RecyclerView currentRecycler;

    @NonNull @Override public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        TextView row = new TextView(parent.getContext());
        float density = parent.getResources().getDisplayMetrics().density;
        row.setLayoutParams(new RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.round(48f * density)));
        row.setMinHeight(Math.round(48f * density));
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Math.round(16f * density), 0, Math.round(16f * density), 0);
        row.setMaxLines(1);
        row.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f);
        row.setFocusable(true);
        row.setClickable(true);
        android.util.TypedValue background = new android.util.TypedValue();
        if (row.getContext().getTheme().resolveAttribute(
                android.R.attr.selectableItemBackground, background, true)) {
            row.setBackgroundResource(background.resourceId);
        }
        return new Holder(row);
    }

    @Override public void onBindViewHolder(@NonNull Holder holder, int position) {
        MentionPickerRules.Suggestion suggestion = items.get(position);
        TextView row = (TextView) holder.itemView;
        if (suggestion.isAll()) {
            row.setText(R.string.mention_all_picker);
            row.setContentDescription(row.getContext().getString(R.string.mention_all_picker));
        } else {
            String name = suggestion.getDisplayName() == null ? "" : suggestion.getDisplayName();
            row.setText(name);
            row.setContentDescription(row.getContext().getString(R.string.mention_person_picker, name));
        }
        row.setOnClickListener(view -> onSelected.accept(suggestion));
        row.setOnKeyListener((view, keyCode, event) -> {
            if (event.getAction() == android.view.KeyEvent.ACTION_UP
                    && (keyCode == android.view.KeyEvent.KEYCODE_ENTER
                    || keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER)) {
                onSelected.accept(suggestion);
                return true;
            }
            return false;
        });
    }

    @Override public void onAttachedToRecyclerView(@NonNull RecyclerView recyclerView) {
        super.onAttachedToRecyclerView(recyclerView);
        currentRecycler = recyclerView;
    }

    @Override public void onDetachedFromRecyclerView(@NonNull RecyclerView recyclerView) {
        if (currentRecycler == recyclerView) currentRecycler = null;
        super.onDetachedFromRecyclerView(recyclerView);
    }

    @Override public int getItemCount() { return items.size(); }

    public static final class Holder extends RecyclerView.ViewHolder {
        public Holder(@NonNull TextView itemView) { super(itemView); }
    }
}
