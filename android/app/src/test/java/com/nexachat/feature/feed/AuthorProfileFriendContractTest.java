package com.nexachat.feature.feed;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/**
 * Pins the F-2 minimum: the author sheet's Add Friend sends a real pairwise friend request
 * (not a unilateral contact add) and exposes honest pending/friends/error states.
 */
public final class AuthorProfileFriendContractTest {

    @Test public void addFriendRequestsFriendshipWhileAddContactIsASeparateExplicitAction()
            throws IOException {
        String source = read("src/main/java/com/nexachat/feature/feed/ui/AuthorProfileSheetFragment.java");
        int requestStart = source.indexOf("private void requestFriend()");
        int requestEnd = source.indexOf("private void applyFriendship(");
        assertTrue("requestFriend method must exist", requestStart >= 0 && requestEnd > requestStart);
        String requestBlock = source.substring(requestStart, requestEnd);
        assertTrue(requestBlock.contains("feedRepository.requestFriend(authorId)"));
        assertFalse("Add Friend must not add a contact unilaterally",
                requestBlock.contains("addContact"));
        assertFalse(source.contains("addContactByEmail"));
        assertFalse(source.contains("feed_author_add_contact_failed"));
        assertTrue("Add contact must be a separate explicit action",
                source.contains("contactsRepository.addContactByUserId(authorId)"));
        assertTrue(source.contains("binding.authorProfileAddContact.setOnClickListener"));
        String layout = read("src/main/res/layout/sheet_author_profile.xml");
        assertTrue(layout.contains("android:id=\"@+id/authorProfileAddContact\""));
        assertTrue(layout.contains("android:text=\"@string/action_add_contact\""));
    }

    @Test public void sheetReflectsServerFriendshipAndMapsFailures() throws IOException {
        String source = read("src/main/java/com/nexachat/feature/feed/ui/AuthorProfileSheetFragment.java");
        assertTrue("profile friendship must drive the button state",
                source.contains("profile.friendship()"));
        assertTrue(source.contains("FeedFriendRules.failureFor(error)"));
        assertTrue(source.contains("FeedFriendRules.buttonFor(state)"));
        assertTrue(source.contains("R.string.feed_author_request_sent"));
        assertTrue(source.contains("R.string.feed_author_request_respond"));
        assertTrue("incoming pending state must open Activity",
                source.contains("onAddFriendClicked"));
        assertTrue(source.contains("R.id.activityFragment"));
        assertTrue(source.contains(
                "buttonState == FeedFriendRules.ButtonState.RESPOND_IN_ACTIVITY"));
        String rules = read("src/main/java/com/nexachat/feature/feed/model/FeedFriendRules.java");
        assertTrue(rules.contains("OUTGOING_PENDING"));
        assertTrue(rules.contains("INCOMING_PENDING"));
        assertTrue(rules.contains("USER_NOT_FOUND"));
        assertTrue(rules.contains("VALIDATION_FAILED"));
    }

    @Test public void friendButtonStringsExistInBothLocales() throws IOException {
        String en = read("src/main/res/values/strings_feed.xml");
        String vi = read("src/main/res/values-vi/strings_feed.xml");
        for (String key : new String[] {
                "feed_author_add_friend",
                "feed_author_friends",
                "feed_author_request_sent",
                "feed_author_request_respond",
                "feed_author_friend_request_failed",
                "feed_author_friend_request_rate_limited",
                "feed_author_friend_request_unavailable"}) {
            assertTrue(key + " missing from values/strings_feed.xml",
                    en.contains("name=\"" + key + "\""));
            assertTrue(key + " missing from values-vi/strings_feed.xml",
                    vi.contains("name=\"" + key + "\""));
        }
    }

    private static String read(String relative) throws IOException {
        for (String prefix : new String[] {"", "android/app/", "app/"}) {
            Path path = Path.of(prefix + relative);
            if (Files.isRegularFile(path)) {
                return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
