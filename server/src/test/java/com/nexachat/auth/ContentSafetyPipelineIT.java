package com.nexachat.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.admin.support.ContentSafetyScanQueue;
import com.nexachat.feed.service.FeedService;
import com.nexachat.feed.admin.service.AdminFeedService;
import com.nexachat.feed.dto.CreateCommentRequest;
import com.nexachat.feed.dto.CreatePostRequest;
import com.nexachat.feed.dto.EditCommentRequest;
import com.nexachat.feed.dto.EditPostRequest;
import com.nexachat.testutil.ItPhoneRanges;
import com.nexachat.testutil.TestWaits;
import com.nexachat.user.entity.User;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
/**
 * End-to-end public feed content safety pipeline: committed posts/comments
 * are scanned asynchronously into reference-only content_safety_signals,
 * ADMIN alert reads expose author names and bounded public snippets, deletion,
 * hiding and benign edits remove signals, and image-only posts never enqueue.
 */
public class ContentSafetyPipelineIT extends SecurityITBase {

    private static final String SCAM = "Chuyển khoản gấp để nhận thưởng";
    private static final String SCAM_COMMENT = "Chuyển khoản gấp nhận thưởng ngay";

    @Autowired
    private FeedService feedService;
    @Autowired
    private AdminFeedService adminFeedService;
    @Autowired
    private ContentSafetyScanQueue contentSafetyQueue;

    private Map<String, Object> awaitSignal(String sourceType, UUID sourceId) {
        awaitSignalCount(sourceType, sourceId, 1);
        return jdbcTemplate.queryForMap("""
                SELECT reference, category, user_id, created_at
                FROM content_safety_signals WHERE source_type = ? AND source_id = ?
                """, sourceType, sourceId);
    }

    private void awaitSignalCount(String sourceType, UUID sourceId, int expected) {
        TestWaits.until("content safety signals for " + sourceType + " " + sourceId + " == " + expected,
                () -> {
                    Integer count = jdbcTemplate.queryForObject("""
                            SELECT count(*) FROM content_safety_signals
                            WHERE source_type = ? AND source_id = ?
                            """, Integer.class, sourceType, sourceId);
                    return count != null && count == expected;
                });
    }

    @Test
    public void scamPostAndCommentCreateContentSignalsVisibleOnlyToAdmin() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered user = register(ItPhoneRanges.nextPhone(getClass()));
        Registered moderator = register(ItPhoneRanges.nextPhone(getClass()));
        Registered ordinary = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET display_name = 'Scam Poster' WHERE id = ?", user.userId());
        jdbcTemplate.update("UPDATE users SET role = 'MODERATOR' WHERE id = ?", moderator.userId());

        FeedService.Result post = feedService.create(user.userId(),
                new CreatePostRequest(SCAM, null, UUID.randomUUID()));
        assertThat(post.created()).isTrue();
        Map<String, Object> postSignal = awaitSignal("POST", post.post().id());
        assertThat(postSignal.get("category")).isEqualTo("SCAM_PHISHING");
        assertThat(postSignal.get("user_id")).isEqualTo(user.userId());
        assertThat(postSignal.get("reference")).isNotEqualTo(post.post().id());

