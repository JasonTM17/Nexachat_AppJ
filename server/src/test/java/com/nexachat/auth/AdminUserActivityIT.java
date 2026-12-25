package com.nexachat.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.feed.service.FeedService;
import com.nexachat.feed.dto.CreateCommentRequest;
import com.nexachat.feed.dto.CreatePostRequest;
import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
/**
 * ADMIN-only user activity history: unified timeline across public feed,
 * message metadata (including encrypted rows without body), friend requests,
 * reports and reference-only safety signals, with purpose validation,
 * pagination/filtering, audit rows, no-store caching and per-actor rate limit.
 * Also covers the comment reaction emoji whitelist removal on the real path.
 */
public class AdminUserActivityIT extends SecurityITBase {

    private static final String SCAM = "Chuyển khoản gấp để nhận thưởng";

    @Autowired
    private FeedService feedService;

    private String activityPath(UUID userId) {
        return "/api/v1/admin/users/" + userId + "/activity";
    }

    @Test
    public void activityEndpointEnforcesAdminRoleAuditPaginationAndShapes() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered moderator = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET role = 'MODERATOR' WHERE id = ?", moderator.userId());
        Registered target = register(ItPhoneRanges.nextPhone(getClass()));
        Registered peer1 = register(ItPhoneRanges.nextPhone(getClass()));
        Registered peer2 = register(ItPhoneRanges.nextPhone(getClass()));
        Registered peer3 = register(ItPhoneRanges.nextPhone(getClass()));
        Registered deletedPeer = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET display_name = 'Peer One' WHERE id = ?", peer1.userId());
        jdbcTemplate.update("UPDATE users SET display_name = 'Peer Two' WHERE id = ?", peer2.userId());
        jdbcTemplate.update("UPDATE users SET display_name = 'Peer Three' WHERE id = ?", peer3.userId());
        jdbcTemplate.update("UPDATE users SET display_name = 'Gone Peer' WHERE id = ?", deletedPeer.userId());
        UUID targetId = target.userId();

