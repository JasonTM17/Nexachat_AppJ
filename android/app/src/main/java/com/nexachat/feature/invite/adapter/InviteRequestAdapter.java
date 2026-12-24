package com.nexachat.feature.invite.adapter;

import android.text.format.DateFormat;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.button.MaterialButton;
import com.nexachat.R;
import com.nexachat.core.ui.components.AvatarView;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Date;
import java.util.Objects;
import com.nexachat.feature.invite.dto.JoinRequestResponse;
/** Accessible pending-request rows with approve and reject actions. */
public final class InviteRequestAdapter
        extends ListAdapter<JoinRequestResponse, InviteRequestAdapter.Holder> {
    public interface Listener {
        void onReview(@NonNull String requestId, boolean approve);
    }

    private static final Object PAYLOAD_ACTIONS_ENABLED = new Object();

    private final Listener listener;
    private boolean actionsEnabled = true;

    public InviteRequestAdapter(Listener listener) {
        super(new DiffUtil.ItemCallback<>() {
            @Override
            public boolean areItemsTheSame(
                    @NonNull JoinRequestResponse oldItem,
                    @NonNull JoinRequestResponse newItem) {
                return oldItem.id != null && oldItem.id.equals(newItem.id);
            }

            @Override
            public boolean areContentsTheSame(
                    @NonNull JoinRequestResponse oldItem,
                    @NonNull JoinRequestResponse newItem) {
                return areSameContent(oldItem, newItem);
            }
        });
        this.listener = listener;
    }

    public static boolean areSameContent(JoinRequestResponse left, JoinRequestResponse right) {
        return Objects.equals(left.status, right.status)
                && Objects.equals(left.createdAt, right.createdAt)
                && sameUser(left.user, right.user);
    }

    private static boolean sameUser(
            @androidx.annotation.Nullable JoinRequestResponse.UserSummary left,
            @androidx.annotation.Nullable JoinRequestResponse.UserSummary right) {
        return left == right || (left != null && right != null
                && Objects.equals(left.id, right.id)
                && Objects.equals(left.displayName, right.displayName)
                && Objects.equals(left.avatarUrl, right.avatarUrl));
    }

    public void setActionsEnabled(boolean enabled) {
        if (actionsEnabled == enabled) return;
        actionsEnabled = enabled;
        notifyItemRangeChanged(0, getItemCount(), PAYLOAD_ACTIONS_ENABLED);
    }

    @NonNull @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View row = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_invite_join_request, parent, false);
        return new Holder(row);
    }

    @Override
    public void onBindViewHolder(
            @NonNull Holder holder,
            int position,
            @NonNull java.util.List<Object> payloads) {
        if (!payloads.isEmpty()) {
            holder.approve.setEnabled(actionsEnabled);
            holder.reject.setEnabled(actionsEnabled);
            return;
        }
        super.onBindViewHolder(holder, position, payloads);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        JoinRequestResponse request = getItem(position);
        android.content.Context context = holder.itemView.getContext();
        String name = requesterName(request.user,
                context.getString(R.string.invite_requester_unknown));
        holder.avatar.setName(name);
        holder.avatar.setAvatarUrl(request.user == null ? null : request.user.avatarUrl);
        // The row is one tap target: the avatar's own label would repeat the
        // requester name already announced from the row text.
        holder.avatar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        holder.name.setText(name);
        holder.time.setText(context.getString(
                R.string.invite_request_time, formatDate(holder, request.createdAt)));
        holder.approve.setEnabled(actionsEnabled);
        holder.reject.setEnabled(actionsEnabled);
        holder.approve.setContentDescription(
                context.getString(R.string.invite_approve_for, name));
        holder.reject.setContentDescription(
                context.getString(R.string.invite_reject_for, name));
        holder.approve.setOnClickListener(v -> {
            if (request.id != null) listener.onReview(request.id, true);
        });
        holder.reject.setOnClickListener(v -> {
            if (request.id != null) listener.onReview(request.id, false);
        });
    }

    static String requesterName(
            @androidx.annotation.Nullable JoinRequestResponse.UserSummary user,
            @NonNull String unknownFallback) {
        String raw = user == null || user.displayName == null ? "" : user.displayName.trim();
        return raw.isEmpty() ? unknownFallback : raw;
    }

    private static String formatDate(Holder holder, String raw) {
        if (raw == null) return "";
        try {
            Date date = Date.from(Instant.parse(raw));
            return DateFormat.getMediumDateFormat(holder.itemView.getContext()).format(date)
                    + " " + DateFormat.getTimeFormat(holder.itemView.getContext()).format(date);
        } catch (DateTimeParseException invalid) {
            return "";
        }
    }

    public static final class Holder extends RecyclerView.ViewHolder {
        public final AvatarView avatar;
        public final TextView name;
        public final TextView time;
        public final MaterialButton approve;
        public final MaterialButton reject;

        public Holder(@NonNull View itemView) {
            super(itemView);
            avatar = itemView.findViewById(R.id.requestAvatar);
            name = itemView.findViewById(R.id.requestName);
            time = itemView.findViewById(R.id.requestTime);
            approve = itemView.findViewById(R.id.approveButton);
            reject = itemView.findViewById(R.id.rejectButton);
        }
    }
}
