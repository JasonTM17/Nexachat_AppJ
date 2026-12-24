package com.nexachat.feature.bot.adapter;


import com.nexachat.feature.bot.model.SlashCommandRules;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import com.nexachat.R;
import com.nexachat.databinding.ItemSlashCommandBinding;
import java.util.List;
import java.util.function.Consumer;

/** Bounded, wrapping and keyboard-selectable server-defined command rows from XML. */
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
        return new Holder(ItemSlashCommandBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false));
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
        Holder(ItemSlashCommandBinding binding) {
            super(binding.getRoot());
            this.token = binding.botSlashRowToken;
            this.description = binding.botSlashRowDescription;
        }
    }
}
