package com.nexachat.feature.people.adapter;

import android.content.Context;
import android.content.res.ColorStateList;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.nexachat.R;
import com.nexachat.databinding.ItemPersonBinding;
import com.nexachat.feature.people.repository.FriendsRepository.Action;
import com.nexachat.feature.people.repository.FriendsRepository.Person;
import com.nexachat.feature.people.model.PeopleTab;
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

    public record Row(
            @NonNull Person person,
            @NonNull PeopleTab tab,
            boolean busy,
            boolean highlighted) {
        public Row {
            Objects.requireNonNull(person, "person");
            Objects.requireNonNull(tab, "tab");
        }

        public Row(@NonNull Person person, @NonNull PeopleTab tab, boolean busy) {
            this(person, tab, busy, false);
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
        submit(people, tab, busy, null);
    }

    public void submit(
            @NonNull List<Person> people,
            @NonNull PeopleTab tab,
            boolean busy,
            @Nullable String highlightedUserId) {
        List<Row> rows = new ArrayList<>(people.size());
        for (Person person : people) {
            boolean highlighted = highlightedUserId != null
                    && highlightedUserId.equals(person.userId());
            rows.add(new Row(person, tab, busy, highlighted));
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
            String name = person.label();
            float fontScale = binding.getRoot().getResources().getConfiguration().fontScale;
            boolean largeType = fontScale >= 1.3f;
            binding.personName.setText(name);
            binding.personName.setMaxLines(largeType ? Integer.MAX_VALUE : 2);
            binding.personName.setEllipsize(largeType ? null : android.text.TextUtils.TruncateAt.END);
            binding.personAvatar.setName(name);
            binding.personAvatar.setAvatarUrl(person.avatarUrl());
            binding.personAvatar.setOnlineStatus(null);

            PeopleTab tab = row.tab();
            String status = binding.getRoot().getContext().getString(
                    statusLabel(tab, row.highlighted()));
            binding.personBadge.setImageResource(badgeIcon(tab, row.highlighted()));
            binding.personTag.setVisibility(row.highlighted() ? View.VISIBLE : View.GONE);
            binding.personIdentity.setContentDescription(binding.getRoot().getContext().getString(
                    R.string.people_view_profile_status, name, status));
            binding.personIdentity.setEnabled(true);
            binding.personIdentity.setOnClickListener(v -> listener.onProfile(person));

            boolean hasSecondary = tab == PeopleTab.SUGGESTIONS || tab == PeopleTab.INCOMING;
            setActionWeights(binding.personPrimaryAction, binding.personSecondaryAction, tab);
            if (tab == PeopleTab.FRIENDS) {
                bindButton(binding.personPrimaryAction, R.string.action_message, name,
                        row.busy(), v -> listener.onMessage(person));
            } else {
                Action primary = primaryAction(tab);
                bindButton(binding.personPrimaryAction, primaryLabel(primary), name,
                        row.busy(), v -> listener.onAction(person, primary));
            }
            applyPrimaryEmphasis(binding.personPrimaryAction, tab);
            if (hasSecondary) {
                Action secondary = tab == PeopleTab.SUGGESTIONS ? Action.HIDE : Action.DECLINE;
                binding.personSecondaryAction.setVisibility(View.VISIBLE);
                bindButton(binding.personSecondaryAction, primaryLabel(secondary), name,
                        row.busy(), v -> listener.onAction(person, secondary));
            } else {
                binding.personSecondaryAction.setVisibility(View.GONE);
                binding.personSecondaryAction.setOnClickListener(null);
            }
        }

        /** Size actions by verb length so labels stay on one line at 200% type. */
        private static void setActionWeights(
                @NonNull MaterialButton primary,
                @NonNull MaterialButton secondary,
                @NonNull PeopleTab tab) {
            switch (tab) {
                case SUGGESTIONS -> {
                    setWeight(primary, 2f);
                    setWeight(secondary, 1f);
                }
                case INCOMING -> {
                    setWeight(primary, 1f);
                    setWeight(secondary, 1f);
                }
                default -> {
                    setWeight(primary, 1f);
                    setWeight(secondary, 1f);
                }
            }
        }

        private static void setWeight(@NonNull View view, float weight) {
            ViewGroup.LayoutParams params = view.getLayoutParams();
            if (params instanceof LinearLayout.LayoutParams linear && linear.weight != weight) {
                linear.weight = weight;
                view.setLayoutParams(linear);
            }
        }

        @StringRes
        private static int statusLabel(@NonNull PeopleTab tab, boolean highlighted) {
            if (highlighted) return R.string.people_status_new;
            return switch (tab) {
                case SUGGESTIONS -> R.string.people_status_suggestions;
                case INCOMING -> R.string.people_status_incoming;
                case OUTGOING -> R.string.people_status_outgoing;
                case FRIENDS -> R.string.people_status_friends;
            };
        }

        private static int badgeIcon(@NonNull PeopleTab tab, boolean highlighted) {
            if (highlighted) return R.drawable.ic_star;
            return switch (tab) {
                case SUGGESTIONS, INCOMING -> R.drawable.ic_person_add;
                case OUTGOING -> R.drawable.ic_check;
                case FRIENDS -> R.drawable.ic_check_circle;
            };
        }

        /**
         * Positive friend actions (add friend / accept) keep the single filled primary
         * accent per card; ongoing maintenance actions (message / withdraw request)
         * use the tonal primary pair so lists do not read as walls of dark buttons.
         */
        private static void applyPrimaryEmphasis(
                @NonNull MaterialButton button, @NonNull PeopleTab tab) {
            boolean tonal = tab == PeopleTab.OUTGOING || tab == PeopleTab.FRIENDS;
            Context context = button.getContext();
            int enabledBg = tonal
                    ? MaterialColors.getColor(button, com.google.android.material.R.attr.colorPrimaryContainer)
                    : MaterialColors.getColor(button, androidx.appcompat.R.attr.colorPrimary);
            int enabledFg = tonal
                    ? MaterialColors.getColor(button, com.google.android.material.R.attr.colorOnPrimaryContainer)
                    : MaterialColors.getColor(button, com.google.android.material.R.attr.colorOnPrimary);
            int disabledBg = ContextCompat.getColor(context, R.color.nexa_disabled_container);
            int disabledFg = ContextCompat.getColor(context, R.color.nexa_on_disabled);
            int[][] states = new int[][] { {-android.R.attr.state_enabled}, {} };
            button.setBackgroundTintList(new ColorStateList(states, new int[] { disabledBg, enabledBg }));
            button.setTextColor(new ColorStateList(states, new int[] { disabledFg, enabledFg }));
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
