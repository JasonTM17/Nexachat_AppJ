package com.nexachat.feature.people.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import com.nexachat.R;
/** Web-parity friends overview tabs in display order. */
public enum PeopleTab {
    SUGGESTIONS("suggestions", R.string.people_tab_suggestions),
    INCOMING("incoming", R.string.people_tab_incoming),
    OUTGOING("outgoing", R.string.people_tab_outgoing),
    FRIENDS("friends", R.string.people_tab_friends);

    private final String key;
    private final int labelRes;

    PeopleTab(String key, @StringRes int labelRes) {
        this.key = key;
        this.labelRes = labelRes;
    }

    @NonNull
    public String key() {
        return key;
    }

    @StringRes
    public int labelRes() {
        return labelRes;
    }

    @NonNull
    public static PeopleTab fromKey(@Nullable String key) {
        if (key != null) {
            for (PeopleTab tab : values()) {
                if (tab.key.equals(key)) {
                    return tab;
                }
            }
        }
        return SUGGESTIONS;
    }
}
