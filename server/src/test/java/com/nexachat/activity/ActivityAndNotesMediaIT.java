package com.nexachat.activity;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.testutil.FeatureItSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ActivityAndNotesMediaIT extends FeatureItSupport {

    private static final byte[] PNG_BYTES = new byte[] {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x10, 0x00, 0x00, 0x00, 0x10,
            0x08, 0x06, 0x00, 0x00, 0x00
    };

    @BeforeEach
    void enableSocial() {
        enableSocialFeatures();
    }

    @Test
    void multiPhotoFeedPostAndActivityNotificationsFlow() throws Exception {
        Actor author = newUser("Author");
        Actor peer = newUser("Peer");

        UUID img1 = uploadFeedImage(author, "a.png");
        UUID img2 = uploadFeedImage(author, "b.png");
        UUID img3 = uploadFeedImage(author, "c.png");

        JsonNode created = json(postAs(author, "/api/v1/feed/posts", Map.of(
                "body", "Trip album",
                "clientPostId", UUID.randomUUID().toString(),
                "imageIds", List.of(img1.toString(), img2.toString(), img3.toString())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.images.length()").value(3)));

        String postId = created.get("id").asText();
        String thirdImageUrl = created.get("images").get(2).get("url").asText();
        getAs(peer, thirdImageUrl).andExpect(status().isOk());

        // Self reaction never generates an activity notification.
        putAs(author, "/api/v1/feed/posts/" + postId + "/reactions/\u2764\uFE0F")
                .andExpect(status().isOk());
        getAs(author, "/api/v1/activity/unread-count")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(0));

        // Peer reacts and comments -> 2 unread notifications for author.
        putAs(peer, "/api/v1/feed/posts/" + postId + "/reactions/\u2764\uFE0F")
                .andExpect(status().isOk());
        postAs(peer, "/api/v1/feed/posts/" + postId + "/comments", Map.of(
                "body", "Great photos!",
                "clientCommentId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated());

        JsonNode page = json(getAs(author, "/api/v1/activity").andExpect(status().isOk()));
        assertThat(page.get("unreadCount").asLong()).isEqualTo(2L);
        assertThat(page.get("items").size()).isEqualTo(2);

        postAs(author, "/api/v1/activity/read", Map.of())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(0));
    }

    @Test
    void notePhotoStoryHonorsCloseFriendsAudienceAndRemoval() throws Exception {
        Actor author = newUser("NoteAuthor");
        Actor closeFriend = newUser("CloseFriend");
        Actor outsiderFriend = newUser("RegularFriend");

        makeMutualContacts(author, closeFriend);
        makeMutualContacts(author, outsiderFriend);

        putAs(author, "/api/v1/notes/close-friends/" + closeFriend.id())
                .andExpect(status().isNoContent());

        putAs(author, "/api/v1/notes/me", Map.of(
                "text", "Coffee run",
                "audience", "CLOSE_FRIENDS"))
                .andExpect(status().isOk());

        JsonNode withImage = json(mockMvc.perform(multipart("/api/v1/notes/me/image")
                        .file(new MockMultipartFile("file", "story.png", "image/png", PNG_BYTES))
                        .header("Authorization", bearer(author)))
                .andExpect(status().isOk()));

        String imageUrl = withImage.get("imageUrl").asText();
        assertThat(imageUrl).contains("/api/v1/notes/");

        getAs(closeFriend, imageUrl).andExpect(status().isOk());
        getAs(outsiderFriend, imageUrl).andExpect(status().isNotFound());

        deleteAs(author, "/api/v1/notes/me/image")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.imageUrl").doesNotExist());
        getAs(closeFriend, imageUrl).andExpect(status().isNotFound());
    }

    @Test
    void socialNotificationsOptInPersistsInSettings() throws Exception {
        Actor user = newUser("SettingsUser");
        getAs(user, "/api/v1/users/me/settings")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.socialNotifications").value(false));

        patchAs(user, "/api/v1/users/me/settings", Map.of("socialNotifications", true))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.socialNotifications").value(true));
    }

    @Test
    void reactionToggleCoalescesAndRemovalClearsStaleActivity() throws Exception {
        Actor author = newUser("Activity Author");
        Actor peer = newUser("Activity Peer");
        JsonNode created = json(postAs(author, "/api/v1/feed/posts", Map.of(
                "body", "coalesce me", "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated()));
        String postId = created.get("id").asText();
        String reactionPath = "/api/v1/feed/posts/" + postId + "/reactions/";

        putAs(peer, reactionPath + "\u2764\uFE0F").andExpect(status().isOk());
        putAs(peer, reactionPath + "\uD83D\uDE02").andExpect(status().isOk());
        assertThat(countRows("""
                SELECT count(*) FROM activity_notifications
                WHERE kind = 'POST_REACTION' AND recipient_id = ? AND actor_id = ?
                """, author.id(), peer.id())).isEqualTo(1);
        assertThat(countRows("""
                SELECT count(*) FROM activity_notifications
                WHERE kind = 'POST_REACTION' AND snippet = ?
                """, "\uD83D\uDE02")).isEqualTo(1);

        deleteAs(peer, reactionPath + "\uD83D\uDE02").andExpect(status().isOk());
        assertThat(countRows("""
                SELECT count(*) FROM activity_notifications
                WHERE kind = 'POST_REACTION' AND recipient_id = ?
                """, author.id())).isZero();

        JsonNode comment = json(postAs(peer, "/api/v1/feed/posts/" + postId + "/comments", Map.of(
                "body", "stale snippet", "clientCommentId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated()));
        assertThat(countRows("""
                SELECT count(*) FROM activity_notifications
                WHERE kind = 'POST_COMMENT' AND secondary_id = ?
                """, UUID.fromString(comment.get("id").asText()))).isEqualTo(1);

        deleteAs(peer, "/api/v1/feed/comments/" + comment.get("id").asText())
                .andExpect(status().isNoContent());
        assertThat(countRows("""
                SELECT count(*) FROM activity_notifications
                WHERE kind = 'POST_COMMENT' AND recipient_id = ?
                """, author.id())).isZero();
    }

    @Test
    void hiddenPostActivityIsHiddenFromListAndUnreadCount() throws Exception {
        Actor author = newUser("Hidden Activity Author");
        Actor peer = newUser("Hidden Activity Peer");
        JsonNode created = json(postAs(author, "/api/v1/feed/posts", Map.of(
                "body", "hide me", "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated()));
        String postId = created.get("id").asText();
        putAs(peer, "/api/v1/feed/posts/" + postId + "/reactions/\uD83D\uDC4D")
                .andExpect(status().isOk());
        postAs(peer, "/api/v1/feed/posts/" + postId + "/comments", Map.of(
                "body", "hidden comment snippet", "clientCommentId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated());
        assertThat(countRows("""
                SELECT count(*) FROM activity_notifications WHERE recipient_id = ?
                """, author.id())).isEqualTo(2);

        jdbcTemplate.update("UPDATE public_posts SET hidden_at = now() WHERE id = ?",
                UUID.fromString(postId));

        JsonNode page = json(getAs(author, "/api/v1/activity").andExpect(status().isOk()));
        assertThat(page.get("items").size()).isZero();
        assertThat(page.get("unreadCount").asLong()).isZero();
    }

    private UUID uploadFeedImage(Actor owner, String name) throws Exception {
        MvcResult res = mockMvc.perform(multipart("/api/v1/feed/images")
                        .file(new MockMultipartFile("file", name, "image/png", PNG_BYTES))
                        .header("Authorization", bearer(owner)))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(json(res).get("imageId").asText());
    }

    private void makeMutualContacts(Actor a, Actor b) throws Exception {
        postAs(a, "/api/v1/contacts", Map.of("userId", b.id().toString())).andExpect(status().isCreated());
        postAs(b, "/api/v1/contacts", Map.of("userId", a.id().toString())).andExpect(status().isCreated());
    }
}
