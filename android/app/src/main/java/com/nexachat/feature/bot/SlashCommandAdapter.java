package com.nexachat.feature.bot;

import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.color.MaterialColors;
import com.nexachat.R;
import java.util.List;
import java.util.function.Consumer;

/** Bounded, wrapping and keyboard-selectable server-defined command rows. */
public final class SlashCommandAdapter extends RecyclerView.Adapter<SlashCommandAdapter.Holder> {
    private List<SlashCommandRules.Candidate> items = List.of();
    private final Consumer<SlashCommandRules.Candidate> onSelected;
    private RecyclerView recycler;

    public SlashCommandAdapter(Consumer<SlashCommandRules.Candidate> onSelected) {
        this.onSelected = onSelected;
    }
    public void submit(List<SlashCommandRules.Candidate> candidates) {
        items = List.copyOf(candidates.subList(0, Math.min(candidates.size(), SlashCommandRules.MAX_SUGGESTIONS)));
        notifyDataSetChanged();
    }
    public boolean focusFirst() {
        RecyclerView owner = recycler;
        if (owner == null || items.isEmpty()) return false;
        owner.scrollToPosition(0);
        owner.post(() -> {
            if (recycler != owner) return;
            RecyclerView.ViewHolder holder = owner.findViewHolderForAdapterPosition(0);
            if (holder != null) holder.itemView.requestFocus();
        });
        return true;
    }
    @NonNull @Override public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        LinearLayout row = new LinearLayout(parent.getContext());
        row.setOrientation(LinearLayout.VERTICAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(parent.getResources().getDimensionPixelSize(R.dimen.list_item_min_height));
        int inset = parent.getResources().getDimensionPixelSize(R.dimen.space_md);
        int gap = parent.getResources().getDimensionPixelSize(R.dimen.space_sm);
        row.setPadding(inset, gap, inset, gap);
        row.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        row.setFocusable(true);
        row.setClickable(true);
        android.util.TypedValue ripple = new android.util.TypedValue();
        if (row.getContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true))
            row.setBackgroundResource(ripple.resourceId);
        TextView token = new TextView(row.getContext());
        token.setTextAppearance(R.style.TextAppearance_NexaChat_TitleMedium);
        token.setTextColor(MaterialColors.getColor(row, com.google.android.material.R.attr.colorPrimary));
        token.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        TextView description = new TextView(row.getContext());
        description.setTextAppearance(R.style.TextAppearance_NexaChat_BodyMedium);
        description.setTextColor(MaterialColors.getColor(row, com.google.android.material.R.attr.colorOnSurfaceVariant));
        description.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(token);
        row.addView(description);
        return new Holder(row, token, description);
    }
    @Override public void onBindViewHolder(@NonNull Holder holder, int position) {
        SlashCommandRules.Candidate item = items.get(position);
        holder.token.setText(item.getQualifiedCommand());
        holder.description.setText(item.getDescription() + " · " + item.getBotName());
        holder.itemView.setContentDescription(holder.itemView.getContext().getString(
                R.string.bot_suggestion_description, item.getQualifiedCommand(), item.getDescription(), item.getBotName()));
        holder.itemView.setOnClickListener(v -> onSelected.accept(item));
        holder.itemView.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_UP
                    && (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_DPAD_CENTER)) {
                onSelected.accept(item);
                return true;
            }
            return false;
        });
    }
    @Override public int getItemCount() { return items.size(); }
    @Override public void onAttachedToRecyclerView(@NonNull RecyclerView owner) {
        super.onAttachedToRecyclerView(owner); recycler = owner;
    }
    @Override public void onDetachedFromRecyclerView(@NonNull RecyclerView owner) {
        if (recycler == owner) recycler = null;
        super.onDetachedFromRecyclerView(owner);
    }
    static final class Holder extends RecyclerView.ViewHolder {
        final TextView token, description;
        Holder(View row, TextView token, TextView description) {
            super(row); this.token = token; this.description = description;
        }
    }
}