        Instant base = Instant.now().minus(Duration.ofMinutes(30)).truncatedTo(ChronoUnit.MICROS);
        UUID imageId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO public_images (id, owner_id, storage_key, mime_type, size_bytes, width, height)
                VALUES (?, ?, ?, 'image/png', 10, 10, 10)
                """, imageId, targetId, "feed/activity-" + imageId + ".png");
        UUID visiblePost = insertPost(targetId, "  venmo   scam\n  " + "x".repeat(200),
                base.plusSeconds(1), null, null, imageId, "FRIENDS", 2);
        UUID hiddenPost = insertPost(targetId, "hidden post text", base.plusSeconds(2),
                null, base.plusSeconds(2), null, "EVERYONE", 0);
        UUID deletedPost = insertPost(targetId, "deleted post text", base.plusSeconds(3),
                base.plusSeconds(3), null, null, "EVERYONE", 0);

        UUID visibleComment = insertComment(visiblePost, targetId, "  hello   comment\nworld  ",
                base.plusSeconds(4), null, null);
        UUID hiddenComment = insertComment(visiblePost, targetId, "hidden comment",
                base.plusSeconds(5), null, base.plusSeconds(5));
        UUID deletedComment = insertComment(visiblePost, targetId, "deleted comment",
                base.plusSeconds(6), base.plusSeconds(6), null);

        UUID conversation = jdbcTemplate.queryForObject("""
                INSERT INTO conversations (type, created_by, direct_key)
                VALUES ('DIRECT', ?, ?) RETURNING id
                """, UUID.class, targetId, "activity-" + UUID.randomUUID());
        UUID availableMessage = insertMessage(conversation, targetId, "TEXT",
                "TOP SECRET PLAINTEXT BODY", base.plusSeconds(7), null, null, null, null, false);
        UUID encryptedMessage = insertMessage(conversation, targetId, "TEXT",
                "CIPHERTEXT_SECRET", base.plusSeconds(8), null, "E2EE_V1", null, null, false);
        UUID protectedMessage = insertMessage(conversation, targetId, "IMAGE",
                null, base.plusSeconds(9), null, null, null, null, false);
        UUID expiredMessage = insertMessage(conversation, targetId, "TEXT",
                "expired text", base.plusSeconds(10), null, null, base.minusSeconds(60), null, false);
        UUID removedMessage = insertMessage(conversation, targetId, "TEXT",
                "removed text", base.plusSeconds(11), null, null, null, base.plusSeconds(11), false);
        UUID systemMessage = insertMessage(conversation, targetId, "SYSTEM",
                "system event", base.plusSeconds(12), null, null, null, null, false);
        UUID editedMessage = insertMessage(conversation, targetId, "TEXT",
                "edited plaintext body", base.plusSeconds(21), base.plusSeconds(21),
                null, null, null, false);

        insertFriendRequest(targetId, peer1.userId(), base.plusSeconds(13), null);
        insertFriendRequest(peer2.userId(), targetId, base.plusSeconds(14), base.plusSeconds(14));
        addReciprocalContacts(targetId, peer2.userId());
        insertFriendRequest(peer3.userId(), targetId, base.plusSeconds(15), base.plusSeconds(15));
        insertFriendRequest(deletedPeer.userId(), targetId, base.plusSeconds(16), null);
        jdbcTemplate.update("UPDATE users SET deleted_at = now() WHERE id = ?", deletedPeer.userId());

        UUID filedReport = insertReport(targetId, "POST", visiblePost, "SPAM",
                "  spammy   report  ", "OPEN", base.plusSeconds(17));
        UUID againstReport = insertReport(peer1.userId(), "USER", targetId, "HARASSMENT",
                null, "REVIEWED", base.plusSeconds(18));

        UUID messageSignalActive = UUID.randomUUID();
        UUID messageSignalStale = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO safety_signals (message_id, reference, category, edited_at, created_at)
                VALUES (?, ?, 'SCAM_PHISHING', NULL, ?)
                """, availableMessage, messageSignalActive, ts(base.plusSeconds(19)));
        jdbcTemplate.update("""
                INSERT INTO safety_signals (message_id, reference, category, edited_at, created_at)
                VALUES (?, ?, 'CUSTOM', NULL, ?)
                """, editedMessage, messageSignalStale, ts(base.plusSeconds(20)));

        UUID contentSignalActive = UUID.randomUUID();
        UUID contentSignalComment = UUID.randomUUID();
        UUID contentSignalHidden = UUID.randomUUID();
        UUID contentSignalDeleted = UUID.randomUUID();
        UUID contentSignalOrphan = UUID.randomUUID();
        insertContentSignal(contentSignalActive, "POST", visiblePost, targetId, "SCAM_PHISHING",
                base.plusSeconds(22));
        insertContentSignal(contentSignalComment, "COMMENT", visibleComment, targetId,
                "SCAM_PHISHING", base.plusSeconds(23));
        insertContentSignal(contentSignalHidden, "POST", hiddenPost, targetId, "CUSTOM",
                base.plusSeconds(24));
        insertContentSignal(contentSignalDeleted, "POST", deletedPost, targetId, "THREAT_VIOLENCE",
                base.plusSeconds(25));
        insertContentSignal(contentSignalOrphan, "POST", UUID.randomUUID(), targetId, "CUSTOM",
                base.plusSeconds(26));

        String path = activityPath(targetId);
        // --- authorization and validation failures are not audited ---
        mockMvc.perform(get(path).param("purpose", "FRAUD"))
                .andExpect(status().isUnauthorized());
        getWithAuth(path + "?purpose=FRAUD", moderator.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        getWithAuth(path + "?purpose=FRAUD", peer1.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        getWithAuth(path, admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        getWithAuth(path + "?purpose=OTHER", admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        getWithAuth(path + "?purpose=FRAUD&kind=BAD", admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        getWithAuth(activityPath(UUID.randomUUID()) + "?purpose=FRAUD", admin.accessToken())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("USER_NOT_FOUND"));
        assertThat(auditCount(admin.userId(), targetId)).isZero();

        // --- unified page: newest first, all seven kinds, exact shapes ---
        var result = getWithAuth(path + "?purpose=FRAUD&size=50", admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn();
        String body = result.getResponse().getContentAsString();
        JsonNode page = objectMapper.readTree(body);
        assertThat(page.size()).isEqualTo(4);
        assertThat(page.path("page").asInt()).isZero();
        assertThat(page.path("size").asInt()).isEqualTo(50);
        assertThat(page.path("total").asLong()).isEqualTo(25);
        JsonNode items = page.path("items");
        assertThat(items.size()).isEqualTo(25);
        assertThat(body)
                .doesNotContain("TOP SECRET PLAINTEXT BODY")
                .doesNotContain("CIPHERTEXT_SECRET")
                .doesNotContain("edited plaintext body")
                .doesNotContain("expired text")
                .doesNotContain("removed text")
                .doesNotContain("system event");

        // Global newest-first order with kind/id tie-breaks.
        String previousCreated = null;
        String previousKey = null;
        for (JsonNode item : items) {
            assertThat(item.size()).isEqualTo(6);
            assertThat(item.has("id")).isTrue();
            assertThat(item.has("kind")).isTrue();
            assertThat(item.has("createdAt")).isTrue();
            assertThat(item.has("state")).isTrue();
            assertThat(item.has("text")).isTrue();
            assertThat(item.has("meta")).isTrue();
            String created = item.path("createdAt").asText();
            String key = item.path("kind").asText() + "/" + item.path("id").asText();
            if (previousCreated != null) {
                int cmp = Instant.parse(previousCreated).compareTo(Instant.parse(created));
                assertThat(cmp).as("newest-first ordering").isGreaterThanOrEqualTo(0);
                if (cmp == 0) {
                    assertThat(previousKey.compareTo(key)).isLessThanOrEqualTo(0);
                }
            }
            previousCreated = created;
            previousKey = key;
        }
        assertThat(items.get(0).path("id").asText()).isEqualTo(contentSignalOrphan.toString());

        JsonNode post = find(items, "POST", visiblePost);
        assertThat(post.path("state").asText()).isEqualTo("VISIBLE");
        assertThat(post.path("text").asText()).hasSize(140).startsWith("venmo scam ");
        assertThat(post.path("meta").path("postId").asText()).isEqualTo(visiblePost.toString());
        assertThat(post.path("meta").path("audience").asText()).isEqualTo("FRIENDS");
        assertThat(post.path("meta").path("commentCount").asInt()).isEqualTo(2);
        assertThat(post.path("meta").path("hasImage").asBoolean()).isTrue();
        assertThat(find(items, "POST", hiddenPost).path("state").asText()).isEqualTo("HIDDEN");
        assertThat(find(items, "POST", deletedPost).path("state").asText()).isEqualTo("DELETED");

        JsonNode comment = find(items, "COMMENT", visibleComment);
        assertThat(comment.path("state").asText()).isEqualTo("VISIBLE");
        assertThat(comment.path("text").asText()).isEqualTo("hello comment world");
        assertThat(comment.path("meta").path("commentId").asText()).isEqualTo(visibleComment.toString());
        assertThat(comment.path("meta").path("postId").asText()).isEqualTo(visiblePost.toString());
        assertThat(find(items, "COMMENT", hiddenComment).path("state").asText()).isEqualTo("HIDDEN");
        assertThat(find(items, "COMMENT", deletedComment).path("state").asText()).isEqualTo("DELETED");

        JsonNode available = find(items, "MESSAGE", availableMessage);
        assertThat(available.path("state").asText()).isEqualTo("AVAILABLE");
        assertThat(available.path("text").isNull()).isTrue();
        assertThat(available.path("meta").size()).isEqualTo(6);
        assertThat(available.path("meta").path("messageId").asText()).isEqualTo(availableMessage.toString());
        assertThat(available.path("meta").path("conversationId").asText()).isEqualTo(conversation.toString());
        assertThat(available.path("meta").path("conversationType").asText()).isEqualTo("DIRECT");
        assertThat(available.path("meta").path("type").asText()).isEqualTo("TEXT");
        assertThat(available.path("meta").path("seq").isNumber()).isTrue();
        assertThat(available.path("meta").path("editedAt").isNull()).isTrue();
        JsonNode edited = find(items, "MESSAGE", editedMessage);
        assertThat(edited.path("state").asText()).isEqualTo("AVAILABLE");
        assertThat(edited.path("text").isNull()).isTrue();
        assertThat(Instant.parse(edited.path("meta").path("editedAt").asText()))
                .isEqualTo(base.plusSeconds(21));
        JsonNode encrypted = find(items, "MESSAGE", encryptedMessage);
        assertThat(encrypted.path("state").asText()).isEqualTo("ENCRYPTED");
        assertThat(encrypted.path("text").isNull()).isTrue();
        assertThat(find(items, "MESSAGE", protectedMessage).path("state").asText()).isEqualTo("PROTECTED");
        assertThat(find(items, "MESSAGE", expiredMessage).path("state").asText()).isEqualTo("EXPIRED");
        assertThat(find(items, "MESSAGE", removedMessage).path("state").asText()).isEqualTo("REMOVED");
        assertThat(find(items, "MESSAGE", systemMessage)).isNull();

        JsonNode pending = find(items, "FRIEND_REQUEST", peer1.userId());
        assertThat(pending.path("state").asText()).isEqualTo("PENDING");
        assertThat(pending.path("text").isNull()).isTrue();
        assertThat(pending.path("meta").path("peerId").asText()).isEqualTo(peer1.userId().toString());
        assertThat(pending.path("meta").path("peerName").asText()).isEqualTo("Peer One");
        assertThat(pending.path("meta").path("direction").asText()).isEqualTo("SENT");
        assertThat(pending.path("meta").path("status").asText()).isEqualTo("PENDING");
        JsonNode accepted = find(items, "FRIEND_REQUEST", peer2.userId());
        assertThat(accepted.path("state").asText()).isEqualTo("ACCEPTED");
        assertThat(accepted.path("meta").path("direction").asText()).isEqualTo("RECEIVED");
        assertThat(accepted.path("meta").path("peerName").asText()).isEqualTo("Peer Two");
        assertThat(find(items, "FRIEND_REQUEST", peer3.userId()).path("state").asText()).isEqualTo("CLOSED");
        JsonNode gone = find(items, "FRIEND_REQUEST", deletedPeer.userId());
        assertThat(gone.path("state").asText()).isEqualTo("PENDING");
        assertThat(gone.path("meta").path("peerName").asText()).isEqualTo("Deleted account");

        JsonNode filed = find(items, "REPORT", filedReport);
        assertThat(filed.path("state").asText()).isEqualTo("OPEN");
        assertThat(filed.path("text").asText()).isEqualTo("spammy report");
        assertThat(filed.path("meta").path("reportId").asText()).isEqualTo(filedReport.toString());
        assertThat(filed.path("meta").path("targetType").asText()).isEqualTo("POST");
        assertThat(filed.path("meta").path("targetId").asText()).isEqualTo(visiblePost.toString());
        assertThat(filed.path("meta").path("reason").asText()).isEqualTo("SPAM");
        assertThat(filed.path("meta").path("direction").asText()).isEqualTo("FILED");
        JsonNode against = find(items, "REPORT", againstReport);
        assertThat(against.path("state").asText()).isEqualTo("REVIEWED");
        assertThat(against.path("text").isNull()).isTrue();
        assertThat(against.path("meta").path("targetType").asText()).isEqualTo("USER");
        assertThat(against.path("meta").path("targetId").asText()).isEqualTo(targetId.toString());
        assertThat(against.path("meta").path("reason").asText()).isEqualTo("HARASSMENT");
        assertThat(against.path("meta").path("direction").asText()).isEqualTo("AGAINST");

        JsonNode activeSignal = find(items, "SAFETY_SIGNAL", messageSignalActive);
        assertThat(activeSignal.path("state").asText()).isEqualTo("ACTIVE");
        assertThat(activeSignal.path("text").isNull()).isTrue();
        assertThat(activeSignal.path("meta").size()).isEqualTo(5);
        assertThat(activeSignal.path("meta").path("reference").asText()).isEqualTo(messageSignalActive.toString());
        assertThat(activeSignal.path("meta").path("category").asText()).isEqualTo("SCAM_PHISHING");
        assertThat(activeSignal.path("meta").path("sourceType").asText()).isEqualTo("MESSAGE");
        assertThat(activeSignal.path("meta").path("sourceId").asText()).isEqualTo(availableMessage.toString());
        assertThat(activeSignal.path("meta").path("conversationId").asText()).isEqualTo(conversation.toString());
        assertThat(activeSignal.path("meta").has("snippet")).isFalse();
        JsonNode staleSignal = find(items, "SAFETY_SIGNAL", messageSignalStale);
        assertThat(staleSignal.path("state").asText()).isEqualTo("STALE");
        assertThat(staleSignal.path("text").isNull()).isTrue();

        JsonNode contentActive = find(items, "SAFETY_SIGNAL", contentSignalActive);
        assertThat(contentActive.path("state").asText()).isEqualTo("ACTIVE");
        assertThat(contentActive.path("text").asText()).isEqualTo(post.path("text").asText());
        assertThat(contentActive.path("meta").path("sourceType").asText()).isEqualTo("POST");
        assertThat(contentActive.path("meta").path("sourceId").asText()).isEqualTo(visiblePost.toString());
        assertThat(contentActive.path("meta").path("category").asText()).isEqualTo("SCAM_PHISHING");
        assertThat(contentActive.path("meta").path("snippet").asText()).isEqualTo(contentActive.path("text").asText());
        JsonNode contentComment = find(items, "SAFETY_SIGNAL", contentSignalComment);
        assertThat(contentComment.path("state").asText()).isEqualTo("ACTIVE");
        assertThat(contentComment.path("text").asText()).isEqualTo("hello comment world");
        assertThat(contentComment.path("meta").path("sourceType").asText()).isEqualTo("COMMENT");
        assertThat(contentComment.path("meta").path("sourceId").asText()).isEqualTo(visibleComment.toString());
        assertThat(contentComment.path("meta").path("snippet").asText()).isEqualTo("hello comment world");
        assertThat(find(items, "SAFETY_SIGNAL", contentSignalHidden).path("state").asText()).isEqualTo("HIDDEN");
        assertThat(find(items, "SAFETY_SIGNAL", contentSignalDeleted).path("state").asText()).isEqualTo("DELETED");
        JsonNode orphan = find(items, "SAFETY_SIGNAL", contentSignalOrphan);
        assertThat(orphan.path("state").asText()).isEqualTo("STALE");
        assertThat(orphan.path("text").isNull()).isTrue();
        assertThat(orphan.path("meta").path("snippet").isNull()).isTrue();

        // --- pagination and kind filters ---
        JsonNode postPage = objectMapper.readTree(getWithAuth(
                path + "?purpose=FRAUD&kind=POST&size=5&page=0", admin.accessToken())
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(postPage.path("total").asLong()).isEqualTo(3);
        assertThat(postPage.path("items").size()).isEqualTo(3);
        assertThat(postPage.path("items").get(0).path("id").asText()).isEqualTo(deletedPost.toString());
        assertThat(postPage.path("items").get(2).path("id").asText()).isEqualTo(visiblePost.toString());

        JsonNode firstPage = objectMapper.readTree(getWithAuth(path + "?purpose=FRAUD&size=5&page=0", admin.accessToken())
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        JsonNode secondPage = objectMapper.readTree(getWithAuth(path + "?purpose=FRAUD&size=5&page=1", admin.accessToken())
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(firstPage.path("total").asLong()).isEqualTo(25);
        assertThat(firstPage.path("items").size()).isEqualTo(5);
        assertThat(secondPage.path("page").asInt()).isEqualTo(1);
        assertThat(secondPage.path("items").size()).isEqualTo(5);
        List<String> pagedKeys = new ArrayList<>();
        firstPage.path("items").forEach(item -> pagedKeys.add(item.path("kind").asText() + "/" + item.path("id").asText()));
        secondPage.path("items").forEach(item -> pagedKeys.add(item.path("kind").asText() + "/" + item.path("id").asText()));
        List<String> firstTen = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            firstTen.add(items.get(i).path("kind").asText() + "/" + items.get(i).path("id").asText());
        }
        assertThat(pagedKeys).isEqualTo(firstTen);

        JsonNode clampedSmall = objectMapper.readTree(getWithAuth(path + "?purpose=FRAUD&size=0&page=-3", admin.accessToken())
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(clampedSmall.path("page").asInt()).isZero();
        assertThat(clampedSmall.path("size").asInt()).isEqualTo(1);
        assertThat(clampedSmall.path("items").size()).isEqualTo(1);
        JsonNode clampedLarge = objectMapper.readTree(getWithAuth(path + "?purpose=FRAUD&size=999", admin.accessToken())
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(clampedLarge.path("size").asInt()).isEqualTo(50);
        assertThat(clampedLarge.path("items").size()).isEqualTo(25);

        assertThat(kindTotal(path, admin, "MESSAGE", 6)).isEqualTo(6);
        assertThat(kindTotal(path, admin, "SAFETY_SIGNAL", 7)).isEqualTo(7);
        assertThat(kindTotal(path, admin, "FRIEND_REQUEST", 4)).isEqualTo(4);
        assertThat(kindTotal(path, admin, "REPORT", 2)).isEqualTo(2);
        assertThat(kindTotal(path, admin, "COMMENT", 3)).isEqualTo(3);
        assertThat(kindTotal(path, admin, "ALL", 25)).isEqualTo(25);

        // Only successful ADMIN reads are audited; nothing about content leaks into the audit row.
        assertThat(auditCount(admin.userId(), targetId)).isEqualTo(12);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE actor_id = ? AND actor_role = 'ADMIN' AND action = 'USER_ACTIVITY_VIEW'
                  AND target_type = 'USER' AND target_id = ? AND reason = 'FRAUD'
                  AND detail->>'kind' = 'SAFETY_SIGNAL' AND (detail->>'page')::int = 0
                  AND detail::text NOT LIKE '%venmo%'
                """, Integer.class, admin.userId(), targetId.toString())).isEqualTo(1);

        // A revoked fresh role fails closed even with a still-valid-looking token.
        jdbcTemplate.update("UPDATE users SET role = 'MODERATOR' WHERE id = ?", admin.userId());
        getWithAuth(path + "?purpose=FRAUD", admin.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        assertThat(auditCount(admin.userId(), targetId)).isEqualTo(12);
    }

    @Test
    public void deletedTargetUserIsReadableAndMissingUserIsNotFound() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered target = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET deleted_at = now() WHERE id = ?", target.userId());

        getWithAuth(activityPath(target.userId()) + "?purpose=SECURITY", admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(25));
        assertThat(auditCount(admin.userId(), target.userId())).isEqualTo(1);
    }

    @Test
    public void rateLimitCapsReadsAt30PerMinuteAndOnlySuccessfulReadsAudit() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered target = register(ItPhoneRanges.nextPhone(getClass()));
        String path = activityPath(target.userId()) + "?purpose=SECURITY&size=1";
        // QuotaStore enforces a fixed aligned UTC minute window, so a slow CI
        // worker can cross a minute boundary mid-loop. Keep reading until the
        // first 429: across at most two windows there can be at most 60
        // successes, so 65 requests always reach the denial.
        int allowed = 0;
        int denied = 0;
        for (int i = 0; i < 65 && denied == 0; i++) {
            var response = getWithAuth(path, admin.accessToken()).andReturn().getResponse();
            if (response.getStatus() == 200) {
                allowed++;
            } else {
                assertThat(response.getStatus()).isEqualTo(429);
                assertThat(objectMapper.readTree(response.getContentAsString())
                        .path("error").path("code").asText()).isEqualTo("RATE_LIMITED");
                denied++;
            }
        }
        assertThat(denied).isEqualTo(1);
        assertThat(allowed).isBetween(30, 60);
        assertThat(auditCount(admin.userId(), target.userId())).isEqualTo(allowed);
    }

    @Test
    public void commentReactionAcceptsNormalizedExtraEmojiAndRejectsInvalidInput() throws Exception {
        Registered author = register(ItPhoneRanges.nextPhone(getClass()));
        FeedService.Result post = feedService.create(author.userId(),
                new CreatePostRequest("reaction host", null, UUID.randomUUID()));
        FeedService.CommentResult comment = feedService.createComment(author.userId(), post.post().id(),
                new CreateCommentRequest("react to me", UUID.randomUUID()));
        UUID commentId = comment.comment().id();

        mockMvc.perform(put("/api/v1/feed/comments/{commentId}/reactions/{emoji}", commentId, "✨")
                        .header("Authorization", "Bearer " + author.accessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reactions[0].emoji").value("✨"))
                .andExpect(jsonPath("$.reactions[0].count").value(1))
                .andExpect(jsonPath("$.reactions[0].mine").value(true));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT emoji FROM public_comment_reactions WHERE comment_id = ? AND user_id = ?",
                String.class, commentId, author.userId())).isEqualTo("✨");

        mockMvc.perform(put("/api/v1/feed/comments/{commentId}/reactions/{emoji}", commentId, "x".repeat(17))
                        .header("Authorization", "Bearer " + author.accessToken()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        mockMvc.perform(put("/api/v1/feed/comments/{commentId}/reactions/{emoji}", commentId, "   ")
                        .header("Authorization", "Bearer " + author.accessToken()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        mockMvc.perform(put("/api/v1/feed/comments/{commentId}/reactions/{emoji}", commentId, "🏆")
                        .header("Authorization", "Bearer " + author.accessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reactions.length()").value(1))
                .andExpect(jsonPath("$.reactions[0].emoji").value("🏆"));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT emoji FROM public_comment_reactions WHERE comment_id = ? AND user_id = ?",
                String.class, commentId, author.userId())).isEqualTo("🏆");

        mockMvc.perform(delete("/api/v1/feed/comments/{commentId}/reactions/{emoji}", commentId, "🏆")
                        .header("Authorization", "Bearer " + author.accessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reactions").isEmpty());
    }

    private int kindTotal(String path, Registered admin, String kind, long expected) throws Exception {
        JsonNode page = objectMapper.readTree(getWithAuth(
                path + "?purpose=FRAUD&kind=" + kind + "&size=50", admin.accessToken())
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(page.path("total").asLong()).isEqualTo(expected);
        Set<String> kinds = new HashSet<>();
        page.path("items").forEach(item -> kinds.add(item.path("kind").asText()));
        if (!"ALL".equals(kind)) {
            assertThat(kinds).containsExactly(kind);
        }
        return page.path("items").size();
    }

    private int auditCount(UUID actorId, UUID targetId) {
        Integer count = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE actor_id = ? AND action = 'USER_ACTIVITY_VIEW' AND target_type = 'USER'
                  AND target_id = ?
                """, Integer.class, actorId, targetId.toString());
        return count == null ? 0 : count;
    }

    private static JsonNode find(JsonNode items, String kind, UUID id) {
        for (JsonNode item : items) {
            if (kind.equals(item.path("kind").asText()) && id.toString().equals(item.path("id").asText())) {
                return item;
            }
        }
        return null;
    }

    private static Timestamp ts(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private UUID insertPost(UUID authorId, String body, Instant createdAt, Instant deletedAt,
                            Instant hiddenAt, UUID imageId, String audience, int commentCount) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO public_posts (id, author_id, client_post_id, body, image_id,
                                          comment_count, created_at, deleted_at, hidden_at, audience)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, id, authorId, UUID.randomUUID(), body, imageId, commentCount,
                ts(createdAt), ts(deletedAt), ts(hiddenAt), audience);
        return id;
    }

    private UUID insertComment(UUID postId, UUID authorId, String body, Instant createdAt,
                               Instant deletedAt, Instant hiddenAt) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO public_comments (id, post_id, author_id, client_comment_id, body,
                                             created_at, deleted_at, hidden_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, id, postId, authorId, UUID.randomUUID(), body, ts(createdAt),
                ts(deletedAt), ts(hiddenAt));
        return id;
    }

    private UUID insertMessage(UUID conversationId, UUID senderId, String type, String content,
                               Instant createdAt, Instant editedAt, String encryption,
                               Instant expiresAt, Instant deletedAt, boolean peerSuppressed) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO messages (id, conversation_id, sender_id, client_message_id, type,
                                      content, created_at, edited_at, encryption, e2ee_envelopes,
                                      expires_at, deleted_at, peer_suppressed)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?)
                """, id, conversationId, senderId, UUID.randomUUID(), type, content,
                ts(createdAt), ts(editedAt), encryption, encryption == null ? null : "[]",
                ts(expiresAt), ts(deletedAt), peerSuppressed);
        return id;
    }

    private void insertFriendRequest(UUID senderId, UUID recipientId, Instant createdAt, Instant closedAt) {
        jdbcTemplate.update("""
                INSERT INTO friend_requests (sender_id, recipient_id, created_at, closed_at)
                VALUES (?, ?, ?, ?)
                """, senderId, recipientId, ts(createdAt), ts(closedAt));
    }

    private void addReciprocalContacts(UUID first, UUID second) {
        jdbcTemplate.update("INSERT INTO contacts (owner_id, contact_user_id) VALUES (?, ?)",
                first, second);
        jdbcTemplate.update("INSERT INTO contacts (owner_id, contact_user_id) VALUES (?, ?)",
                second, first);
    }

    private UUID insertReport(UUID reporterId, String targetType, UUID targetId, String reason,
                              String details, String status, Instant createdAt) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO reports (id, reporter_id, target_type, target_id, reason, details,
                                     status, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, id, reporterId, targetType, targetId, reason, details, status, ts(createdAt));
        return id;
    }

    private void insertContentSignal(UUID reference, String sourceType, UUID sourceId, UUID userId,
                                     String category, Instant createdAt) {
        jdbcTemplate.update("""
                INSERT INTO content_safety_signals (reference, source_type, source_id, user_id,
                                                    category, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, reference, sourceType, sourceId, userId, category, ts(createdAt));
    }
}
