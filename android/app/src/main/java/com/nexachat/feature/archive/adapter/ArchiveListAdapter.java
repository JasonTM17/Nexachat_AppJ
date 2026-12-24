package com.nexachat.feature.archive.adapter;

import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.nexachat.R;
import com.nexachat.databinding.ItemArchiveRowBinding;
import java.util.Objects;
import com.nexachat.feature.archive.dto.ArchivePage;
import com.nexachat.feature.archive.model.ArchiveText;
import com.nexachat.feature.archive.model.ArchiveType;
import com.nexachat.feature.archive.viewmodel.ArchiveUiState;
/** Accessible file or link list for the active archive tab. */
public final class ArchiveListAdapter
        extends ListAdapter<ArchivePage.Item, ArchiveListAdapter.Holder> {

    private static final Object PAYLOAD_SENDERS = new Object();

    private final ArchiveType type;
    private final Listener listener;
    @Nullable private ArchiveUiState state;

    public ArchiveListAdapter(@NonNull ArchiveType type, @NonNull Listener listener) {
        super(DIFF);
        if (type == ArchiveType.MEDIA) {
            throw new IllegalArgumentException("media uses the grid adapter");
        }
        this.type = type;
        this.listener = Objects.requireNonNull(listener, "listener");
    }

    public void setState(@NonNull ArchiveUiState nextState) {
        ArchiveUiState previous = state;
        state = nextState;
        if (previous != null && !Objects.equals(previous.getSenders(), nextState.getSenders())
                && getItemCount() > 0) {
            notifyItemRangeChanged(0, getItemCount(), PAYLOAD_SENDERS);
        }
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemArchiveRowBinding binding = ItemArchiveRowBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false);
        return new Holder(binding);
    }

    @Override
    public void onBindViewHolder(
            @NonNull Holder holder,
            int position,
            @NonNull java.util.List<Object> payloads) {
        if (payloads.contains(PAYLOAD_SENDERS)) {
            ArchiveUiState currentState = state;
            if (currentState == null) {
                return;
            }
            ArchivePage.Item item = getItem(position);
            String title = titleOf(holder.binding, item);
            bindSenderDetails(holder.binding, currentState, item, title);
            return;
        }
        super.onBindViewHolder(holder, position, payloads);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        ArchivePage.Item item = getItem(position);
        ArchiveUiState currentState = state;
        if (currentState == null) {
            return;
        }
        ItemArchiveRowBinding binding = holder.binding;
        boolean file = type == ArchiveType.FILE;
        String title = titleOf(binding, item);
        binding.archiveRowTitle.setText(title);
        binding.archiveRowIcon.setVisibility(View.VISIBLE);
        binding.archiveRowIcon.setImageResource(file ? R.drawable.ic_attach_file : R.drawable.ic_language);
        bindSenderDetails(binding, currentState, item, title);
        binding.archiveRowOptions.setContentDescription(
                binding.getRoot().getContext().getString(R.string.archive_item_options_for, title));
        binding.getRoot().setOnClickListener(view -> listener.onOpen(item));
        binding.archiveRowOptions.setOnClickListener(view -> listener.onOptions(item, view));
    }

    @NonNull
    private String titleOf(@NonNull ItemArchiveRowBinding binding, @NonNull ArchivePage.Item item) {
        ArchivePage.Attachment attachment = item.getAttachment();
        if (type == ArchiveType.FILE) {
            return attachment == null || isBlank(attachment.getFileName())
                    ? binding.getRoot().getContext().getString(R.string.archive_tab_files)
                    : attachment.getFileName();
        }
        return item.getLink() == null || isBlank(item.getLink().getUrl())
                ? binding.getRoot().getContext().getString(R.string.archive_tab_links)
                : item.getLink().getUrl();
    }

    private void bindSenderDetails(
            @NonNull ItemArchiveRowBinding binding,
            @NonNull ArchiveUiState currentState,
            @NonNull ArchivePage.Item item,
            @NonNull String title) {
        ArchivePage.Attachment attachment = item.getAttachment();
        String details = ArchiveText.details(binding.getRoot().getContext(), currentState, item);
        if (type == ArchiveType.FILE && attachment != null && attachment.getSizeBytes() != null
                && attachment.getSizeBytes() >= 0L) {
            details = binding.getRoot().getContext().getString(
                    R.string.archive_file_details,
                    details,
                    Formatter.formatShortFileSize(
                            binding.getRoot().getContext(), attachment.getSizeBytes()));
        }
        binding.archiveRowDetails.setText(details);
        binding.getRoot().setContentDescription(ArchiveText.accessibilityDescription(
                binding.getRoot().getContext(), currentState, title, item));
    }

    private static boolean isBlank(@Nullable String value) {
        return value == null || value.isBlank();
    }

    private static final DiffUtil.ItemCallback<ArchivePage.Item> DIFF =
            new DiffUtil.ItemCallback<>() {
                @Override
                public boolean areItemsTheSame(
                        @NonNull ArchivePage.Item oldItem,
                        @NonNull ArchivePage.Item newItem) {
                    return oldItem.stableKey().equals(newItem.stableKey());
                }

                @Override
                public boolean areContentsTheSame(
                        @NonNull ArchivePage.Item oldItem,
                        @NonNull ArchivePage.Item newItem) {
                    return oldItem.equals(newItem);
                }
            };

    public interface Listener {
        void onOpen(@NonNull ArchivePage.Item item);

        void onOptions(@NonNull ArchivePage.Item item, @NonNull View anchor);
    }

    public static final class Holder extends RecyclerView.ViewHolder {
        private final ItemArchiveRowBinding binding;

        public Holder(ItemArchiveRowBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
