package com.nexachat.feature.contacts.adapter;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.nexachat.R;
import com.nexachat.core.common.PersonContactSubtitle;
import com.nexachat.core.ui.components.AvatarView;
import com.nexachat.data.support.Contact;
import com.nexachat.feature.contacts.model.ContactSections;
import java.util.List;
/**
 * Contact rows grouped under initial-letter badge headers. Each section forms
 * one rounded tonal band built from the first/middle/last row backgrounds.
 */
public final class ContactListAdapter extends ListAdapter<ContactSections.Row, RecyclerView.ViewHolder> {

    private static final int TYPE_HEADER = 0;
    private static final int TYPE_CONTACT = 1;

    public interface Listener {
        void onContactClick(@NonNull String userId);
    }

    private final Listener listener;

    public ContactListAdapter(@NonNull Listener listener) {
        super(DIFF);
        this.listener = listener;
    }

    /** Convenience: expands contacts into letter-sectioned rows ordered by the displayed label. */
    public void submitContacts(@NonNull List<Contact> contacts) {
        submitContacts(contacts, null);
    }

    /**
     * Same as {@link #submitContacts(List)} plus a callback fired on the main
     * thread once the diff has been committed — the only point where
     * {@link #getCurrentList()} is guaranteed to reflect {@code contacts}.
     */
    public void submitContacts(
            @NonNull List<Contact> contacts, @Nullable Runnable commitCallback) {
        submitList(ContactSections.group(contacts), commitCallback);
    }

    /** Section letter governing {@code position}; null when out of range. */
    @Nullable
    public String letterForPosition(int position) {
        if (position < 0 || position >= getItemCount()) {
            return null;
        }
        for (int i = position; i >= 0; i--) {
            ContactSections.Row row = getItem(i);
            if (row instanceof ContactSections.Row.Header header) {
                return header.getLetter();
            }
        }
        return null;
    }

    public boolean isHeaderPosition(int position) {
        return position >= 0
                && position < getItemCount()
                && getItem(position) instanceof ContactSections.Row.Header;
    }

    private static final DiffUtil.ItemCallback<ContactSections.Row> DIFF =
            new DiffUtil.ItemCallback<ContactSections.Row>() {
        @Override
        public boolean areItemsTheSame(
                @NonNull ContactSections.Row oldItem, @NonNull ContactSections.Row newItem) {
            if (oldItem instanceof ContactSections.Row.Header oldHeader
                    && newItem instanceof ContactSections.Row.Header newHeader) {
                return oldHeader.getLetter().equals(newHeader.getLetter());
            }
            if (oldItem instanceof ContactSections.Row.Item oldRow
                    && newItem instanceof ContactSections.Row.Item newRow) {
                return oldRow.getContact().getUserId().equals(newRow.getContact().getUserId());
            }
            return false;
        }

        @Override
        public boolean areContentsTheSame(
                @NonNull ContactSections.Row oldItem, @NonNull ContactSections.Row newItem) {
            if (oldItem instanceof ContactSections.Row.Header oldHeader
                    && newItem instanceof ContactSections.Row.Header newHeader) {
                return oldHeader.equals(newHeader);
            }
            if (oldItem instanceof ContactSections.Row.Item oldRow
                    && newItem instanceof ContactSections.Row.Item newRow) {
                return oldRow.equals(newRow);
            }
            return false;
        }
    };

