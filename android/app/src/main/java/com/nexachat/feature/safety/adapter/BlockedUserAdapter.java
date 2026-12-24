package com.nexachat.feature.safety.adapter;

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
import java.util.List;
import com.nexachat.feature.safety.repository.SafetyRepository;
/** Blocked-user rows with an inline unblock action. */
public final class BlockedUserAdapter extends ListAdapter<SafetyRepository.BlockedUser, BlockedUserAdapter.Holder> {

    public interface Listener {
        void onUnblock(@NonNull SafetyRepository.BlockedUser user);
    }

    private static final DiffUtil.ItemCallback<SafetyRepository.BlockedUser> DIFF =
            new DiffUtil.ItemCallback<>() {
                @Override
                public boolean areItemsTheSame(
                        @NonNull SafetyRepository.BlockedUser before,
                        @NonNull SafetyRepository.BlockedUser after) {
                    return java.util.Objects.equals(before.userId(), after.userId());
                }

                @Override
                public boolean areContentsTheSame(
                        @NonNull SafetyRepository.BlockedUser before,
                        @NonNull SafetyRepository.BlockedUser after) {
                    return before.equals(after);
                }
            };

    private final Listener listener;

    public BlockedUserAdapter(@NonNull Listener listener) {
        super(DIFF);
        this.listener = listener;
    }

    public void submit(@NonNull List<SafetyRepository.BlockedUser> rows) {
        submitList(List.copyOf(rows));
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View row = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_blocked_user, parent, false);
        return new Holder(row);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        SafetyRepository.BlockedUser user = getItem(position);
        String name = user.displayName() == null || user.displayName().isBlank()
                ? (user.phone() == null ? "" : user.phone())
                : user.displayName();
        holder.name.setText(name);
        holder.avatar.setName(name);
        holder.avatar.setAvatarUrl(user.avatarUrl());
        holder.avatar.setOnlineStatus(null);
        // The row is one tap target: the avatar's own label would repeat the
        // name already carried by the row content description.
        holder.avatar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        boolean showPhone = user.phone() != null
                && !user.phone().isBlank()
                && !user.phone().equals(name);
        holder.phone.setVisibility(showPhone ? View.VISIBLE : View.GONE);
        if (showPhone) {
            holder.phone.setText(user.phone());
        }
        // The row is one tap target: its name must be the announced label, and
        // the unblock action must name the person instead of overriding the
        // button's visible "Unblock" text.
        holder.itemView.setContentDescription(name);
        holder.unblock.setContentDescription(holder.itemView.getContext()
                .getString(R.string.cd_unblock_user_named, name));
        holder.unblock.setOnClickListener(ignored -> listener.onUnblock(user));
    }

    public static final class Holder extends RecyclerView.ViewHolder {
        public final AvatarView avatar;
        public final TextView name;
        public final TextView phone;
        public final MaterialButton unblock;

        public Holder(@NonNull View itemView) {
            super(itemView);
            avatar = itemView.findViewById(R.id.blockedAvatar);
            name = itemView.findViewById(R.id.blockedName);
            phone = itemView.findViewById(R.id.blockedPhone);
            unblock = itemView.findViewById(R.id.unblockButton);
        }
    }
}
