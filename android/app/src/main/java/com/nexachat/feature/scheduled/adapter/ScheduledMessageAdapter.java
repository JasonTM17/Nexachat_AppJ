package com.nexachat.feature.scheduled.adapter;

import android.content.Context;
import android.content.res.ColorStateList;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.ColorRes;
import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.nexachat.R;
import com.nexachat.core.ui.support.PreviewText;
import com.nexachat.databinding.ItemScheduledMessageBinding;
import java.util.Objects;
import com.nexachat.feature.scheduled.model.ScheduledMessage;
import com.nexachat.feature.scheduled.model.ScheduledMessageStatus;
import com.nexachat.feature.scheduled.model.ScheduledMessageText;
import com.nexachat.feature.scheduled.model.ScheduledStatusStyle;
/**
 * Scheduled rows for the caller's own pending/failed/recently-sent messages.
 * The overflow affordance only appears while the row can still be cancelled.
 */
public final class ScheduledMessageAdapter
        extends ListAdapter<ScheduledMessage, ScheduledMessageAdapter.ScheduledViewHolder> {

    public interface Listener {
        void onMenu(@NonNull ScheduledMessage message, @NonNull View anchor);
    }

    private static final DiffUtil.ItemCallback<ScheduledMessage> DIFF =
            new DiffUtil.ItemCallback<ScheduledMessage>() {
                @Override
                public boolean areItemsTheSame(
                        @NonNull ScheduledMessage oldItem, @NonNull ScheduledMessage newItem) {
                    return oldItem.getId().equals(newItem.getId());
                }

                @Override
                public boolean areContentsTheSame(
                        @NonNull ScheduledMessage oldItem, @NonNull ScheduledMessage newItem) {
                    return oldItem.equals(newItem);
                }
            };

    private final Listener listener;

    public ScheduledMessageAdapter(@NonNull Listener listener) {
        super(DIFF);
        this.listener = Objects.requireNonNull(listener, "listener");
    }

    @NonNull
    @Override
    public ScheduledViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemScheduledMessageBinding binding = ItemScheduledMessageBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false);
        return new ScheduledViewHolder(binding);
    }

    @Override
    public void onBindViewHolder(@NonNull ScheduledViewHolder holder, int position) {
        holder.bind(getItem(position), listener);
    }

    public static final class ScheduledViewHolder extends RecyclerView.ViewHolder {
        private final ItemScheduledMessageBinding binding;

        public ScheduledViewHolder(@NonNull ItemScheduledMessageBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }

        public void bind(@NonNull ScheduledMessage message, @NonNull Listener listener) {
            Context context = binding.getRoot().getContext();
            String body = message.getBody().isBlank()
                    ? context.getString(R.string.scheduled_body_unavailable)
                    : message.getBody();
            PreviewText.SCHEDULED.bindExpandable(binding.scheduledBody, binding.scheduledToggle, body);
            binding.scheduledTime.setText(
                    ScheduledMessageText.dateTime(context, message.getSendAt()));
            binding.scheduledStatus.setText(
                    ScheduledMessageText.statusLine(context, message));
            applyStatusTone(context, message.getStatus());
            binding.scheduledMenu.setVisibility(
                    message.isCancelable() ? View.VISIBLE : View.GONE);
            binding.scheduledMenu.setOnClickListener(anchor ->
                    listener.onMenu(message, binding.scheduledMenu));
        }

        /** Renders the status as a tonal pill: pending accent, failed error, terminal neutral. */
        private void applyStatusTone(@NonNull Context context, @NonNull ScheduledMessageStatus status) {
            int containerAttr;
            int contentAttr;
            @ColorRes int containerFallback;
            @ColorRes int contentFallback;
            switch (ScheduledStatusStyle.toneFor(status)) {
                case PENDING:
                    containerAttr = com.google.android.material.R.attr.colorSecondaryContainer;
                    contentAttr = com.google.android.material.R.attr.colorOnSecondaryContainer;
                    containerFallback = R.color.colorSecondaryContainer;
                    contentFallback = R.color.colorOnSecondaryContainer;
                    break;
                case ERROR:
                    containerAttr = com.google.android.material.R.attr.colorErrorContainer;
                    contentAttr = com.google.android.material.R.attr.colorOnErrorContainer;
                    containerFallback = R.color.colorErrorContainer;
                    contentFallback = R.color.colorOnErrorContainer;
                    break;
                case NEUTRAL:
                default:
                    containerAttr = com.google.android.material.R.attr.colorSurfaceContainerHighest;
                    contentAttr = com.google.android.material.R.attr.colorOnSurfaceVariant;
                    containerFallback = R.color.colorSurfaceContainerHigh;
                    contentFallback = R.color.colorOnSurfaceVariant;
                    break;
            }
            binding.scheduledStatus.setBackgroundTintList(ColorStateList.valueOf(
                    themeColor(context, containerAttr, containerFallback)));
            binding.scheduledStatus.setTextColor(
                    themeColor(context, contentAttr, contentFallback));
        }

        private static int themeColor(
                @NonNull Context context, int attr, @ColorRes int fallbackColorRes) {
            TypedValue value = new TypedValue();
            if (context.getTheme().resolveAttribute(attr, value, true)) {
                return value.resourceId != 0
                        ? ContextCompat.getColor(context, value.resourceId)
                        : value.data;
            }
            return ContextCompat.getColor(context, fallbackColorRes);
        }
    }
}
