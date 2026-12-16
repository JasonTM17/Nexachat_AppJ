package com.nexachat.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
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

        store.record("conv-1", 10L, "sender-a");
        assertEquals("sender-a", store.senderIdFor("conv-1", 10L));
        assertNull("a different sequence must not borrow the old sender",
                store.senderIdFor("conv-1", 11L));
        assertNull(store.senderIdFor("conv-2", 10L));

        // A stale refresh or event cannot rewind the identity.
        store.record("conv-1", 9L, "sender-old");
        assertEquals("sender-a", store.senderIdFor("conv-1", 10L));
        // A payload without a sender id never erases what we already know.
        store.record("conv-1", 10L, null);
        assertEquals("sender-a", store.senderIdFor("conv-1", 10L));

        InboxLastSenderStore recreated = new InboxLastSenderStore(backing.context());
        assertEquals("sender-a", recreated.senderIdFor("conv-1", 10L));
        recreated.record("conv-1", 11L, "sender-b");
        assertEquals("sender-b", recreated.senderIdFor("conv-1", 11L));
        assertNull(recreated.senderIdFor("conv-1", 10L));
    }

    @Test
    public void strippedContextFallsBackToMemoryOnly() {
        InboxLastSenderStore store = new InboxLastSenderStore(mock(Context.class));
        store.record("conv-1", 4L, "sender-a");
        assertEquals("sender-a", store.senderIdFor("conv-1", 4L));
        store.record(null, 5L, "sender-b");
        store.record("conv-2", 0L, "sender-b");
        store.record("conv-2", 5L, " ");
        assertNull(store.senderIdFor("conv-2", 5L));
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
            org.mockito.Mockito.doAnswer(invocation -> {
                removals.forEach(values::remove);
                values.putAll(writes);
                return null;
            }).when(editor).apply();
            return editor;
        }
    }
}
