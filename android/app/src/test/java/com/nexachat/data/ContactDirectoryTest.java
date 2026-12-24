package com.nexachat.data;


import com.nexachat.data.support.Contact;
import com.nexachat.data.support.ContactDirectory;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import java.util.List;
import org.junit.Test;

public final class ContactDirectoryTest {

    private static Contact contact(String id, String name, String alias) {
        return new Contact(id, null, name, alias, null, null);
    }

    @Test
    public void aliasWinsOverFallbackAndRealProfileName() {
        ContactDirectory directory = ContactDirectory.from(List.of(
                contact("u-1", "Ngọc An", "Bé Na"),
                contact("u-2", "Minh", "  ")));
        assertEquals("Bé Na", directory.aliasOf("u-1"));
        assertEquals("Bé Na", directory.labelFor("u-1", "Ngọc An"));
        assertEquals("Minh", directory.labelFor("u-2", "Minh"));
        assertFalse(directory.hasAlias("u-2"));
        assertNull(directory.aliasOf("missing"));
    }

    @Test
    public void emptyOrBlankAliasFallsBackToRuntimeNameThenStoredProfileName() {
        ContactDirectory directory = ContactDirectory.from(List.of(
                contact("u-1", "Ngọc An", null),
                contact("u-2", "Minh", " ")));
        assertEquals("Tên khác", directory.labelFor("u-1", "Tên khác"));
        assertEquals("Ngọc An", directory.labelFor("u-1", null));
        assertEquals("Minh", directory.labelFor("u-2", ""));
        assertEquals("", directory.labelFor(null, null));
    }

    @Test
    public void directoryEqualityTracksAliasChanges() {
        ContactDirectory before = ContactDirectory.from(List.of(contact("u-1", "An", null)));
        ContactDirectory same = ContactDirectory.from(List.of(contact("u-1", "An", "")));
        ContactDirectory after = ContactDirectory.from(List.of(contact("u-1", "An", "Na")));
        assertEquals(before, same);
        assertTrue(before.equals(same));
        assertFalse(before.equals(after));
    }
}
