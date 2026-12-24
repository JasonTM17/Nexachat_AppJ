package com.nexachat.feature.group.viewmodel;

import androidx.annotation.Nullable;
import androidx.lifecycle.MutableLiveData;
import com.nexachat.data.support.Contact;
import com.nexachat.data.support.GroupMember;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
/** Small pure helpers shared by the Java group ViewModels. */
public final class GroupDetailViewModelSupport {

    public static final long GROUP_PUSH_REFRESH_DEBOUNCE_MS = 200L;

    private GroupDetailViewModelSupport() { }

    public static boolean isAdmin(List<GroupMember> members, @Nullable String myUserId) {
        if (myUserId == null) {
            return false;
        }
        for (GroupMember member : members) {
            if (myUserId.equals(member.getUserId()) && member.isAdmin()) {
                return true;
            }
        }
        return false;
    }

    public static String titleOrCurrent(@Nullable String fetchedTitle, String currentTitle) {
        return fetchedTitle == null || fetchedTitle.isBlank() ? currentTitle : fetchedTitle;
    }

    /** A timed mute expires lazily; reads combine the flag with the clock, like the inbox. */
    public static boolean isMutedAt(boolean muted, @Nullable Long mutedUntilEpochMs, long nowEpochMs) {
        return muted && (mutedUntilEpochMs == null || mutedUntilEpochMs > nowEpochMs);
    }

    public static List<Contact> addableContacts(List<Contact> contacts, List<GroupMember> members) {
        Set<String> existingIds = new HashSet<>();
        for (GroupMember member : members) {
            existingIds.add(member.getUserId());
        }
        List<Contact> addable = new ArrayList<>();
        for (Contact contact : contacts) {
            if (!existingIds.contains(contact.getUserId())) {
                addable.add(contact);
            }
        }
        return List.copyOf(addable);
    }
}