    @Override
    public int getItemViewType(int position) {
        return getItem(position) instanceof ContactSections.Row.Header ? TYPE_HEADER : TYPE_CONTACT;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        LayoutInflater inflater = LayoutInflater.from(parent.getContext());
        if (viewType == TYPE_HEADER) {
            return new HeaderHolder(inflater.inflate(R.layout.item_contact_section, parent, false));
        }
        return new Holder(inflater.inflate(R.layout.item_contact, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        ContactSections.Row row = getItem(position);
        if (holder instanceof HeaderHolder headerHolder) {
            headerHolder.letter.setText(((ContactSections.Row.Header) row).getLetter());
            return;
        }
        ((Holder) holder).bind((ContactSections.Row.Item) row, listener);
    }

    static final class HeaderHolder extends RecyclerView.ViewHolder {
        private final TextView letter;

        HeaderHolder(@NonNull View itemView) {
            super(itemView);
            letter = itemView.findViewById(R.id.sectionLetter);
            ViewCompat.setAccessibilityHeading(letter, true);
        }
    }

    static final class Holder extends RecyclerView.ViewHolder {
        private final AvatarView avatar;
        private final TextView name;
        private final TextView phone;
        private final View divider;

        Holder(@NonNull View itemView) {
            super(itemView);
            avatar = itemView.findViewById(R.id.avatar);
            name = itemView.findViewById(R.id.name);
            phone = itemView.findViewById(R.id.phone);
            divider = itemView.findViewById(R.id.rowDivider);
        }

        void bind(@NonNull ContactSections.Row.Item row, @NonNull Listener listener) {
            Contact contact = row.getContact();
            String label = contact.getPrimaryLabel();
            name.setText(label);
            float fontScale = itemView.getResources().getConfiguration().fontScale;
            boolean largeType = fontScale >= 1.3f;
            name.setMaxLines(largeType ? Integer.MAX_VALUE : 2);
            name.setEllipsize(largeType ? null : android.text.TextUtils.TruncateAt.END);
            if (phone != null) {
                phone.setMaxLines(largeType ? Integer.MAX_VALUE : 2);
                phone.setEllipsize(largeType ? null : android.text.TextUtils.TruncateAt.END);
                String subtitle = secondaryLine(contact);
                if (subtitle != null && !subtitle.isBlank()) {
                    phone.setText(subtitle);
                    phone.setVisibility(View.VISIBLE);
                } else {
                    phone.setVisibility(View.GONE);
                }
            }
            boolean single = row.isFirstInSection() && row.isLastInSection();
            itemView.setBackgroundResource(single
                    ? R.drawable.bg_grouped_list_band
                    : row.isFirstInSection()
                            ? R.drawable.bg_grouped_list_band_top
                            : row.isLastInSection()
                                    ? R.drawable.bg_grouped_list_band_bottom
                                    : R.drawable.bg_grouped_list_band_mid);
            divider.setVisibility(row.isLastInSection() ? View.GONE : View.VISIBLE);
            avatar.setName(label);
            avatar.setAvatarUrl(contact.getAvatarUrl());
            avatar.setOnlineStatus(null);
            // The row is one tap target: announce name and subtitle together and
            // silence the avatar, whose own label would duplicate the name.
            avatar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            String subtitle = phone.getVisibility() == View.VISIBLE
                    ? phone.getText().toString() : null;
            itemView.setContentDescription(itemView.getContext().getString(
                    subtitle == null || subtitle.isBlank()
                            ? R.string.cd_contact_row_name_only
                            : R.string.cd_contact_row,
                    label,
                    subtitle == null ? "" : subtitle));
            itemView.setOnClickListener(v -> listener.onContactClick(contact.getUserId()));
        }

        /**
         * Secondary line from data the model already carries and the detail
         * sheet already shows: the phone when present, else the verified email.
         * While an alias replaces the real name as the row title, the real name
         * leads the secondary line so the contact stays recognizable.
         */
        @Nullable
        private static String secondaryLine(@NonNull Contact contact) {
            String contactPhone = contact.getPhone();
            String detail = contactPhone != null && !contactPhone.isBlank()
                    ? contactPhone.trim() : PersonContactSubtitle.subtitle(contact);
            String alias = contact.getAliasName();
            String displayName = contact.getDisplayName().trim();
            boolean aliasShown = alias != null && !alias.isBlank()
                    && !alias.trim().equals(displayName);
            if (!aliasShown) {
                return detail;
            }
            return detail == null || detail.isBlank() ? displayName : displayName + " · " + detail;
        }
    }
}
