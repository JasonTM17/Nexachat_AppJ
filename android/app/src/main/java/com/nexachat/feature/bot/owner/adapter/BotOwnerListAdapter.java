package com.nexachat.feature.bot.owner.adapter;


import com.nexachat.feature.bot.owner.viewmodel.MyBotsViewModel;
import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;
import com.nexachat.R;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.OwnerBotDto;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Native owner bot rows: display name, {@code @username}, token state and the
 * confirmed delivery mode. The whole row is the tap target and reports the bot
 * DTO so the list can navigate by its canonical UUID only.
 */
public final class BotOwnerListAdapter
        extends RecyclerView.Adapter<BotOwnerListAdapter.RowHolder> {

    public interface Listener {
        void onBotSelected(@NonNull OwnerBotDto bot);
    }

    private final Listener listener;
    private final List<OwnerBotDto> bots = new ArrayList<>();

    public BotOwnerListAdapter(@NonNull Listener listener) {
        this.listener = listener;
    }

    public void submitBots(@Nullable List<OwnerBotDto> updated) {
        List<OwnerBotDto> previous = new ArrayList<>(bots);
        List<OwnerBotDto> next = updated == null ? List.of() : new ArrayList<>(updated);
        DiffUtil.DiffResult diff = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override public int getOldListSize() { return previous.size(); }
            @Override public int getNewListSize() { return next.size(); }
            @Override public boolean areItemsTheSame(int oldPos, int newPos) {
                OwnerBotDto a = previous.get(oldPos);
                OwnerBotDto b = next.get(newPos);
                if (a == null || b == null) return a == b;
                return Objects.equals(a.getId(), b.getId());
            }
            @Override public boolean areContentsTheSame(int oldPos, int newPos) {
                OwnerBotDto a = previous.get(oldPos);
                OwnerBotDto b = next.get(newPos);
                if (a == null || b == null) return a == b;
                String modeA = a.getDelivery() == null ? null : a.getDelivery().getMode();
                String modeB = b.getDelivery() == null ? null : b.getDelivery().getMode();
                return Objects.equals(a.getDisplayName(), b.getDisplayName())
                        && Objects.equals(a.getUsername(), b.getUsername())
                        && a.isCredentialActive() == b.isCredentialActive()
                        && Objects.equals(modeA, modeB);
            }
        });
        bots.clear();
        bots.addAll(next);
        diff.dispatchUpdatesTo(this);
    }

    public int botCount() {
        return bots.size();
    }

    @NonNull
    @Override
    public RowHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_bot_owner, parent, false);
        return new RowHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull RowHolder holder, int position) {
        holder.bind(bots.get(position));
    }

    @Override
    public int getItemCount() {
        return bots.size();
    }

    @Override
    public long getItemId(int position) {
        OwnerBotDto bot = bots.get(position);
        return bot == null || bot.getId() == null ? position : bot.getId().hashCode();
    }

    final class RowHolder extends RecyclerView.ViewHolder {
        private final TextView nameView;
        private final TextView usernameView;
        private final TextView tokenStatusView;
        private final TextView deliveryModeView;

        RowHolder(@NonNull View itemView) {
            super(itemView);
            nameView = itemView.findViewById(R.id.botOwnerItemName);
            usernameView = itemView.findViewById(R.id.botOwnerItemUsername);
            tokenStatusView = itemView.findViewById(R.id.botOwnerItemTokenStatus);
            deliveryModeView = itemView.findViewById(R.id.botOwnerItemDeliveryMode);
        }

        void bind(@Nullable OwnerBotDto bot) {
            if (bot == null) {
                itemView.setOnClickListener(null);
                itemView.setContentDescription(null);
                return;
            }
            Context context = itemView.getContext();
            String name = bot.getDisplayName() == null ? "" : bot.getDisplayName();
            String username = bot.getUsername() == null ? "" : bot.getUsername();
            int tokenRes = bot.isCredentialActive()
                    ? R.string.bot_token_active : R.string.bot_token_revoked;
            String mode = bot.getDelivery() == null ? null : bot.getDelivery().getMode();
            int deliveryRes = MyBotsViewModel.MODE_WEBHOOK.equals(mode)
                    ? R.string.bot_delivery_mode_webhook : R.string.bot_delivery_mode_polling;
            nameView.setText(name);
            usernameView.setText("@" + username);
            tokenStatusView.setText(tokenRes);
            deliveryModeView.setText(deliveryRes);
            itemView.setContentDescription(name + ", @" + username + ", "
                    + context.getString(tokenRes) + ", " + context.getString(deliveryRes));
            itemView.setOnClickListener(v -> {
                if (bot.getId() != null && !bot.getId().isBlank()) {
                    listener.onBotSelected(bot);
                }
            });
        }
    }
}