        var alertPage = mockMvc.perform(get("/api/v1/admin/alerts")
                        .header("Authorization", "Bearer " + admin.accessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.safetySignals").isArray())
                .andExpect(jsonPath("$.safetySignals").isEmpty())
                .andReturn();
        JsonNode contentSignals = objectMapper
                .readTree(alertPage.getResponse().getContentAsString()).path("contentSignals");
        assertThat(contentSignals.size()).isEqualTo(1);
        JsonNode signal = contentSignals.get(0);
        assertThat(signal.size()).isEqualTo(8);
        assertThat(signal.path("reference").asText()).isEqualTo(postSignal.get("reference").toString());
        assertThat(signal.path("category").asText()).isEqualTo("SCAM_PHISHING");
        assertThat(signal.path("sourceType").asText()).isEqualTo("POST");
        assertThat(signal.path("sourceId").asText()).isEqualTo(post.post().id().toString());
        assertThat(signal.path("userId").asText()).isEqualTo(user.userId().toString());
        assertThat(signal.path("userName").asText()).isEqualTo("Scam Poster");
        assertThat(signal.path("snippet").asText()).isEqualTo(SCAM);
        assertThat(signal.path("createdAt").asText()).isNotBlank();

        // Comment scans are separate rows and appear in the same admin list.
        FeedService.CommentResult comment = feedService.createComment(user.userId(), post.post().id(),
                new CreateCommentRequest(SCAM_COMMENT, UUID.randomUUID()));
        Map<String, Object> commentSignal = awaitSignal("COMMENT", comment.comment().id());
        assertThat(commentSignal.get("category")).isEqualTo("SCAM_PHISHING");

        JsonNode both = objectMapper.readTree(mockMvc.perform(get("/api/v1/admin/alerts")
                        .header("Authorization", "Bearer " + admin.accessToken()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).path("contentSignals");
        assertThat(both.size()).isEqualTo(2);
        UUID commentRef = (UUID) commentSignal.get("reference");
        JsonNode commentNode = null;
        for (JsonNode item : both) {
            if (item.path("reference").asText().equals(commentRef.toString())) {
                commentNode = item;
            }
        }
        assertThat(commentNode).isNotNull();
        assertThat(commentNode.path("sourceType").asText()).isEqualTo("COMMENT");
        assertThat(commentNode.path("sourceId").asText()).isEqualTo(comment.comment().id().toString());
        assertThat(commentNode.path("snippet").asText()).isEqualTo(SCAM_COMMENT);

        // MODERATOR reads alerts but receives no content signals; ordinary users are refused.
        mockMvc.perform(get("/api/v1/admin/alerts")
                        .header("Authorization", "Bearer " + moderator.accessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contentSignals").isEmpty())
                .andExpect(jsonPath("$.safetySignals").isEmpty());
        mockMvc.perform(get("/api/v1/admin/alerts")
                        .header("Authorization", "Bearer " + ordinary.accessToken()))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/admin/alerts"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    public void deleteHideAndBenignEditRemoveSignals() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered deleter = register(ItPhoneRanges.nextPhone(getClass()));
        Registered editor = register(ItPhoneRanges.nextPhone(getClass()));
        Registered hider = register(ItPhoneRanges.nextPhone(getClass()));
        Registered commenter = register(ItPhoneRanges.nextPhone(getClass()));
        Registered imagePoster = register(ItPhoneRanges.nextPhone(getClass()));
        Registered host = register(ItPhoneRanges.nextPhone(getClass()));

        // Author deletion removes the post signal and excludes it from the alert list.
        FeedService.Result deletedPost = feedService.create(deleter.userId(),
                new CreatePostRequest(SCAM, null, UUID.randomUUID()));
        awaitSignal("POST", deletedPost.post().id());
        feedService.deletePost(deleter.userId(), deletedPost.post().id());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM content_safety_signals WHERE source_type='POST' AND source_id=?",
                Integer.class, deletedPost.post().id())).isZero();

        // Editing to benign text clears the signal after the queued rescan.
        FeedService.Result editedPost = feedService.create(editor.userId(),
                new CreatePostRequest(SCAM, null, UUID.randomUUID()));
        awaitSignal("POST", editedPost.post().id());
        feedService.editPost(editor.userId(), editedPost.post().id(),
                new EditPostRequest("quiet benign update"));
        awaitSignalCount("POST", editedPost.post().id(), 0);

        // Staff hiding removes the post signal immediately.
        FeedService.Result hiddenPost = feedService.create(hider.userId(),
                new CreatePostRequest(SCAM, null, UUID.randomUUID()));
        awaitSignal("POST", hiddenPost.post().id());
        adminFeedService.hidePost(admin.userId(), User.Role.ADMIN, hiddenPost.post().id(),
                "content safety hide probe", "127.0.0.1");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM content_safety_signals WHERE source_type='POST' AND source_id=?",
                Integer.class, hiddenPost.post().id())).isZero();

        FeedService.Result benignHost = feedService.create(host.userId(),
                new CreatePostRequest("hello benign world", null, UUID.randomUUID()));

        // Comment hide removes the comment signal.
        FeedService.CommentResult hiddenComment = feedService.createComment(commenter.userId(),
                benignHost.post().id(), new CreateCommentRequest(SCAM_COMMENT, UUID.randomUUID()));
        awaitSignal("COMMENT", hiddenComment.comment().id());
        adminFeedService.hideComment(admin.userId(), User.Role.ADMIN, hiddenComment.comment().id(),
                "comment hide probe", "127.0.0.1");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM content_safety_signals WHERE source_type='COMMENT' AND source_id=?",
                Integer.class, hiddenComment.comment().id())).isZero();

