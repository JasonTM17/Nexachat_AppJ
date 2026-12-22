package com.nexachat.feature.people.adapter;

import android.view.LayoutInflater;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.nexachat.R;
import com.nexachat.databinding.ItemPersonBinding;
import com.nexachat.feature.people.FriendsRepository.Action;
import com.nexachat.feature.people.FriendsRepository.Person;
import com.nexachat.feature.people.PeopleTab;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Web-parity person rows: one identity target (opens profile) and the
 * per-tab primary/secondary actions with the person name in their labels.
 */
public final class PeopleAdapter extends ListAdapter<PeopleAdapter.Row, PeopleAdapter.Holder> {

    public interface Listener {
        void onProfile(@NonNull Person person);

        void onAction(@NonNull Person person, @NonNull Action action);

        void onMessage(@NonNull Person person);
    }

    public record Row(@NonNull Person person, @NonNull PeopleTab tab, boolean busy) {
        public Row {
            Objects.requireNonNull(person, "person");
            Objects.requireNonNull(tab, "tab");
        }
    }

    private static final DiffUtil.ItemCallback<Row> DIFF = new DiffUtil.ItemCallback<>() {
        @Override
        public boolean areItemsTheSame(@NonNull Row oldItem, @NonNull Row newItem) {
            return oldItem.person().userId().equals(newItem.person().userId());
        }

        @Override
        public boolean areContentsTheSame(@NonNull Row oldItem, @NonNull Row newItem) {
            return oldItem.equals(newItem);
        }
    };

    private final Listener listener;

    public PeopleAdapter(@NonNull Listener listener) {
        super(DIFF);
        this.listener = Objects.requireNonNull(listener, "listener");
    }

    public void submit(@NonNull List<Person> people, @NonNull PeopleTab tab, boolean busy) {
        List<Row> rows = new ArrayList<>(people.size());
        for (Person person : people) {
            rows.add(new Row(person, tab, busy));
        }
        submitList(rows);
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(ItemPersonBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        holder.bind(getItem(position), listener);
    }

    static final class Holder extends RecyclerView.ViewHolder {
        private final ItemPersonBinding binding;

        Holder(@NonNull ItemPersonBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }

        void bind(@NonNull Row row, @NonNull Listener listener) {
            Person person = row.person();
            String name = person.displayName();
            float fontScale = binding.getRoot().getResources().getConfiguration().fontScale;
            boolean largeType = fontScale >= 1.3f;
            binding.personName.setText(name);
            binding.personName.setMaxLines(largeType ? Integer.MAX_VALUE : 2);
            binding.personName.setEllipsize(largeType ? null : android.text.TextUtils.TruncateAt.END);
            binding.personAvatar.setName(name);
            binding.personAvatar.setAvatarUrl(person.avatarUrl());
            binding.personAvatar.setOnlineStatus(null);

            String viewProfile = binding.getRoot().getContext().getString(
                    R.string.people_view_profile, name);
            binding.personIdentity.setContentDescription(viewProfile);
            binding.personIdentity.setEnabled(!row.busy());
            binding.personIdentity.setOnClickListener(v -> listener.onProfile(person));

            PeopleTab tab = row.tab();
            boolean hasSecondary = tab == PeopleTab.SUGGESTIONS || tab == PeopleTab.INCOMING;
            if (tab == PeopleTab.FRIENDS) {
                bindButton(binding.personPrimaryAction, R.string.action_message, name,
                        row.busy(), v -> listener.onMessage(person));
            } else {
                Action primary = primaryAction(tab);
                bindButton(binding.personPrimaryAction, primaryLabel(primary), name,
                        row.busy(), v -> listener.onAction(person, primary));
            }
            if (hasSecondary) {
                Action secondary = tab == PeopleTab.SUGGESTIONS ? Action.HIDE : Action.DECLINE;
                binding.personSecondaryAction.setVisibility(android.view.View.VISIBLE);
                bindButton(binding.personSecondaryAction, primaryLabel(secondary), name,
                        row.busy(), v -> listener.onAction(person, secondary));
            } else {
                binding.personSecondaryAction.setVisibility(android.view.View.GONE);
                binding.personSecondaryAction.setOnClickListener(null);
            }
        }

        private static void bindButton(
                @NonNull com.google.android.material.button.MaterialButton button,
                @StringRes int labelRes,
                @NonNull String personName,
                boolean busy,
                @NonNull android.view.View.OnClickListener click) {
            String label = button.getContext().getString(labelRes);
            button.setText(labelRes);
            button.setContentDescription(button.getContext().getString(
                    R.string.people_action_for, label, personName));
            button.setEnabled(!busy);
            button.setOnClickListener(click);
        }

        private static Action primaryAction(@NonNull PeopleTab tab) {
            return switch (tab) {
                case SUGGESTIONS -> Action.REQUEST;
                case INCOMING -> Action.ACCEPT;
                case OUTGOING -> Action.CANCEL;
                case FRIENDS -> throw new IllegalArgumentException("Friends tab uses message");
            };
        }

        @StringRes
        private static int primaryLabel(@NonNull Action action) {
            return switch (action) {
                case REQUEST -> R.string.people_action_request;
                case ACCEPT -> R.string.people_action_accept;
                case DECLINE -> R.string.people_action_decline;
                case CANCEL -> R.string.people_action_cancel;
                case HIDE -> R.string.people_action_hide;
            };
        }
    }
}
