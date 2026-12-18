package com.nexachat.feature.notices;

import android.graphics.Typeface;
import android.text.format.DateUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.nexachat.feature.notices.NoticesRepository.StaffNotice;
import com.google.android.material.button.MaterialButton;
import com.nexachat.R;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Moderation-notice cards with unread emphasis and an explicit mark-as-read action. */
public final class NoticeAdapter extends ListAdapter<StaffNotice, NoticeAdapter.Holder> {

    public interface Listener {
        void onMarkRead(@NonNull String noticeId);
    }

    private final Listener listener;

    private static final DiffUtil.ItemCallback<StaffNotice> DIFF = new DiffUtil.ItemCallback<>() {
        @Override public boolean areItemsTheSame(@NonNull StaffNotice oldItem, @NonNull StaffNotice newItem) {
            return oldItem.id().equals(newItem.id());
        }

        @Override public boolean areContentsTheSame(@NonNull StaffNotice oldItem, @NonNull StaffNotice newItem) {
            return oldItem.equals(newItem);
        }
    };

    public NoticeAdapter(@NonNull Listener listener) {
        super(DIFF);
        this.listener = listener;
    }

    public void submit(@NonNull List<StaffNotice> rows) {
        submitList(new ArrayList<>(rows));
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View row = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_notice, parent, false);
        return new Holder(row);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        StaffNotice notice = getItem(position);
        boolean unread = notice.unread();
        holder.title.setText(NoticeText.kindLabelRes(notice.kind()));
        // Unread is not color-only: the title is bold, a "New" badge shows,
        // and the acknowledge button is present until the notice is read.
        holder.title.setTypeface(null, unread ? Typeface.BOLD : Typeface.NORMAL);
        holder.badge.setVisibility(unread ? View.VISIBLE : View.GONE);
        CharSequence time = formatRelativeTime(notice.createdAt());
        holder.time.setText(time);
        holder.time.setVisibility(time.length() == 0 ? View.GONE : View.VISIBLE);
        boolean hasBody = notice.body() != null && !notice.body().isBlank();
        holder.body.setVisibility(hasBody ? View.VISIBLE : View.GONE);
        if (hasBody) {
            holder.body.setText(notice.body());
        }
        holder.markRead.setVisibility(unread ? View.VISIBLE : View.GONE);
        holder.markRead.setOnClickListener(ignored -> listener.onMarkRead(notice.id()));
    }

    @NonNull
    private static CharSequence formatRelativeTime(@Nullable String iso) {
        if (iso == null || iso.isBlank()) {
            return "";
        }
        try {
            long millis = Instant.parse(iso).toEpochMilli();
            return DateUtils.getRelativeTimeSpanString(
                    millis, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS);
        } catch (Exception ignored) {
            return "";
        }
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final TextView title;
        final TextView badge;
        final TextView time;
        final TextView body;
        final MaterialButton markRead;

        Holder(@NonNull View itemView) {
            super(itemView);
            title = itemView.findViewById(R.id.noticeTitle);
            badge = itemView.findViewById(R.id.noticeUnreadBadge);
            time = itemView.findViewById(R.id.noticeTime);
            body = itemView.findViewById(R.id.noticeBody);
            markRead = itemView.findViewById(R.id.noticeMarkRead);
        }
    }
}