        // Comment delete removes the comment signal.
        FeedService.CommentResult deletedComment = feedService.createComment(commenter.userId(),
                benignHost.post().id(), new CreateCommentRequest(SCAM_COMMENT, UUID.randomUUID()));
        awaitSignal("COMMENT", deletedComment.comment().id());
        feedService.deleteComment(commenter.userId(), deletedComment.comment().id());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM content_safety_signals WHERE source_type='COMMENT' AND source_id=?",
                Integer.class, deletedComment.comment().id())).isZero();

        // Comment edit to benign text clears the signal after rescan.
        FeedService.CommentResult editedComment = feedService.createComment(commenter.userId(),
                benignHost.post().id(), new CreateCommentRequest(SCAM_COMMENT, UUID.randomUUID()));
        awaitSignal("COMMENT", editedComment.comment().id());
        feedService.editComment(commenter.userId(), editedComment.comment().id(),
                new EditCommentRequest("benign comment update"));
        awaitSignalCount("COMMENT", editedComment.comment().id(), 0);

        // Image-only post has no text and never produces a signal.
        UUID imageId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO public_images (id, owner_id, storage_key, mime_type, size_bytes, width, height)
                VALUES (?, ?, ?, 'image/png', 10, 10, 10)
                """, imageId, imagePoster.userId(), "feed/probe-" + imageId + ".png");
        FeedService.Result imageOnly = feedService.create(imagePoster.userId(),
                new CreatePostRequest(null, imageId, UUID.randomUUID()));
        assertThat(imageOnly.created()).isTrue();
        contentSafetyQueue.drain();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM content_safety_signals WHERE source_type='POST' AND source_id=?",
                Integer.class, imageOnly.post().id())).isZero();

        // Even if a row survives a race for a hidden/deleted source, reads exclude it.
        jdbcTemplate.update("""
                INSERT INTO content_safety_signals (reference, source_type, source_id, user_id, category)
                VALUES (?, 'POST', ?, ?, 'SCAM_PHISHING')
                """, UUID.randomUUID(), hiddenPost.post().id(), hider.userId());
        jdbcTemplate.update("""
                INSERT INTO content_safety_signals (reference, source_type, source_id, user_id, category)
                VALUES (?, 'POST', ?, ?, 'SCAM_PHISHING')
                """, UUID.randomUUID(), deletedPost.post().id(), deleter.userId());

        // No lingering active signals are visible on the admin alert page.
        JsonNode page = objectMapper.readTree(mockMvc.perform(get("/api/v1/admin/alerts")
                        .header("Authorization", "Bearer " + admin.accessToken()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).path("contentSignals");
        for (JsonNode item : page) {
            assertThat(item.path("sourceId").asText())
                    .isNotIn(deletedPost.post().id().toString(),
                            editedPost.post().id().toString(),
                            hiddenPost.post().id().toString(),
                            hiddenComment.comment().id().toString(),
                            deletedComment.comment().id().toString(),
                            editedComment.comment().id().toString());
        }
    }
}
