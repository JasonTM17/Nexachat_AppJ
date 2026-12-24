package com.nexachat.data.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import android.content.Context;
import android.content.SharedPreferences;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
public final class InboxLastSenderStoreTest {

    @Test
    public void persistedSenderSurvivesRecreationAndSequenceGuardsStaleSnapshots() {
        InMemoryPreferences backing = new InMemoryPreferences();
        InboxLastSenderStore store = new InboxLastSenderStore(backing.context());

        store.recordLive("conv-1", 10L, "sender-a");
        assertEquals("sender-a", store.senderIdFor("conv-1", 10L));
        assertNull("a different sequence must not borrow the old sender",
                store.senderIdFor("conv-1", 11L));
        assertNull(store.senderIdFor("conv-2", 10L));

        // A stale live event cannot rewind the identity.
        store.recordLive("conv-1", 9L, "sender-old");
        assertEquals("sender-a", store.senderIdFor("conv-1", 10L));
        // A payload without a sender id never erases what we already know.
        store.recordLive("conv-1", 10L, null);
        assertEquals("sender-a", store.senderIdFor("conv-1", 10L));

        InboxLastSenderStore recreated = new InboxLastSenderStore(backing.context());
        assertEquals("sender-a", recreated.senderIdFor("conv-1", 10L));
        recreated.recordLive("conv-1", 11L, "sender-b");
        assertEquals("sender-b", recreated.senderIdFor("conv-1", 11L));
        assertNull(recreated.senderIdFor("conv-1", 10L));
    }

    @Test
    public void authoritativeSnapshotRewindsAfterDeleteAndLeavesNoStalePrefix() {
        InMemoryPreferences backing = new InMemoryPreferences();
        InboxLastSenderStore store = new InboxLastSenderStore(backing.context());

        // Newest message is seq 11 from B, recorded live.
        store.recordLive("conv-1", 11L, "sender-b");
        assertEquals("sender-b", store.senderIdFor("conv-1", 11L));

        // Message 11 was deleted/expired; the authoritative inbox pull ends at seq 10 from A.
        store.recordSnapshot("conv-1", 10L, "sender-a");
        assertEquals("authoritative row must resolve to A",
                "sender-a", store.senderIdFor("conv-1", 10L));
        assertNull("the deleted seq 11 must not keep a stale sender",
                store.senderIdFor("conv-1", 11L));
        assertNull("a row still showing seq 11 must not borrow A's identity",
                store.senderIdFor("conv-1", 11L));

        // The rewind is persisted and visible after store recreation.
        InboxLastSenderStore recreated = new InboxLastSenderStore(backing.context());
        assertEquals("sender-a", recreated.senderIdFor("conv-1", 10L));
        assertNull(recreated.senderIdFor("conv-1", 11L));

        // A later live event can still advance the sequence again.
        recreated.recordLive("conv-1", 12L, "sender-c");
        assertEquals("sender-c", recreated.senderIdFor("conv-1", 12L));
        assertNull(recreated.senderIdFor("conv-1", 10L));
    }

    @Test
    public void authoritativeSnapshotWithoutSenderClearsOnlyWhenSequenceMoves() {
        InMemoryPreferences backing = new InMemoryPreferences();
        InboxLastSenderStore store = new InboxLastSenderStore(backing.context());
        store.recordLive("conv-1", 6L, "sender-a");

        // Legacy payload with the same sequence keeps the identity already resolved.
        store.recordSnapshot("conv-1", 6L, null);
        assertEquals("sender-a", store.senderIdFor("conv-1", 6L));

        // A different sequence without a sender id cannot be validated, so it is dropped.
        store.recordSnapshot("conv-1", 7L, null);
        assertNull(store.senderIdFor("conv-1", 6L));
        assertNull(store.senderIdFor("conv-1", 7L));

        // An authoritative row with no last message drops the identity.
        store.recordLive("conv-2", 3L, "sender-b");
        store.recordSnapshot("conv-2", 0L, null);
        assertNull(store.senderIdFor("conv-2", 3L));
    }

