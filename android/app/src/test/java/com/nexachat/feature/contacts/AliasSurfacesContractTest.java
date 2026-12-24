package com.nexachat.feature.contacts;

import static org.junit.Assert.assertTrue;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

/**
 * Pins the cross-surface alias contract: the owner's private alias can be set
 * from the People/profile sheet and is rendered in Inbox, Chat, People and the
 * profile sheet, not only in the Contacts adapter.
 */
public final class AliasSurfacesContractTest {

    @Test public void profileSheetOffersAliasEditorForContacts() throws IOException {
        String sheet = read("src/main/java/com/nexachat/feature/feed/ui/AuthorProfileSheetFragment.java");
        assertTrue(sheet.contains("binding.authorProfileAlias.setOnClickListener"));
        assertTrue(sheet.contains("ContactAliasDialog.show("));
        assertTrue(sheet.contains("R.string.contact_alias_set"));
        assertTrue(sheet.contains("R.string.contact_alias_edit"));
        assertTrue(sheet.contains("R.string.contact_alias_saved"));
        String layout = read("src/main/res/layout/sheet_author_profile.xml");
        assertTrue(layout.contains("android:id=\"@+id/authorProfileAlias\""));
        assertTrue(layout.contains("android:id=\"@+id/authorProfileRealName\""));
        String dialog = read("src/main/java/com/nexachat/feature/contacts/ui/ContactAliasDialog.java");
        assertTrue(dialog.contains("contactsRepository.setAlias(userId, requested)"));
        assertTrue(dialog.contains("R.string.contact_alias_saving"));
    }

    @Test public void peopleRowsUseAliasAndSearchRealNameToo() throws IOException {
        String adapter = read("src/main/java/com/nexachat/feature/people/adapter/PeopleAdapter.java");
        assertTrue(adapter.contains("person.label()"));
        String viewModel = read("src/main/java/com/nexachat/feature/people/viewmodel/PeopleViewModel.java");
        assertTrue(viewModel.contains("withAliases(rawFriends)"));
        assertTrue(viewModel.contains("ContactDirectory.from(optional.get())"));
        assertTrue(viewModel.contains("PeopleSearch.matches(person.label(), query)"));
        assertTrue(viewModel.contains("PeopleSearch.matches(person.displayName(), query)"));
        String person = read("src/main/java/com/nexachat/feature/people/repository/FriendsRepository.java");
        assertTrue(person.contains("public Person withAlias("));
        assertTrue(person.contains("public String label()"));
    }

    @Test public void inboxResolvesAliasForDirectTitlesAndGroupSenders() throws IOException {
        String fragment = read("src/main/java/com/nexachat/feature/inbox/ui/InboxFragment.java");
        assertTrue(fragment.contains("ContactDirectoryViewModel"));
        assertTrue(fragment.contains("adapter.setContactDirectory(contactDirectory)"));
        String adapter = read("src/main/java/com/nexachat/feature/inbox/adapter/ConversationListAdapter.java");
        assertTrue(adapter.contains("ContactDirectory contactDirectory"));
        assertTrue(adapter.contains("public void setContactDirectory("));
        String helper = read("src/main/java/com/nexachat/feature/inbox/adapter/ConversationPreviewHelper.java");
        assertTrue(helper.contains("directory.labelFor(conversation.getOtherUserId()"));
        assertTrue(helper.contains("directory.labelFor(conversation.getLastMessageSenderId(), sender)"));
        String rail = read("src/main/java/com/nexachat/feature/inbox/ui/ActiveNowStripBinder.java");
        assertTrue(rail.contains("ContactDirectory directory"));
    }

    @Test public void chatResolvesAliasInHeaderMessagesQuotesAndTyping() throws IOException {
        String fragment = read("src/main/java/com/nexachat/feature/chat/ui/ChatFragment.java");
        assertTrue(fragment.contains("ContactDirectoryViewModel"));
        assertTrue(fragment.contains("adapter.setContactDirectory(contactDirectory)"));
        assertTrue(fragment.contains("displayedPeerName()"));
        assertTrue(fragment.contains("viewModel.typingNames(contactDirectory)"));
        String adapter = read("src/main/java/com/nexachat/feature/chat/adapter/MessageListAdapter.java");
        assertTrue(adapter.contains("public void setContactDirectory("));
        String binder = read("src/main/java/com/nexachat/feature/chat/adapter/MessageBubbleBinder.java");
        assertTrue(binder.contains("senderLabel(message.getSenderId()"));
        assertTrue(binder.contains("contactDirectory.labelFor(original.getSenderId(), sender)"));
    }

    @Test public void aliasStringsExistInBothLocales() throws IOException {
        String en = read("src/main/res/values/strings.xml");
        String vi = read("src/main/res/values-vi/strings.xml");
        for (String key : new String[] {"contact_alias_set", "contact_alias_edit",
                "contact_alias_label", "contact_alias_helper", "contact_alias_saved",
                "contact_alias_saving"}) {
            assertTrue("Missing EN " + key, en.contains("name=\"" + key + "\""));
            assertTrue("Missing VI " + key, vi.contains("name=\"" + key + "\""));
        }
    }

    private static String read(String relative) throws IOException {
        for (String prefix : new String[] {"", "android/app/", "app/"}) {
            Path path = Path.of(prefix + relative);
            if (Files.isRegularFile(path)) {
                return Files.readString(path, StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