    @Test
    public void clearWipesMemoryAndPersistedSidecarAcrossRecreation() {
        InMemoryPreferences backing = new InMemoryPreferences();
        InboxLastSenderStore store = new InboxLastSenderStore(backing.context());
        store.recordLive("conv-1", 10L, "sender-a");
        store.recordSnapshot("conv-2", 7L, "sender-b");
        assertTrue(backing.values.containsKey("sender.conv-1"));
        assertTrue(backing.values.containsKey("sender.conv-2"));

        store.clear();

        assertNull(store.senderIdFor("conv-1", 10L));
        assertNull(store.senderIdFor("conv-2", 7L));
        assertTrue("persisted sidecar must be wiped on logout/account deletion",
                backing.values.isEmpty());
        InboxLastSenderStore recreated = new InboxLastSenderStore(backing.context());
        assertNull(recreated.senderIdFor("conv-1", 10L));
        assertNull(recreated.senderIdFor("conv-2", 7L));
    }

    @Test
    public void clearBeforeFirstReadCannotResurrectPersistedEntries() {
        InMemoryPreferences backing = new InMemoryPreferences();
        backing.values.put("sender.conv-1", "10|sender-a");
        InboxLastSenderStore store = new InboxLastSenderStore(backing.context());

        store.clear();

        assertFalse("clearing an unloaded store must remove persisted entries",
                backing.values.containsKey("sender.conv-1"));
        assertNull(new InboxLastSenderStore(backing.context()).senderIdFor("conv-1", 10L));
    }

    @Test
    public void strippedContextFallsBackToMemoryOnly() {
        InboxLastSenderStore store = new InboxLastSenderStore(mock(Context.class));
        store.recordLive("conv-1", 4L, "sender-a");
        assertEquals("sender-a", store.senderIdFor("conv-1", 4L));
        store.recordLive(null, 5L, "sender-b");
        store.recordLive("conv-2", 0L, "sender-b");
        store.recordLive("conv-2", 5L, " ");
        assertNull(store.senderIdFor("conv-2", 5L));
        store.recordSnapshot("conv-3", 6L, "sender-c");
        store.clear();
        assertNull(store.senderIdFor("conv-3", 6L));
    }

    private static final class InMemoryPreferences {
        private final Map<String, Object> values = new HashMap<>();
        private final SharedPreferences preferences = mock(SharedPreferences.class);

        private InMemoryPreferences() {
            when(preferences.getAll()).thenAnswer(ignored -> new HashMap<>(values));
            when(preferences.edit()).thenAnswer(ignored -> editor());
        }

        private Context context() {
            Context context = mock(Context.class);
            when(context.getApplicationContext()).thenReturn(context);
            when(context.getSharedPreferences(InboxLastSenderStore.PREFS_NAME, Context.MODE_PRIVATE))
                    .thenReturn(preferences);
            return context;
        }

        private SharedPreferences.Editor editor() {
            SharedPreferences.Editor editor = mock(SharedPreferences.Editor.class);
            Map<String, Object> writes = new HashMap<>();
            Set<String> removals = new HashSet<>();
            when(editor.putString(anyString(), org.mockito.ArgumentMatchers.anyString()))
                    .thenAnswer(invocation -> {
                        String key = invocation.getArgument(0);
                        writes.put(key, invocation.getArgument(1));
                        removals.remove(key);
                        return editor;
                    });
            when(editor.remove(anyString())).thenAnswer(invocation -> {
                String key = invocation.getArgument(0);
                writes.remove(key);
                removals.add(key);
                return editor;
            });
            boolean[] clearRequested = {false};
            when(editor.clear()).thenAnswer(invocation -> {
                writes.clear();
                removals.clear();
                clearRequested[0] = true;
                return editor;
            });
            org.mockito.Mockito.doAnswer(invocation -> {
                if (clearRequested[0]) {
                    values.clear();
                }
                removals.forEach(values::remove);
                values.putAll(writes);
                return null;
            }).when(editor).apply();
            return editor;
        }
    }
}
