package com.nexachat.feed;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.testutil.FeatureItSupport;
import com.nexachat.testutil.FeedImageFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.nexachat.feed.service.FeedImageService;
import com.nexachat.feed.service.FeedService;
/**
 * End-to-end coverage of the public feed against a real PostgreSQL: the
 * newest-first post page and its cursor, idempotent creates, the visibility
 * rules (own delete, other readers, blocks), flat comments, post reactions,
 * reporting a post, and the image path that only the feed serves.
 */
@org.springframework.test.context.TestPropertySource(properties = "nexachat.feed.restricted-writes-enabled=true")
public class FeedFlowIT extends FeatureItSupport {

    private static final byte[] PNG_BYTES = FeedImageFixtures.png();

    @Autowired
    private RateLimitService rateLimitService;

    private static byte[] hex(String value) {
        byte[] bytes = new byte[value.length() / 2];
        for (int index = 0; index < bytes.length; index++) {
            bytes[index] = (byte) Integer.parseInt(
                    value.substring(index * 2, index * 2 + 2), 16);
        }
        return bytes;
    }

    private JsonNode createPost(Actor author, String body) throws Exception {
        return json(postAs(author, "/api/v1/feed/posts", Map.of(
                "body", body, "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated()));
    }

    private UUID createPostId(Actor author, String body) throws Exception {
        return UUID.fromString(createPost(author, body).get("id").asText());
    }

    private JsonNode feed(Actor viewer, String query) throws Exception {
        return json(getAs(viewer, "/api/v1/feed/posts" + query).andExpect(status().isOk()));
    }

    private static List<String> ids(JsonNode page) {
        List<String> ids = new ArrayList<>();
        page.get("items").forEach(item -> ids.add(item.get("id").asText()));
        return ids;
    }

    private static JsonNode reaction(JsonNode aggregate, String emoji) {
        for (JsonNode entry : aggregate.get("reactions")) {
            if (emoji.equals(entry.get("emoji").asText())) {
                return entry;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------- posts

    // These suites exercise the enabled feed: the runtime Social switches
    // ship off by default, so each test opts back in after the shared reset.
    // The kill-switch and video-gate denial paths live in SocialSettingsFlowIT.
    @BeforeEach
    public void enableSocial() {
        enableSocialFeatures();
    }

    @Test
    public void createdPostIsReturnedWithItsAuthorAndFlags() throws Exception {
        Actor author = newUser("Feed Author");

        JsonNode post = createPost(author, "  hello feed  ");

        assertThat(post.get("body").asText()).isEqualTo("hello feed");
        assertThat(post.get("author").get("id").asText()).isEqualTo(author.id().toString());
        assertThat(post.get("author").get("displayName").asText()).isEqualTo("Feed Author");
        assertThat(post.get("mine").asBoolean()).isTrue();
        assertThat(post.get("commentCount").asInt()).isZero();
        assertThat(post.get("image").isNull()).isTrue();
        assertThat(post.get("reactions")).isEmpty();
        assertThat(post.get("createdAt").asText()).isNotBlank();
    }

    @Test
    public void restrictedVideoReplayKeepsTheAudienceAndChecksRangeAndValidators() throws Exception {
        Actor owner = newUser("Clip owner");
        Actor stranger = newUser("Clip viewer");
        UUID key = UUID.randomUUID();
        UUID video = uploadVideoId(owner);
        String restricted = "/api/v1/feed/posts/restricted";
        var draft = Map.of("body", "my clip", "clientPostId", key, "videoId", video, "audience", "ONLY_ME");
        String id = json(postAs(owner, restricted, draft).andExpect(status().isCreated())).get("id").asText();
        postAs(owner, restricted, draft).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id));
        postAs(owner, "/api/v1/feed/posts", Map.of("clientPostId", key, "body", "replay"))
                .andExpect(status().isBadRequest());
        postAs(owner, "/api/v1/feed/posts", draft).andExpect(status().isBadRequest());
        assertThat(ids(feed(stranger, "?media=SHORT_VIDEO"))).doesNotContain(id);
        for (String path : List.of("/api/v1/feed/videos/" + video, "/api/social/v1/videos/" + video)) {
            mockMvc.perform(get(path).header("Authorization", bearer(owner)).header("Range", "bytes=0-2"))
                    .andExpect(status().isPartialContent())
                    .andExpect(r -> assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store"));
            mockMvc.perform(get(path).header("Authorization", bearer(stranger)).header("Range", "bytes=0-2"))
                    .andExpect(status().isNotFound());
            mockMvc.perform(get(path).header("Authorization", bearer(stranger))
                    .header("If-None-Match", "\"" + video + "\"")).andExpect(status().isNotFound());
        }
    }

    @Test
    public void audienceDefaultsToEveryoneAndLimitsDirectReads() throws Exception {
        Actor author = newUser("Audience owner");
        Actor reader = newUser("Unrelated reader");
        String posts = "/api/v1/feed/posts";
        String restricted = "/api/social/v1/posts/restricted";
        JsonNode open = createPost(author, "Default audience");
        assertThat(open.path("audience").asText()).isEqualTo("EVERYONE");
        String openId = open.get("id").asText();
        assertThat(ids(feed(reader, ""))).contains(openId);

        UUID key = UUID.randomUUID();
        String imageId = json(uploadImage(author).andExpect(status().isCreated())).get("imageId").asText();
        var draft = Map.of("body", "mutual friends", "clientPostId", key, "imageId", imageId, "audience", "FRIENDS");
        String friends = json(postAs(author, restricted, draft).andExpect(status().isCreated())
                .andExpect(jsonPath("$.audience").value("FRIENDS"))).get("id").asText();
        String mine = json(postAs(author, restricted, Map.of("clientPostId", UUID.randomUUID(),
                "body", "personal", "audience", "ONLY_ME")).andExpect(status().isCreated())).get("id").asText();
        for (String path : List.of(posts, restricted)) {
            postAs(author, path, Map.of("clientPostId", UUID.randomUUID(), "body", "invalid", "audience", "UNKNOWN"))
                    .andExpect(status().isBadRequest());
        }
        postAs(author, restricted, Map.of("clientPostId", UUID.randomUUID(), "body", "missing"))
                .andExpect(status().isBadRequest());
        String filter = "?authorId=" + author.id();
        assertThat(ids(feed(author, filter))).containsExactlyInAnyOrder(openId, friends, mine);
        jdbcTemplate.update("INSERT INTO contacts(owner_id, contact_user_id) VALUES (?, ?)", reader.id(), author.id());
        assertThat(ids(feed(reader, filter))).containsExactly(openId);
        getAs(reader, "/api/v1/feed/authors/" + author.id()).andExpect(jsonPath("$.postCount").value(1));
        String photo = "/api/v1/feed/images/" + imageId;
        String comments = posts + "/" + friends + "/comments";
        getAs(reader, photo).andExpect(status().isNotFound());
        getAs(reader, comments).andExpect(status().isNotFound());
        getAs(reader, posts + "/" + friends).andExpect(status().isNotFound());
        jdbcTemplate.update("INSERT INTO contacts(owner_id, contact_user_id) VALUES (?, ?)", author.id(), reader.id());
        assertThat(ids(feed(reader, filter))).containsExactlyInAnyOrder(openId, friends);
        getAs(reader, posts + "/" + mine).andExpect(status().isNotFound());
        getAs(reader, photo).andExpect(status().isOk())
                .andExpect(result -> assertThat(result.getResponse().getHeader("Cache-Control")).contains("no-store"));
        String keyPath = jdbcTemplate.queryForObject("SELECT storage_key FROM public_images WHERE id=?",
                String.class, UUID.fromString(imageId));
        getAs(reader, comments).andExpect(status().isOk());
        jdbcTemplate.update("DELETE FROM contacts WHERE owner_id=? AND contact_user_id=?", author.id(), reader.id());
        getAs(reader, photo).andExpect(status().isNotFound());
        getAs(reader, "/api/social/v1/images/" + imageId).andExpect(status().isNotFound());
        getAs(reader, "/api/v1/files/" + keyPath).andExpect(status().isNotFound());
        postAs(reader, comments, Map.of("body", "no", "clientCommentId", UUID.randomUUID()))
                .andExpect(status().isNotFound());
        postAs(reader, "/api/v1/users/" + author.id() + "/block", null).andExpect(status().isNoContent());
        assertThat(ids(feed(reader, filter))).isEmpty();
    }

    @Test
    public void replayedClientPostIdReturnsTheStoredRow() throws Exception {
        Actor author = newUser("Replay Author");
        String clientPostId = UUID.randomUUID().toString();
        Map<String, Object> request = Map.of("body", "once", "clientPostId", clientPostId);

        JsonNode first = json(postAs(author, "/api/v1/feed/posts", request)
                .andExpect(status().isCreated()));
        JsonNode replay = json(postAs(author, "/api/v1/feed/posts", request)
                .andExpect(status().isOk()));

        assertThat(replay.get("id").asText()).isEqualTo(first.get("id").asText());
        assertThat(countRows("SELECT count(*) FROM public_posts")).isEqualTo(1);
    }

    @Test
    public void feedPageIsNewestFirstAndPagesByCursor() throws Exception {
        Actor author = newUser("Paging Author");
        Set<String> created = new HashSet<>();
        created.add(createPostId(author, "first").toString());
        created.add(createPostId(author, "second").toString());
        created.add(createPostId(author, "third").toString());

        JsonNode firstPage = feed(author, "?limit=2");
        assertThat(firstPage.get("items")).hasSize(2);
        assertThat(firstPage.get("nextCursor").asText()).isNotBlank();
        assertThat(Instant.parse(firstPage.get("items").get(0).get("createdAt").asText()))
                .isAfterOrEqualTo(Instant.parse(
                        firstPage.get("items").get(1).get("createdAt").asText()));

        JsonNode secondPage = feed(author,
                "?limit=2&cursor=" + firstPage.get("nextCursor").asText());
        assertThat(secondPage.get("items")).hasSize(1);
        assertThat(secondPage.get("nextCursor").isNull()).isTrue();

        Set<String> seen = new HashSet<>(ids(firstPage));
        seen.addAll(ids(secondPage));
        assertThat(seen).isEqualTo(created);
    }

    @Test
    public void malformedCursorIsRejected() throws Exception {
        Actor viewer = newUser("Cursor Viewer");

        getAs(viewer, "/api/v1/feed/posts?cursor=not-a-cursor")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
    }

    @Test
    public void postNeedsTextOrAnImage() throws Exception {
        Actor author = newUser("Empty Author");

        postAs(author, "/api/v1/feed/posts", Map.of(
                "body", "   ", "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
    }

    @Test
    public void postBodyOverTheLimitIsRejected() throws Exception {
        Actor author = newUser("Long Author");

        postAs(author, "/api/v1/feed/posts", Map.of(
                "body", "x".repeat(1001), "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
    }

    @Test
    public void anotherUserCanReadButNotDeleteAPost() throws Exception {
        Actor author = newUser("Owner");
        Actor reader = newUser("Reader");
        UUID postId = createPostId(author, "public words");

        JsonNode read = json(getAs(reader, "/api/v1/feed/posts/" + postId)
                .andExpect(status().isOk()));
        assertThat(read.get("body").asText()).isEqualTo("public words");
        assertThat(read.get("mine").asBoolean()).isFalse();

        deleteAs(reader, "/api/v1/feed/posts/" + postId)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));

        deleteAs(author, "/api/v1/feed/posts/" + postId)
                .andExpect(status().isNoContent());
    }

    @Test
    public void deletedPostDisappearsFromTheFeedAndTheDetail() throws Exception {
        Actor author = newUser("Deleting Author");
        UUID postId = createPostId(author, "gone soon");

        deleteAs(author, "/api/v1/feed/posts/" + postId).andExpect(status().isNoContent());

        getAs(author, "/api/v1/feed/posts/" + postId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("POST_NOT_FOUND"));
        assertThat(ids(feed(author, ""))).doesNotContain(postId.toString());
        assertThat(countRows(
                "SELECT count(*) FROM public_posts WHERE id = ? AND deleted_at IS NOT NULL",
                postId)).isEqualTo(1);
    }

    @Test
    public void blockedAuthorDisappearsFromTheFeed() throws Exception {
        Actor viewer = newUser("Blocking Viewer");
        Actor blocked = newUser("Blocked Author");
        UUID postId = createPostId(blocked, "not for you");

        postAs(viewer, "/api/v1/users/" + blocked.id() + "/block", null)
                .andExpect(status().is2xxSuccessful());

        assertThat(ids(feed(viewer, ""))).doesNotContain(postId.toString());
        getAs(viewer, "/api/v1/feed/posts/" + postId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("POST_NOT_FOUND"));
    }

    @Test
    public void canonicalSocialMappingKeepsTheLegacyFeedContract() throws Exception {
        Actor author = newUser("Canonical Author");
        Actor reader = newUser("Canonical Reader");
        String clientPostId = UUID.randomUUID().toString();
        Map<String, Object> request = Map.of("body", "canonical seam", "clientPostId", clientPostId);

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/social/v1/posts"))
                .andExpect(status().isUnauthorized());

        JsonNode created = json(postAs(author, "/api/social/v1/posts", request)
                .andExpect(status().isCreated()));
        assertThat(created.get("author").get("id").asText()).isEqualTo(author.id().toString());
        String postId = created.get("id").asText();

        JsonNode legacyReplay = json(postAs(author, "/api/v1/feed/posts", request)
                .andExpect(status().isOk()));
        assertThat(legacyReplay.get("id").asText()).isEqualTo(postId);

        JsonNode readerView = json(getAs(reader, "/api/social/v1/posts/" + postId)
                .andExpect(status().isOk()));
        assertThat(readerView.get("id").asText()).isEqualTo(postId);
        assertThat(readerView.get("mine").asBoolean()).isFalse();

        postAs(reader, "/api/v1/users/" + author.id() + "/block", null)
                .andExpect(status().is2xxSuccessful());
        getAs(reader, "/api/social/v1/posts/" + postId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("POST_NOT_FOUND"));
        getAs(reader, "/api/v1/feed/posts/" + postId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("POST_NOT_FOUND"));
    }

    // ---------------------------------------------------------------- comments

    private void waitForRowLock(int blocker) throws Exception {
        long until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        boolean blocked = false;
        while (!blocked && System.nanoTime() < until) {
            blocked = Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                    "SELECT EXISTS (SELECT FROM pg_stat_activity WHERE ? = ANY(pg_blocking_pids(pid)))",
                    Boolean.class, blocker));
            if (!blocked) Thread.sleep(20);
        }
        assertThat(blocked).as("request reached the locked row").isTrue();
    }

    @Test
    public void replyTakesTheNotificationRecipientLockBeforeTheParentComment() throws Exception {
        Actor author = newUser("Post owner");
        Actor sender = newUser("Replier");
        String path = "/api/v1/feed/posts/" + createPostId(author, "discussion") + "/comments";
        String id = json(postAs(author, path, Map.of("body", "first", "clientCommentId", UUID.randomUUID()))
                .andExpect(status().isCreated())).get("id").asText();
        var pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        try (var lock = jdbcTemplate.getDataSource().getConnection()) {
            lock.setAutoCommit(false);
            try (var owner = lock.prepareStatement("SELECT pg_backend_pid() FROM users WHERE id=? FOR UPDATE");
                 var comment = lock.prepareStatement("SELECT id FROM public_comments WHERE id=? FOR UPDATE NOWAIT")) {
                owner.setObject(1, author.id());
                int blocker;
                try (var row = owner.executeQuery()) {
                    assertThat(row.next()).isTrue();
                    blocker = row.getInt(1);
                }
                var waiting = pool.submit(() -> postAs(sender, path, Map.of("body", "reply",
                        "clientCommentId", UUID.randomUUID(), "parentCommentId", id))
                        .andReturn().getResponse().getStatus());
                waitForRowLock(blocker);
                // Deletion already owns the user. It must still be able to lock the comment.
                comment.setObject(1, UUID.fromString(id));
                try (var row = comment.executeQuery()) {
                    assertThat(row.next()).isTrue();
                }
                lock.commit();
                assertThat(waiting.get(10, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(201);
            } finally {
                lock.rollback();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void staleReactionCannotRestoreDataAfterAccountErasure() throws Exception {
        Actor author = newUser("Host");
        Actor viewer = newUser("Leaving");
        String list = "/api/v1/feed/posts/" + createPostId(author, "post") + "/comments";
        String id = json(postAs(author, list, Map.of("body", "hello", "clientCommentId", UUID.randomUUID()))
                .andExpect(status().isCreated())).get("id").asText();
        closeWriterDuringRequest(viewer, false, () -> putAs(viewer,
                "/api/v1/feed/comments/" + id + "/reactions/👍").andReturn().getResponse().getStatus());
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM public_comment_reactions WHERE user_id=?",
                Integer.class, viewer.id())).isZero();
    }

    @Test
    public void suspendedOwnerCannotSaveWallpaperAfterWaitingForAccountLock() throws Exception {
        Actor viewer = newUser("Suspended");
        closeWriterDuringRequest(viewer, true, () -> saveWallpaper(viewer, Map.of("preset", "mint"))
                .andReturn().getResponse().getStatus());
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM personal_wallpapers WHERE user_id=?",
                Integer.class, viewer.id())).isZero();
    }

    private void closeWriterDuringRequest(Actor actor, boolean suspend, java.util.concurrent.Callable<Integer> action)
            throws Exception {
        var pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        try (var lock = jdbcTemplate.getDataSource().getConnection()) {
            lock.setAutoCommit(false);
            try (var select = lock.prepareStatement("SELECT pg_backend_pid() FROM users WHERE id=? FOR UPDATE");
                 var change = lock.prepareStatement(suspend
                         ? "UPDATE users SET suspended_at=now() WHERE id=?"
                         : "UPDATE users SET deleted_at=now() WHERE id=?")) {
                select.setObject(1, actor.id());
                int blocker;
                try (var row = select.executeQuery()) {
                    assertThat(row.next()).isTrue();
                    blocker = row.getInt(1);
                }
                var waiting = pool.submit(action);
                waitForRowLock(blocker);
                change.setObject(1, actor.id());
                assertThat(change.executeUpdate()).isOne();
                lock.commit();
                assertThat(waiting.get(10, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(suspend ? 403 : 401);
            } finally {
                lock.rollback();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void queuedReactionLosesAccessWhenAuthorBlocksWhileWaitingForTheRow() throws Exception {
        Actor owner = newUser("Waiter host");
        Actor author = newUser("Waiter author");
        Actor viewer = newUser("Waiting viewer");
        UUID post = createPostId(owner, "wait");
        String list = "/api/v1/feed/posts/" + post + "/comments";
        String id = json(postAs(author, list, Map.of("body", "target", "clientCommentId", UUID.randomUUID()))
                .andExpect(status().isCreated())).get("id").asText();
        String url = "/api/v1/feed/comments/" + id + "/reactions/👍";
        var pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        try (var lock = jdbcTemplate.getDataSource().getConnection()) {
            lock.setAutoCommit(false);
            try (var statement = lock.prepareStatement(
                    "SELECT pg_backend_pid() FROM public_comments WHERE id=? FOR UPDATE")) {
                statement.setObject(1, UUID.fromString(id));
                int blocker;
                try (var row = statement.executeQuery()) {
                    assertThat(row.next()).isTrue();
                    blocker = row.getInt(1);
                }
                var waiting = pool.submit(() -> putAs(viewer, url).andReturn().getResponse().getStatus());
                waitForRowLock(blocker);
                jdbcTemplate.update("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?,?)",
                        author.id(), viewer.id());
                lock.commit();
                assertThat(waiting.get(10, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(404);
                assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM public_comment_reactions WHERE comment_id=?",
                        Integer.class, UUID.fromString(id))).isZero();
                postAs(viewer, list, Map.of("body", "blocked", "clientCommentId", UUID.randomUUID(),
                        "parentCommentId", id)).andExpect(status().isNotFound());
            } finally {
                lock.rollback();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void repliesStayInTheirPostAndStaleReactionDeletesAreHarmless() throws Exception {
        Actor owner = newUser("Thread author");
        Actor peer = newUser("Replier");
        UUID post = createPostId(owner, "thread");
        String list = "/api/v1/feed/posts/" + post + "/comments";
        String parent = json(postAs(owner, list, Map.of("body", "original", "clientCommentId", UUID.randomUUID()))
                .andExpect(status().isCreated())).get("id").asText();
        var reply = Map.of("body", "reply", "clientCommentId", UUID.randomUUID(), "parentCommentId", parent);
        postAs(peer, "/api/v1/feed/posts/" + createPostId(owner, "another") + "/comments", reply)
                .andExpect(status().isNotFound());
        String id = json(postAs(peer, list, reply).andExpect(status().isCreated())
                .andExpect(jsonPath("$.parentAuthorName").value("Thread author"))).get("id").asText();
        postAs(peer, list, reply).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id));
        String path = "/api/social/v1/comments/" + id + "/reactions/";
        putAs(owner, path + "x".repeat(17)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        putAs(owner, path + "✨").andExpect(status().isOk())
                .andExpect(jsonPath("$.reactions[0].emoji").value("✨"));
        putAs(owner, path + "👍").andExpect(status().isOk());
        putAs(owner, path + "😂").andExpect(status().isOk());
        deleteAs(owner, path + "👍").andExpect(status().isOk())
                .andExpect(jsonPath("$.reactions[0].emoji").value("😂"));
        putAs(peer, path + "😂").andExpect(jsonPath("$.reactions[0].count").value(2));
        getAs(owner, list).andExpect(jsonPath("$.items[1].reactions[0].mine").value(true));
        deleteAs(owner, "/api/v1/feed/comments/" + parent).andExpect(status().isNoContent());
        getAs(peer, list).andExpect(jsonPath("$.items[0].id").value(id))
                .andExpect(jsonPath("$.items[0].parentCommentId").doesNotExist())
                .andExpect(jsonPath("$.items[0].parentAuthorName").doesNotExist());
        putAs(peer, "/api/v1/feed/comments/" + parent + "/reactions/👍").andExpect(status().isNotFound());
        postAs(peer, list, reply).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.parentCommentId").doesNotExist());
    }

    @Test
    public void commentsAreOldestFirstAndCounted() throws Exception {
        Actor author = newUser("Comment Host");
        Actor commenter = newUser("Commenter");
        UUID postId = createPostId(author, "talk to me");

        JsonNode first = json(postAs(commenter,
                "/api/v1/feed/posts/" + postId + "/comments",
                Map.of("body", "first", "clientCommentId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated()));
        JsonNode second = json(postAs(author,
                "/api/v1/feed/posts/" + postId + "/comments",
                Map.of("body", "second", "clientCommentId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated()));

        JsonNode page = json(getAs(author, "/api/v1/feed/posts/" + postId + "/comments")
                .andExpect(status().isOk()));
        assertThat(page.get("items")).hasSize(2);
        assertThat(page.get("items").get(0).get("id").asText())
                .isEqualTo(first.get("id").asText());
        assertThat(page.get("items").get(1).get("id").asText())
                .isEqualTo(second.get("id").asText());
        assertThat(page.get("items").get(0).get("mine").asBoolean()).isFalse();
        assertThat(page.get("items").get(1).get("mine").asBoolean()).isTrue();
        assertThat(page.get("nextCursor").isNull()).isTrue();

        JsonNode post = json(getAs(author, "/api/v1/feed/posts/" + postId)
                .andExpect(status().isOk()));
        assertThat(post.get("commentCount").asInt()).isEqualTo(2);

        deleteAs(commenter, "/api/v1/feed/comments/" + first.get("id").asText())
                .andExpect(status().isNoContent());
        JsonNode afterDelete = json(getAs(author, "/api/v1/feed/posts/" + postId)
                .andExpect(status().isOk()));
        assertThat(afterDelete.get("commentCount").asInt()).isEqualTo(1);
    }

    @Test
    public void commentReplayReturnsTheStoredRow() throws Exception {
        Actor author = newUser("Comment Replay Host");
        UUID postId = createPostId(author, "replay me");
        String clientCommentId = UUID.randomUUID().toString();
        Map<String, Object> request = Map.of("body", "once", "clientCommentId", clientCommentId);

        JsonNode first = json(postAs(author, "/api/v1/feed/posts/" + postId + "/comments",
                request).andExpect(status().isCreated()));
        JsonNode replay = json(postAs(author, "/api/v1/feed/posts/" + postId + "/comments",
                request).andExpect(status().isOk()));

        assertThat(replay.get("id").asText()).isEqualTo(first.get("id").asText());
        assertThat(countRows("SELECT count(*) FROM public_comments")).isEqualTo(1);
        assertThat(countRows(
                "SELECT comment_count FROM public_posts WHERE id = ?", postId)).isEqualTo(1);
    }

    @Test
    public void anotherUserCannotDeleteAComment() throws Exception {
        Actor author = newUser("Comment Owner");
        Actor other = newUser("Comment Bystander");
        UUID postId = createPostId(author, "mine");
        JsonNode comment = json(postAs(author, "/api/v1/feed/posts/" + postId + "/comments",
                Map.of("body", "mine too", "clientCommentId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated()));

        deleteAs(other, "/api/v1/feed/comments/" + comment.get("id").asText())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
    }

    // --------------------------------------------------------------- reactions

    @Test
    public void reactionPeoplePageByEmojiWithoutExposingBlockedUsers() throws Exception {
        Actor author = newUser("Host");
        Actor viewer = newUser("Reader");
        Actor first = newUser("First");
        Actor second = newUser("Second");
        UUID post = createPostId(author, "people");
        String path = "/api/v1/feed/posts/" + post + "/reactions/";
        putAs(first, path + "❤️").andExpect(status().isOk());
        putAs(second, path + "❤️").andExpect(status().isOk());
        putAs(author, path + "👍").andExpect(status().isOk());

        JsonNode page = json(getAs(viewer, path + "❤️?limit=1").andExpect(status().isOk()));
        assertThat(ids(page)).hasSize(1);
        JsonNode person = page.get("items").get(0);
        assertThat(person.has("phone") || person.has("email")).isFalse();
        assertThat(person.get("displayName").asText()).isIn("First", "Second");
        JsonNode next = json(getAs(viewer, "/api/social/v1/posts/" + post
                + "/reactions/❤️?cursor=" + page.get("nextCursor").asText()).andExpect(status().isOk()));
        assertThat(ids(next)).hasSize(1);
        assertThat(ids(next)).doesNotContainAnyElementsOf(ids(page));
        assertThat(next.get("nextCursor").isNull()).isTrue();

        postAs(first, "/api/v1/users/" + viewer.id() + "/block", null).andExpect(status().is2xxSuccessful());
        assertThat(ids(json(getAs(viewer, path + "❤️").andExpect(status().isOk()))))
                .containsExactly(second.id().toString());
        postAs(viewer, "/api/v1/users/" + second.id() + "/block", null).andExpect(status().is2xxSuccessful());
        assertThat(ids(json(getAs(viewer, path + "❤️").andExpect(status().isOk())))).isEmpty();
        getAs(viewer, "/api/v1/feed/posts/" + post).andExpect(status().isOk())
                .andExpect(jsonPath("$.reactions.length()").value(1))
                .andExpect(jsonPath("$.reactions[0].emoji").value("👍"));
        deleteAs(author, "/api/v1/feed/posts/" + post).andExpect(status().isNoContent());
        getAs(viewer, path + "❤️").andExpect(status().isNotFound());
    }

    @Test
    public void reactionsAreIdempotentAndAggregated() throws Exception {
        Actor author = newUser("Reaction Host");
        Actor first = newUser("First Reactor");
        Actor second = newUser("Second Reactor");
        UUID postId = createPostId(author, "react here");
        String path = "/api/v1/feed/posts/" + postId + "/reactions/";

        putAs(first, path + "\uD83D\uDC4D").andExpect(status().isOk());
        JsonNode repeated = json(putAs(first, path + "\uD83D\uDC4D").andExpect(status().isOk()));
        assertThat(repeated.get("reactions")).hasSize(1);
        assertThat(repeated.get("reactions").get(0).get("count").asInt()).isEqualTo(1);
        assertThat(repeated.get("reactions").get(0).get("mine").asBoolean()).isTrue();

        JsonNode both = json(putAs(second, path + "\uD83D\uDC4D").andExpect(status().isOk()));
        assertThat(both.get("reactions").get(0).get("count").asInt()).isEqualTo(2);
        assertThat(both.get("reactions").get(0).get("mine").asBoolean()).isTrue();

        JsonNode asAuthor = json(getAs(author, "/api/v1/feed/posts/" + postId)
                .andExpect(status().isOk()));
        assertThat(asAuthor.get("reactions").get(0).get("count").asInt()).isEqualTo(2);
        assertThat(asAuthor.get("reactions").get(0).get("mine").asBoolean()).isFalse();

        JsonNode removed = json(deleteAs(first, path + "\uD83D\uDC4D").andExpect(status().isOk()));
        assertThat(removed.get("reactions").get(0).get("count").asInt()).isEqualTo(1);
        JsonNode removedAgain = json(deleteAs(first, path + "\uD83D\uDC4D")
                .andExpect(status().isOk()));
        assertThat(removedAgain.get("reactions").get(0).get("count").asInt()).isEqualTo(1);
    }

    @Test
    public void reactionOnAnInvisiblePostIsNotFound() throws Exception {
        Actor author = newUser("Hidden Reaction Host");
        Actor other = newUser("Hidden Reaction Viewer");
        UUID postId = createPostId(author, "gone");
        deleteAs(author, "/api/v1/feed/posts/" + postId).andExpect(status().isNoContent());

        putAs(other, "/api/v1/feed/posts/" + postId + "/reactions/\uD83D\uDC4D")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("POST_NOT_FOUND"));
    }

    @Test
    public void editingOwnReplyAfterRevocationDoesNotRevealParentOrNewActivity() throws Exception {
        Actor author = newUser("Post owner");
        Actor viewer = newUser("Reply owner");
        jdbcTemplate.update("INSERT INTO contacts(owner_id, contact_user_id) VALUES (?, ?), (?, ?)",
                author.id(), viewer.id(), viewer.id(), author.id());
        String post = json(postAs(author, "/api/v1/feed/posts/restricted", Map.of(
                "body", "For friends", "clientPostId", UUID.randomUUID(), "audience", "FRIENDS"))
                .andExpect(status().isCreated())).get("id").asText();
        String comments = "/api/v1/feed/posts/" + post + "/comments";
        String parent = json(postAs(author, comments, Map.of("body", "Parent",
                "clientCommentId", UUID.randomUUID())).andExpect(status().isCreated())).get("id").asText();
        String reply = json(postAs(viewer, comments, Map.of("body", "My reply",
                "parentCommentId", parent, "clientCommentId", UUID.randomUUID()))
                .andExpect(status().isCreated())).get("id").asText();
        String path = "/api/v1/feed/comments/" + reply;
        patchAs(viewer, path, Map.of("body", "Still visible"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.parentCommentId").value(parent))
                .andExpect(jsonPath("$.parentAuthorName").isNotEmpty());

        jdbcTemplate.update("DELETE FROM contacts WHERE owner_id = ? AND contact_user_id = ?",
                author.id(), viewer.id());
        getAs(viewer, comments).andExpect(status().isNotFound());
        putAs(author, path + "/reactions/\uD83D\uDC4D")
                .andExpect(status().isOk()).andExpect(jsonPath("$.reactions").isNotEmpty());
        for (String prefix : List.of("/api/social/v1", "/api/v1/feed")) {
            patchAs(viewer, prefix + "/comments/" + reply, Map.of("body", "My revision"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.mine").value(true))
                    .andExpect(jsonPath("$.body").value("My revision"))
                    .andExpect(jsonPath("$.postId").doesNotExist())
                    .andExpect(jsonPath("$.parentCommentId").doesNotExist())
                    .andExpect(jsonPath("$.parentAuthorName").doesNotExist())
                    .andExpect(jsonPath("$.reactions").isEmpty());
        }
        deleteAs(viewer, path).andExpect(status().isNoContent());
    }

    @Test
    public void ownersCanRetractOwnCommentAndReactionsAfterLosingFriendsAudience() throws Exception {
        Actor author = newUser("Audience post owner");
        Actor viewer = newUser("Audience commenter");
        Actor stranger = newUser("Audience stranger");
        jdbcTemplate.update("INSERT INTO contacts(owner_id, contact_user_id) VALUES (?, ?)",
                author.id(), viewer.id());
        jdbcTemplate.update("INSERT INTO contacts(owner_id, contact_user_id) VALUES (?, ?)",
                viewer.id(), author.id());
        UUID postId = UUID.fromString(json(postAs(author, "/api/v1/feed/posts/restricted", Map.of(
                "body", "mutual friends only", "clientPostId", UUID.randomUUID(), "audience", "FRIENDS"))
                .andExpect(status().isCreated())).get("id").asText());
        String postPath = "/api/v1/feed/posts/" + postId;
        String commentsPath = postPath + "/comments";
        UUID commentId = UUID.fromString(json(postAs(viewer, commentsPath, Map.of(
                "body", "viewer comment", "clientCommentId", UUID.randomUUID()))
                .andExpect(status().isCreated())).get("id").asText());
        String commentPath = "/api/v1/feed/comments/" + commentId;
        String postReaction = postPath + "/reactions/\uD83D\uDC4D";
        String commentReaction = commentPath + "/reactions/\uD83D\uDC4D";
        putAs(viewer, postReaction).andExpect(status().isOk());
        putAs(author, postReaction).andExpect(status().isOk());
        putAs(viewer, commentReaction).andExpect(status().isOk());
        putAs(author, commentReaction).andExpect(status().isOk());
        // Visible baseline: a non-owner still gets 403 on a comment they can see.
        patchAs(author, commentPath, Map.of("body", "not mine"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        deleteAs(author, commentPath)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));

        // Removing one direction of the mutual contact hides the post from the commenter.
        jdbcTemplate.update("DELETE FROM contacts WHERE owner_id = ? AND contact_user_id = ?",
                author.id(), viewer.id());
        getAs(viewer, postPath).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("POST_NOT_FOUND"));
        getAs(viewer, commentsPath).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("POST_NOT_FOUND"));
        postAs(viewer, commentsPath, Map.of("body", "too late", "clientCommentId", UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("POST_NOT_FOUND"));
        putAs(viewer, commentReaction).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("COMMENT_NOT_FOUND"));
        putAs(viewer, postReaction).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("POST_NOT_FOUND"));
        // Non-owners remain unable to see or mutate the hidden comment.
        patchAs(stranger, commentPath, Map.of("body", "stranger edit"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("COMMENT_NOT_FOUND"));
        deleteAs(stranger, commentPath).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("COMMENT_NOT_FOUND"));

        // The owner can still edit and retract their own comment and reactions.
        patchAs(viewer, commentPath, Map.of("body", "edited after unfriend"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.body").value("edited after unfriend"))
                .andExpect(jsonPath("$.mine").value(true));
        assertThat(json(deleteAs(viewer, commentReaction).andExpect(status().isOk()))
                .get("reactions")).isEmpty();
        assertThat(countRows(
                "SELECT count(*) FROM public_comment_reactions WHERE comment_id = ? AND user_id = ?",
                commentId, viewer.id())).isZero();
        assertThat(json(deleteAs(viewer, postReaction).andExpect(status().isOk()))
                .get("reactions")).isEmpty();
        assertThat(countRows(
                "SELECT count(*) FROM public_post_reactions WHERE post_id = ? AND user_id = ?",
                postId, viewer.id())).isZero();

        // The author still sees the edited comment and their own reactions; the
        // hidden post's remaining aggregate was not disclosed to the retracting viewer.
        JsonNode authorPost = json(getAs(author, postPath).andExpect(status().isOk()));
        assertThat(reaction(authorPost, "\uD83D\uDC4D").get("count").asInt()).isEqualTo(1);
        assertThat(authorPost.get("commentCount").asInt()).isEqualTo(1);
        JsonNode authorComments = json(getAs(author, commentsPath).andExpect(status().isOk()));
        assertThat(authorComments.get("items")).hasSize(1);
        assertThat(authorComments.get("items").get(0).get("body").asText())
                .isEqualTo("edited after unfriend");
        assertThat(reaction(authorComments.get("items").get(0), "\uD83D\uDC4D").get("count").asInt())
                .isEqualTo(1);
        deleteAs(viewer, commentPath).andExpect(status().isNoContent());
        assertThat(json(getAs(author, postPath).andExpect(status().isOk()))
                .get("commentCount").asInt()).isZero();
    }

    // ----------------------------------------------------------------- reports

    @Test
    public void reportingAPostSnapshotsItsBody() throws Exception {
        Actor author = newUser("Reported Author");
        Actor reporter = newUser("Reporter");
        UUID postId = createPostId(author, "something rude");

        JsonNode report = json(postAs(reporter, "/api/v1/reports", Map.of(
                "targetType", "POST",
                "targetId", postId.toString(),
                "reason", "HARASSMENT",
                "details", "please look"))
                .andExpect(status().isCreated()));

        assertThat(report.get("targetType").asText()).isEqualTo("POST");
        assertThat(report.get("messageSnapshot").asText()).isEqualTo("something rude");
        assertThat(countRows(
                "SELECT count(*) FROM reports WHERE target_id = ? AND target_type = 'POST'",
                postId)).isEqualTo(1);
    }

    @Test
    public void reportingACommentSnapshotsItsBody() throws Exception {
        Actor author = newUser("Comment Report Host");
        Actor reporter = newUser("Comment Reporter");
        UUID postId = createPostId(author, "host post");
        JsonNode comment = json(postAs(author, "/api/v1/feed/posts/" + postId + "/comments",
                Map.of("body", "rude comment", "clientCommentId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated()));

        JsonNode report = json(postAs(reporter, "/api/v1/reports", Map.of(
                "targetType", "COMMENT",
                "targetId", comment.get("id").asText(),
                "reason", "SPAM"))
                .andExpect(status().isCreated()));

        assertThat(report.get("messageSnapshot").asText()).isEqualTo("rude comment");
    }

    @Test
    public void reportingADeletedPostIsNotFound() throws Exception {
        Actor author = newUser("Deleted Report Author");
        Actor reporter = newUser("Late Reporter");
        UUID postId = createPostId(author, "was here");
        deleteAs(author, "/api/v1/feed/posts/" + postId).andExpect(status().isNoContent());

        postAs(reporter, "/api/v1/reports", Map.of(
                "targetType", "POST",
                "targetId", postId.toString(),
                "reason", "SPAM"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("POST_NOT_FOUND"));
    }

    @Test
    public void reportingACommentOnAPostWhoseAuthorBlockedTheReporterIsNotFound() throws Exception {
        Actor author = newUser("Blocking Post Author");
        Actor commenter = newUser("Third Party Commenter");
        Actor reporter = newUser("Blocked Reporter");
        UUID postId = createPostId(author, "author's post");
        JsonNode comment = json(postAs(commenter, "/api/v1/feed/posts/" + postId + "/comments",
                Map.of("body", "third party comment", "clientCommentId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated()));
        postAs(author, "/api/v1/users/" + reporter.id() + "/block", null)
                .andExpect(status().is2xxSuccessful());

        getAs(reporter, "/api/v1/feed/posts/" + postId + "/comments")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("POST_NOT_FOUND"));

        postAs(reporter, "/api/v1/reports", Map.of(
                "targetType", "COMMENT",
                "targetId", comment.get("id").asText(),
                "reason", "SPAM"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("COMMENT_NOT_FOUND"));
    }

    @Test
    public void reportingACommentOnAPostByADeletedAuthorIsNotFound() throws Exception {
        Actor author = newUser("Deleted Post Author");
        Actor commenter = newUser("Surviving Commenter");
        Actor reporter = newUser("Late Reporter");
        UUID postId = createPostId(author, "doomed post");
        JsonNode comment = json(postAs(commenter, "/api/v1/feed/posts/" + postId + "/comments",
                Map.of("body", "comment on a doomed post",
                        "clientCommentId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated()));
        jdbcTemplate.update("UPDATE users SET deleted_at = now() WHERE id = ?", author.id());

        getAs(reporter, "/api/v1/feed/posts/" + postId + "/comments")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("POST_NOT_FOUND"));

        postAs(reporter, "/api/v1/reports", Map.of(
                "targetType", "COMMENT",
                "targetId", comment.get("id").asText(),
                "reason", "SPAM"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("COMMENT_NOT_FOUND"));
    }

    // ------------------------------------------------------------------ images

    @Test
    public void feedImageIsServedOnlyThroughTheFeed() throws Exception {
        Actor author = newUser("Image Author");
        Actor reader = newUser("Image Reader");

        MvcResult upload = mockMvc.perform(multipart("/api/v1/feed/images")
                        .file(new MockMultipartFile("file", "photo.png", "image/png", PNG_BYTES))
                        .param("width", "16")
                        .param("height", "16")
                        .header("Authorization", bearer(author)))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode image = json(upload);
        String imageId = image.get("imageId").asText();
        assertThat(image.get("mimeType").asText()).isEqualTo("image/png");
        assertThat(image.get("url").asText()).isEqualTo("/api/v1/feed/images/" + imageId);
        assertThat(image.get("width").asInt()).isEqualTo(16);

        getAs(author, "/api/v1/feed/images/" + imageId).andExpect(status().isOk());
        getAs(reader, "/api/v1/feed/images/" + imageId).andExpect(status().isNotFound());

        UUID postId = UUID.fromString(json(postAs(author, "/api/v1/feed/posts", Map.of(
                "body", "with a picture",
                "imageId", imageId,
                "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated())).get("id").asText());

        getAs(reader, "/api/v1/feed/images/" + imageId)
                .andExpect(status().isOk())
                .andExpect(result -> assertThat(result.getResponse().getContentType())
                        .isEqualTo("image/png"));

        String storageKey = jdbcTemplate.queryForObject(
                "SELECT storage_key FROM public_images WHERE id = ?", String.class,
                UUID.fromString(imageId));
        getAs(reader, "/api/v1/files/" + storageKey).andExpect(status().isOk());

        deleteAs(author, "/api/v1/feed/posts/" + postId).andExpect(status().isNoContent());

        getAs(reader, "/api/v1/feed/images/" + imageId).andExpect(status().isNotFound());
        getAs(reader, "/api/v1/files/" + storageKey)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("FILE_NOT_FOUND"));
    }

    @Test
    public void feedImageUploadRejectsANonImage() throws Exception {
        Actor author = newUser("Bad Uploader");

        mockMvc.perform(multipart("/api/v1/feed/images")
                        .file(new MockMultipartFile("file", "evil.png", "image/png",
                                hex("4D5A90000300000004000000FFFF0000")))
                        .header("Authorization", bearer(author)))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.error.code").value("MIME_NOT_ALLOWED"));
    }

    @Test
    public void postRateLimitStopsTheFourthPostInAMinute() throws Exception {
        Actor author = newUser("Chatty Author");
        for (int index = 0; index < 3; index++) {
            createPost(author, "post " + index);
        }

        postAs(author, "/api/v1/feed/posts", Map.of(
                "body", "one too many", "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"));
    }

    @Test
    public void rejectedPostsDoNotBurnThePerMinuteLimit() throws Exception {
        Actor author = newUser("Sloppy Author");

        // Neither text nor an image, and images the author does not own: all
        // rejected by the service after the request passed bean validation.
        postAs(author, "/api/v1/feed/posts",
                Map.of("clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        postAs(author, "/api/v1/feed/posts", Map.of(
                "body", "hi", "imageId", UUID.randomUUID().toString(),
                "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        postAs(author, "/api/v1/feed/posts", Map.of(
                "body", "hi", "imageId", UUID.randomUUID().toString(),
                "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        postAs(author, "/api/v1/feed/posts", Map.of(
                "body", "valid after the rejections", "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated());
    }

    @Test
    public void rejectedCommentsDoNotBurnThePerMinuteLimit() throws Exception {
        Actor author = newUser("Quiet Host");
        Actor commenter = newUser("Noisy Commenter");
        UUID postId = createPostId(author, "host post");
        String commentsPath = "/api/v1/feed/posts/" + postId + "/comments";

        for (int index = 0; index < 10; index++) {
            postAs(commenter, "/api/v1/feed/posts/" + UUID.randomUUID() + "/comments",
                    Map.of("body", "hi", "clientCommentId", UUID.randomUUID().toString()))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error.code").value("POST_NOT_FOUND"));
        }

        postAs(commenter, commentsPath, Map.of(
                "body", "valid after the rejections", "clientCommentId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated());
    }

    @Test
    public void reactionsOnAnInvisiblePostDoNotBurnThePerMinuteLimit() throws Exception {
        Actor author = newUser("Quiet Post Host");
        Actor reactor = newUser("Impatient Reactor");
        UUID postId = createPostId(author, "react target");
        String missingPost = "/api/v1/feed/posts/" + UUID.randomUUID() + "/reactions/\uD83D\uDC4D";

        for (int index = 0; index < 60; index++) {
            putAs(reactor, missingPost).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error.code").value("POST_NOT_FOUND"));
        }

        putAs(reactor, "/api/v1/feed/posts/" + postId + "/reactions/\uD83D\uDC4D")
                .andExpect(status().isOk());
    }

    @Test
    public void invalidEmojiReactionsDoNotBurnThePerMinuteLimit() throws Exception {
        Actor author = newUser("Emoji Host");
        Actor reactor = newUser("Long Emoji Reactor");
        UUID postId = createPostId(author, "emoji target");
        String path = "/api/v1/feed/posts/" + postId + "/reactions/";

        for (int index = 0; index < 60; index++) {
            putAs(reactor, path + "x".repeat(17)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        }

        putAs(reactor, path + "\uD83D\uDC4D").andExpect(status().isOk());
    }

    @Test
    public void feedImageUploadIsRateLimitedPerUser() throws Exception {
        Actor author = newUser("Frequent Uploader");
        for (int index = 0; index < 10; index++) {
            uploadImage(author).andExpect(status().isCreated());
        }

        uploadImage(author)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"));
    }

    @Test
    public void invalidImageUploadsDoNotBurnThePerMinuteLimit() throws Exception {
        Actor author = newUser("Sloppy Uploader");

        // Rejected uploads: non-image bytes, an empty file, absurd dimensions.
        for (int index = 0; index < 5; index++) {
            mockMvc.perform(multipart("/api/v1/feed/images")
                            .file(new MockMultipartFile("file", "evil.png", "image/png",
                                    hex("4D5A90000300000004000000FFFF0000")))
                            .header("Authorization", bearer(author)))
                    .andExpect(status().isUnsupportedMediaType())
                    .andExpect(jsonPath("$.error.code").value("MIME_NOT_ALLOWED"));
            mockMvc.perform(multipart("/api/v1/feed/images")
                            .file(new MockMultipartFile("file", "empty.png", "image/png", new byte[0]))
                            .header("Authorization", bearer(author)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        }
        mockMvc.perform(multipart("/api/v1/feed/images")
                        .file(new MockMultipartFile("file", "photo.png", "image/png", PNG_BYTES))
                        .param("width", "20000")
                        .header("Authorization", bearer(author)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        // A valid upload still succeeds right after the rejections: under the
        // old pre-validation quota order these ten rejections would have
        // drained the minute bucket and this upload would be 429.
        uploadImage(author).andExpect(status().isCreated());

        // Exactly one token was spent — by the valid upload alone.
        String bucket = "feed:image:minute:" + author.id();
        int remaining = 0;
        while (rateLimitService.tryConsume(bucket, FeedImageService.IMAGES_PER_MINUTE,
                Duration.ofMinutes(1)).allowed()) {
            remaining++;
        }
        assertThat(remaining).isEqualTo(FeedImageService.IMAGES_PER_MINUTE - 1);
    }

    @Test
    public void feedImageUploadIsCappedWhenUnboundUploadsAccumulate() throws Exception {
        Actor author = newUser("Hoarding Uploader");
        for (int index = 0; index < 20; index++) {
            jdbcTemplate.update("""
                    INSERT INTO public_images
                        (id, owner_id, storage_key, mime_type, size_bytes, created_at)
                    VALUES (?, ?, ?, 'image/png', 10, now())
                    """, UUID.randomUUID(), author.id(), "it/" + UUID.randomUUID());
        }

        uploadImage(author)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"));
    }

    private ResultActions uploadImage(Actor uploader) throws Exception {
        return mockMvc.perform(multipart("/api/v1/feed/images")
                .file(new MockMultipartFile("file", "photo.png", "image/png", PNG_BYTES))
                .header("Authorization", bearer(uploader)));
    }

    @Test
    public void reportingAnImageOnlyPostIsAcceptedWithANullSnapshot() throws Exception {
        Actor author = newUser("Image Poster");
        Actor reporter = newUser("Image Reporter");
        UUID imageId = UUID.fromString(json(uploadImage(author)
                        .andExpect(status().isCreated()).andReturn())
                .get("imageId").asText());
        String postId = json(postAs(author, "/api/v1/feed/posts", Map.of(
                        "imageId", imageId.toString(),
                        "clientPostId", UUID.randomUUID().toString()))
                        .andExpect(status().isCreated()).andReturn())
                .get("id").asText();

        postAs(reporter, "/api/v1/reports", Map.of(
                        "targetType", "POST", "targetId", postId, "reason", "OTHER"))
                .andExpect(status().isCreated());
    }

    @Test
    public void replayedClientPostIdWithAnImageReturnsTheStoredRow() throws Exception {
        Actor author = newUser("Retrying Poster");
        UUID imageId = UUID.fromString(json(uploadImage(author)
                        .andExpect(status().isCreated()).andReturn())
                .get("imageId").asText());
        UUID clientPostId = UUID.randomUUID();
        Map<String, String> payload = Map.of(
                "body", "photo post", "imageId", imageId.toString(),
                "clientPostId", clientPostId.toString());
        String postId = json(postAs(author, "/api/v1/feed/posts", payload)
                        .andExpect(status().isCreated()).andReturn())
                .get("id").asText();

        postAs(author, "/api/v1/feed/posts", payload)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(postId));
    }

    @Test
    public void aUserHoldsAtMostOneReactionAndSwitchingReplacesThePreviousEmoji() throws Exception {
        Actor author = newUser("Post Host");
        Actor reactor = newUser("Switching Reactor");
        Actor peer = newUser("Peer Reactor");
        UUID postId = createPostId(author, "one reaction per user");
        String path = "/api/v1/feed/posts/" + postId + "/reactions/";

        putAs(reactor, path + "👍").andExpect(status().isOk());
        JsonNode beforeSwitch = json(putAs(peer, path + "👍").andExpect(status().isOk()));
        assertThat(reaction(beforeSwitch, "👍").get("count").asInt()).isEqualTo(2);

        // The reactor switches to a heart: their thumbs-up row is replaced,
        // decrementing the aggregate count instead of adding a second row.
        JsonNode switched = json(putAs(reactor, path + "❤️").andExpect(status().isOk()));
        assertThat(switched.get("reactions")).hasSize(2);
        assertThat(reaction(switched, "👍").get("count").asInt()).isEqualTo(1);
        assertThat(reaction(switched, "👍").get("mine").asBoolean()).isFalse();
        assertThat(reaction(switched, "❤️").get("count").asInt()).isEqualTo(1);
        assertThat(reaction(switched, "❤️").get("mine").asBoolean()).isTrue();
        assertThat(countRows(
                "SELECT count(*) FROM public_post_reactions WHERE post_id = ? AND user_id = ?",
                postId, reactor.id())).isEqualTo(1);

        // Re-adding the active emoji is an idempotent no-op.
        JsonNode replayed = json(putAs(reactor, path + "❤️").andExpect(status().isOk()));
        assertThat(replayed.get("reactions")).hasSize(2);
        assertThat(reaction(replayed, "❤️").get("count").asInt()).isEqualTo(1);
        assertThat(reaction(replayed, "❤️").get("mine").asBoolean()).isTrue();

        // Deleting a reaction the caller no longer holds does not remove the
        // new one; deleting the active emoji clears the reaction.
        JsonNode staleDelete = json(deleteAs(reactor, path + "👍").andExpect(status().isOk()));
        assertThat(reaction(staleDelete, "❤️").get("count").asInt()).isEqualTo(1);
        assertThat(reaction(staleDelete, "❤️").get("mine").asBoolean()).isTrue();
        assertThat(countRows(
                "SELECT count(*) FROM public_post_reactions WHERE post_id = ? AND user_id = ?",
                postId, reactor.id())).isEqualTo(1);

        JsonNode removed = json(deleteAs(reactor, path + "❤️").andExpect(status().isOk()));
        assertThat(removed.get("reactions")).hasSize(1);
        assertThat(reaction(removed, "👍").get("count").asInt()).isEqualTo(1);
        assertThat(reaction(removed, "👍").get("mine").asBoolean()).isFalse();
        assertThat(countRows(
                "SELECT count(*) FROM public_post_reactions WHERE post_id = ? AND user_id = ?",
                postId, reactor.id())).isZero();
    }

    @Test
    public void deletingAPostWhoseAuthorBlockedYouIsNotFound() throws Exception {
        Actor author = newUser("Blocking Author");
        Actor viewer = newUser("Blocked Deleter");
        UUID postId = createPostId(author, "blocked content");
        postAs(viewer, "/api/v1/users/" + author.id() + "/block", null)
                .andExpect(status().isNoContent());

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/v1/feed/posts/" + postId)
                        .header("Authorization", bearer(viewer)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("POST_NOT_FOUND"));
    }

    @Test
    public void feedImageUploadRejectsAbsurdDimensions() throws Exception {
        Actor author = newUser("Dimension Cheater");

        mockMvc.perform(multipart("/api/v1/feed/images")
                        .file(new MockMultipartFile("file", "photo.png", "image/png", PNG_BYTES))
                        .param("width", "20000").param("height", "4")
                        .header("Authorization", bearer(author)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
    }
    // ------------------------------------------------------------------ videos

    // feed_video_h264_64x48.mp4 is a synthetic one-second solid-color clip with
    // no real content, regenerated deterministically with:
    //   ffmpeg -y -f lavfi -i color=c=0x336699:s=64x48:d=1:r=10 -an -c:v libx264
    //       -pix_fmt yuv420p -movflags +faststart -frames:v 10 feed_video_h264_64x48.mp4
    private static byte[] videoBytes() {
        try (java.io.InputStream in = FeedFlowIT.class.getResourceAsStream("/fixtures/feed_video_h264_64x48.mp4")) {
            if (in == null) {
                throw new IllegalStateException("feed video fixture missing");
            }
            return in.readAllBytes();
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("Could not read feed video fixture", failure);
        }
    }

    private ResultActions uploadVideo(Actor uploader) throws Exception {
        return mockMvc.perform(multipart("/api/social/v1/videos")
                .file(new MockMultipartFile("file", "clip.mp4", "video/mp4", videoBytes()))
                .header("Authorization", bearer(uploader)));
    }

    private UUID uploadVideoId(Actor uploader) throws Exception {
        return UUID.fromString(json(uploadVideo(uploader)
                .andExpect(status().isCreated()).andReturn()).get("videoId").asText());
    }

    @Test
    public void videoUploadPostAndPlaybackFollowTheFeedRules() throws Exception {
        Actor author = newUser("Video Author");
        Actor reader = newUser("Video Reader");

        MvcResult upload = uploadVideo(author).andExpect(status().isCreated()).andReturn();
        JsonNode asset = json(upload);
        String videoId = asset.get("videoId").asText();
        assertThat(asset.has("imageId")).isFalse();
        assertThat(asset.get("mimeType").asText()).isEqualTo("video/mp4");
        assertThat(asset.get("url").asText()).isEqualTo("/api/v1/feed/videos/" + videoId);

        // Unbound: the owner can read it back, nobody else can.
        getAs(author, "/api/social/v1/videos/" + videoId).andExpect(status().isOk());
        getAs(reader, "/api/social/v1/videos/" + videoId).andExpect(status().isNotFound());

        String clientPostId = UUID.randomUUID().toString();
        java.util.Map<String, String> payload = java.util.Map.of(
                "body", "watch this",
                "videoId", videoId,
                "clientPostId", clientPostId);
        JsonNode created = json(postAs(author, "/api/social/v1/posts", payload)
                .andExpect(status().isCreated()).andReturn());
        String postId = created.get("id").asText();
        assertThat(created.get("video").get("url").asText())
                .isEqualTo("/api/v1/feed/videos/" + videoId);
        assertThat(created.get("video").get("mimeType").asText()).isEqualTo("video/mp4");
        assertThat(created.path("video").path("durationMs").asInt()).isEqualTo(1000);
        assertThat(created.get("image").isNull()).isTrue();
        assertThat(created.get("body").asText()).isEqualTo("watch this");

        // An idempotent replay returns the same row with the same video.
        JsonNode replay = json(postAs(author, "/api/social/v1/posts", payload)
                .andExpect(status().isOk()).andReturn());
        assertThat(replay.get("id").asText()).isEqualTo(postId);
        assertThat(countRows("SELECT count(*) FROM public_posts")).isEqualTo(1);

        // The reader sees the caption and the canonical video but no image.
        JsonNode feedPage = feed(reader, "?limit=5");
        JsonNode item = feedPage.get("items").get(0);
        assertThat(item.get("body").asText()).isEqualTo("watch this");
        assertThat(item.get("image").isNull()).isTrue();
        assertThat(item.get("video").get("url").asText())
                .isEqualTo("/api/v1/feed/videos/" + videoId);

        // Authenticated playback: exact bytes, video MIME, private immutable cache-control (P2).
        getAs(reader, "/api/social/v1/videos/" + videoId)
                .andExpect(status().isOk())
                .andExpect(result -> {
                    assertThat(result.getResponse().getContentType()).isEqualTo("video/mp4");
                    assertThat(result.getResponse().getContentAsByteArray())
                            .isEqualTo(videoBytes());
                    assertThat(result.getResponse().getHeader("Cache-Control"))
                            .contains("max-age=604800")
                            .contains("private");
                    assertThat(result.getResponse().getHeader("X-Content-Type-Options"))
                            .isEqualTo("nosniff");
                    assertThat(result.getResponse().getHeader("Content-Length"))
                            .isEqualTo(String.valueOf(videoBytes().length));
                });

        // The image route refuses the same id and vice versa.
        getAs(reader, "/api/v1/feed/images/" + videoId).andExpect(status().isNotFound());

        // A block makes the video invisible again.
        postAs(reader, "/api/v1/users/" + author.id() + "/block", null)
                .andExpect(status().isNoContent());
        getAs(reader, "/api/social/v1/videos/" + videoId).andExpect(status().isNotFound());

        // Anonymous callers never read a video.
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/social/v1/videos/" + videoId))
                .andExpect(status().isUnauthorized());

        // Once the author deletes the post, a second independent reader who
        // could play it before loses access with the same 404.
        Actor secondReader = newUser("Second Video Reader");
        getAs(secondReader, "/api/social/v1/videos/" + videoId).andExpect(status().isOk());
        deleteAs(author, "/api/v1/feed/posts/" + postId).andExpect(status().isNoContent());
        getAs(secondReader, "/api/social/v1/videos/" + videoId).andExpect(status().isNotFound());
    }

    @Test
    public void shortVideosFilterBeforePagingAndUseTheSameVisibilityOnBothRoutes() throws Exception {
        Actor author = newUser("Short Video Author");
        Actor other = newUser("Other Video Author");
        Actor reader = newUser("Short Video Reader");

        String first = videoPost(author, uploadVideoId(author), "Older clip");
        createPost(author, "Text between clips");
        UUID longVideo = uploadVideoId(other);
        jdbcTemplate.update("UPDATE public_images SET video_duration_ms = 90001 WHERE id = ?", longVideo);
        String longPost = videoPost(other, longVideo, "Long video");
        String second = videoPost(author, uploadVideoId(author), "Newer clip");
        String hidden = videoPost(other, uploadVideoId(other), "Hidden clip");
        jdbcTemplate.update("UPDATE public_posts SET hidden_at = now() WHERE id = ?", UUID.fromString(hidden));

        mockMvc.perform(get("/api/social/v1/posts?media=SHORT_VIDEO")).andExpect(status().isUnauthorized());
        JsonNode firstPage = feed(reader, "?media=SHORT_VIDEO&limit=1");
        assertThat(ids(firstPage)).containsExactly(second);
        String cursor = firstPage.path("nextCursor").asText();
        assertThat(cursor).isNotBlank();
        JsonNode secondPage = json(mockMvc.perform(get("/api/social/v1/posts")
                        .param("media", "SHORT_VIDEO").param("limit", "1").param("cursor", cursor)
                        .header("Authorization", bearer(reader))).andExpect(status().isOk()));
        assertThat(ids(secondPage)).containsExactly(first);
        assertThat(secondPage.path("nextCursor").isNull()).isTrue();
        assertThat(ids(feed(reader, "?limit=20"))).contains(longPost, first, second).doesNotContain(hidden);

        postAs(author, "/api/v1/users/" + reader.id() + "/block", null).andExpect(status().isNoContent());
        assertThat(ids(feed(reader, "?media=SHORT_VIDEO"))).isEmpty();
        getAs(reader, "/api/social/v1/posts/" + second).andExpect(status().isNotFound());
    }

    private String videoPost(Actor owner, UUID videoId, String caption) throws Exception {
        return json(postAs(owner, "/api/social/v1/posts", Map.of("body", caption, "videoId", videoId.toString(),
                "clientPostId", UUID.randomUUID().toString())).andExpect(status().isCreated())).path("id").asText();
    }

    @Test
    public void imageAndVideoRoutesAreMutuallyExclusive() throws Exception {
        Actor author = newUser("Mixed Media Author");
        UUID imageId = UUID.fromString(json(uploadImage(author)
                .andExpect(status().isCreated()).andReturn()).get("imageId").asText());

        getAs(author, "/api/social/v1/videos/" + imageId).andExpect(status().isNotFound());
    }

    @Test
    public void videoPostNeedsACaptionAndCannotCarryAnImage() throws Exception {
        Actor author = newUser("Captionless Author");
        String videoId = uploadVideoId(author).toString();
        UUID imageId = UUID.fromString(json(uploadImage(author)
                .andExpect(status().isCreated()).andReturn()).get("imageId").asText());

        postAs(author, "/api/v1/feed/posts", java.util.Map.of(
                "videoId", videoId, "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        postAs(author, "/api/v1/feed/posts", java.util.Map.of(
                "body", "both kinds", "videoId", videoId, "imageId", imageId.toString(),
                "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
    }

    @Test
    public void videoPostRejectsAnotherUsersUploadAndTypeConfusion() throws Exception {
        Actor author = newUser("Video Owner");
        Actor other = newUser("Video Borrower");
        String videoId = uploadVideoId(author).toString();
        UUID imageId = UUID.fromString(json(uploadImage(other)
                .andExpect(status().isCreated()).andReturn()).get("imageId").asText());

        // Another user's video cannot be attached.
        postAs(other, "/api/v1/feed/posts", java.util.Map.of(
                "body", "not mine", "videoId", videoId,
                "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        // A still image is not a videoId, even when it is the caller's own.
        postAs(other, "/api/v1/feed/posts", java.util.Map.of(
                "body", "type confusion", "videoId", imageId.toString(),
                "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        // And a video is not an imageId.
        String ownVideoId = uploadVideoId(other).toString();
        postAs(other, "/api/v1/feed/posts", java.util.Map.of(
                "body", "type confusion", "imageId", ownVideoId,
                "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
    }

    @Test
    public void videoUploadRejectsAudioOnlyBrandOnlyAndOversizedFiles() throws Exception {
        Actor author = newUser("Bad Video Uploader");

        byte[] audioOnly;
        try (java.io.InputStream in = FeedFlowIT.class.getResourceAsStream("/fixtures/voice_aac_isom_faststart.m4a")) {
            audioOnly = in.readAllBytes();
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("Could not read voice fixture", failure);
        }
        mockMvc.perform(multipart("/api/social/v1/videos")
                        .file(new MockMultipartFile("file", "voice.mp4", "video/mp4", audioOnly))
                        .header("Authorization", bearer(author)))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.error.code").value("MIME_NOT_ALLOWED"));

        // A bare ftyp brand with no moov box at all is not a video.
        byte[] brandOnly = hex("000000186674797069736F6D0000020069736F6D617631");
        mockMvc.perform(multipart("/api/social/v1/videos")
                        .file(new MockMultipartFile("file", "brand.mp4", "video/mp4", brandOnly))
                        .header("Authorization", bearer(author)))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.error.code").value("MIME_NOT_ALLOWED"));

        // One byte over the 4 MiB video ceiling, rejected before sniffing.
        byte[] oversized = new byte[(int) (FeedImageService.MAX_VIDEO_BYTES + 1)];
        mockMvc.perform(multipart("/api/social/v1/videos")
                        .file(new MockMultipartFile("file", "huge.mp4", "video/mp4", oversized))
                        .header("Authorization", bearer(author)))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.error.code").value("FILE_TOO_LARGE"));

        // Rejections never burned the upload quota: a valid video still passes.
        uploadVideo(author).andExpect(status().isCreated());
    }

    // ------------------------------------------- hardening & new social APIs

    @Test
    public void deletingOrEditingCommentOnBlockedOrDeletedParentPostIsNotFound() throws Exception {
        Actor postAuthor = newUser("Parent Host");
        Actor commenter = newUser("Thread Commenter");
        Actor blockedReader = newUser("Blocked Comment Deleter");

        UUID blockedPostId = createPostId(postAuthor, "post before block");
        UUID commentOnBlockedPost = UUID.fromString(json(postAs(commenter,
                "/api/v1/feed/posts/" + blockedPostId + "/comments",
                Map.of("body", "visible comment", "clientCommentId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated())).get("id").asText());
        postAs(postAuthor, "/api/v1/users/" + blockedReader.id() + "/block", null)
                .andExpect(status().isNoContent());

        // Parent post is invisible to blockedReader: must be 404, never 403.
        deleteAs(blockedReader, "/api/v1/feed/comments/" + commentOnBlockedPost)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("COMMENT_NOT_FOUND"));

        // Deleting the parent post makes the comment 404 for both others and its author.
        UUID doomedPostId = createPostId(postAuthor, "post to delete");
        UUID commentOnDeletedPost = UUID.fromString(json(postAs(commenter,
                "/api/v1/feed/posts/" + doomedPostId + "/comments",
                Map.of("body", "orphaned", "clientCommentId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated())).get("id").asText());
        deleteAs(postAuthor, "/api/v1/feed/posts/" + doomedPostId).andExpect(status().isNoContent());

        deleteAs(blockedReader, "/api/v1/feed/comments/" + commentOnDeletedPost)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("COMMENT_NOT_FOUND"));
        deleteAs(commenter, "/api/v1/feed/comments/" + commentOnDeletedPost)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("COMMENT_NOT_FOUND"));
        patchAs(commenter, "/api/v1/feed/comments/" + commentOnDeletedPost, Map.of("body", "edit"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("COMMENT_NOT_FOUND"));

        // Soft-deleting the post author also hides comments from delete/edit probes.
        Actor doomedAuthor = newUser("Soon Deleted Post Author");
        UUID authoredPostId = createPostId(doomedAuthor, "vanishing author post");
        UUID commentOnDeletedAuthorPost = UUID.fromString(json(postAs(commenter,
                "/api/v1/feed/posts/" + authoredPostId + "/comments",
                Map.of("body", "still here?", "clientCommentId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated())).get("id").asText());
        jdbcTemplate.update("UPDATE users SET deleted_at = now() WHERE id = ?", doomedAuthor.id());

        deleteAs(blockedReader, "/api/v1/feed/comments/" + commentOnDeletedAuthorPost)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("COMMENT_NOT_FOUND"));
    }

    @Test
    public void ownerCannotReadBoundMediaAfterPostIsDeleted() throws Exception {
        Actor author = newUser("Bound Media Owner");

        UUID imageId = UUID.fromString(json(uploadImage(author)
                .andExpect(status().isCreated())).get("imageId").asText());
        UUID videoId = uploadVideoId(author);
        String imageKey = jdbcTemplate.queryForObject(
                "SELECT storage_key FROM public_images WHERE id = ?", String.class, imageId);
        String videoKey = jdbcTemplate.queryForObject(
                "SELECT storage_key FROM public_images WHERE id = ?", String.class, videoId);

        // Unbound assets stay readable by the owner.
        getAs(author, "/api/v1/feed/images/" + imageId).andExpect(status().isOk());
        getAs(author, "/api/social/v1/videos/" + videoId).andExpect(status().isOk());

        UUID imagePostId = UUID.fromString(json(postAs(author, "/api/v1/feed/posts", Map.of(
                "body", "photo", "imageId", imageId.toString(),
                "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated())).get("id").asText());
        UUID videoPostId = UUID.fromString(json(postAs(author, "/api/social/v1/posts", Map.of(
                "body", "clip", "videoId", videoId.toString(),
                "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated())).get("id").asText());

        deleteAs(author, "/api/v1/feed/posts/" + imagePostId).andExpect(status().isNoContent());
        deleteAs(author, "/api/v1/feed/posts/" + videoPostId).andExpect(status().isNoContent());

        // Bound media of a deleted post is 404 even to the owner across all endpoints.
        getAs(author, "/api/v1/feed/images/" + imageId).andExpect(status().isNotFound());
        getAs(author, "/api/social/v1/images/" + imageId).andExpect(status().isNotFound());
        getAs(author, "/api/v1/files/" + imageKey).andExpect(status().isNotFound());
        getAs(author, "/api/v1/feed/videos/" + videoId).andExpect(status().isNotFound());
        getAs(author, "/api/social/v1/videos/" + videoId).andExpect(status().isNotFound());
        getAs(author, "/api/v1/files/" + videoKey).andExpect(status().isNotFound());
    }

    @Test
    public void deadPostReplayDoesNotBurnQuotaAndBoundVideoReportsVideoId() throws Exception {
        Actor author = newUser("Dead Post Replay Author");
        UUID imageId = UUID.fromString(json(uploadImage(author)
                .andExpect(status().isCreated())).get("imageId").asText());
        UUID imageClientPostId = UUID.randomUUID();
        Map<String, String> imagePayload = Map.of(
                "body", "deleted image post",
                "imageId", imageId.toString(),
                "clientPostId", imageClientPostId.toString());
        UUID imagePostId = UUID.fromString(json(postAs(author, "/api/v1/feed/posts", imagePayload)
                .andExpect(status().isCreated())).get("id").asText());
        deleteAs(author, "/api/v1/feed/posts/" + imagePostId).andExpect(status().isNoContent());

        // Replaying the deleted image post returns 404 (not "already attached") and burns 0 quota.
        for (int i = 0; i < 4; i++) {
            postAs(author, "/api/v1/feed/posts", imagePayload)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error.code").value("POST_NOT_FOUND"));
        }

        // Reusing an already-bound videoId with a fresh clientPostId says videoId, not imageId.
        UUID videoId = uploadVideoId(author);
        postAs(author, "/api/v1/feed/posts", Map.of(
                "body", "first video", "videoId", videoId.toString(),
                "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated());
        postAs(author, "/api/v1/feed/posts", Map.of(
                "body", "second video", "videoId", videoId.toString(),
                "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.error.message").value("videoId is already attached to a post"));

        // Exactly 2 posts were created; the 4 dead replays and 1 validation rejection burned 0 tokens.
        String bucket = "feed:post:minute:" + author.id();
        int remaining = 0;
        while (rateLimitService.tryConsume(bucket, FeedService.POSTS_PER_MINUTE,
                Duration.ofMinutes(1)).allowed()) {
            remaining++;
        }
        assertThat(remaining).isEqualTo(FeedService.POSTS_PER_MINUTE - 2);
    }

    @Test
    public void deadOrCrossPostCommentReplayDoesNotBurnQuotaOrLeak() throws Exception {
        Actor author = newUser("Comment Dead Replay Author");
        UUID post1 = createPostId(author, "post one");
        UUID post2 = createPostId(author, "post two");

        UUID deletedClientCommentId = UUID.randomUUID();
        Map<String, String> deletedPayload = Map.of(
                "body", "ephemeral", "clientCommentId", deletedClientCommentId.toString());
        UUID deletedCommentId = UUID.fromString(json(postAs(author,
                "/api/v1/feed/posts/" + post1 + "/comments", deletedPayload)
                .andExpect(status().isCreated())).get("id").asText());
        deleteAs(author, "/api/v1/feed/comments/" + deletedCommentId).andExpect(status().isNoContent());

        for (int i = 0; i < 11; i++) {
            postAs(author, "/api/v1/feed/posts/" + post1 + "/comments", deletedPayload)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error.code").value("COMMENT_NOT_FOUND"));
        }

        UUID liveClientCommentId = UUID.randomUUID();
        postAs(author, "/api/v1/feed/posts/" + post1 + "/comments", Map.of(
                "body", "post1 comment", "clientCommentId", liveClientCommentId.toString()))
                .andExpect(status().isCreated());

        // Reusing post1's clientCommentId on post2 must not return post1's comment or burn quota.
        postAs(author, "/api/v1/feed/posts/" + post2 + "/comments", Map.of(
                "body", "cross post", "clientCommentId", liveClientCommentId.toString()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("COMMENT_NOT_FOUND"));

        String bucket = "feed:comment:minute:" + author.id();
        int remaining = 0;
        while (rateLimitService.tryConsume(bucket, FeedService.COMMENTS_PER_MINUTE,
                Duration.ofMinutes(1)).allowed()) {
            remaining++;
        }
        assertThat(remaining).isEqualTo(FeedService.COMMENTS_PER_MINUTE - 2);
    }

    @Test
    public void duplicateAndMissingFilePartsAreRejectedOnFeedUploads() throws Exception {
        Actor author = newUser("Multipart Feed Author");

        for (String path : List.of("/api/v1/feed/images", "/api/social/v1/images")) {
            mockMvc.perform(multipart(path)
                            .file(new MockMultipartFile("file", "a.png", "image/png", PNG_BYTES))
                            .file(new MockMultipartFile("file", "b.png", "image/png", PNG_BYTES))
                            .header("Authorization", bearer(author)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
            mockMvc.perform(multipart(path).header("Authorization", bearer(author)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        }

        byte[] mp4 = videoBytes();
        for (String path : List.of("/api/v1/feed/videos", "/api/social/v1/videos")) {
            mockMvc.perform(multipart(path)
                            .file(new MockMultipartFile("file", "a.mp4", "video/mp4", mp4))
                            .file(new MockMultipartFile("file", "b.mp4", "video/mp4", mp4))
                            .header("Authorization", bearer(author)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
            mockMvc.perform(multipart(path).header("Authorization", bearer(author)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        }
    }

    @Test
    public void videoEndpointSupportsHttpRangeAndHeadRequests() throws Exception {
        Actor author = newUser("Range Video Author");
        Actor reader = newUser("Range Video Reader");
        UUID videoId = uploadVideoId(author);
        UUID postId = UUID.fromString(json(postAs(author, "/api/social/v1/posts", Map.of(
                "body", "range clip", "videoId", videoId.toString(),
                "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated())).get("id").asText());
        byte[] all = videoBytes();

        for (String path : List.of(
                "/api/v1/feed/videos/" + videoId,
                "/api/social/v1/videos/" + videoId)) {
            mockMvc.perform(get(path).header("Authorization", bearer(reader)))
                    .andExpect(status().isOk())
                    .andExpect(result -> {
                        assertThat(result.getResponse().getHeader("Accept-Ranges")).isEqualTo("bytes");
                        assertThat(result.getResponse().getContentLength()).isEqualTo(all.length);
                        assertThat(result.getResponse().getContentAsByteArray()).isEqualTo(all);
                    });

            mockMvc.perform(head(path).header("Authorization", bearer(reader)))
                    .andExpect(status().isOk())
                    .andExpect(result -> {
                        assertThat(result.getResponse().getHeader("Accept-Ranges")).isEqualTo("bytes");
                        assertThat(result.getResponse().getContentLength()).isEqualTo(all.length);
                    });

            mockMvc.perform(get(path)
                            .header("Authorization", bearer(reader))
                            .header("Range", "bytes=0-63"))
                    .andExpect(status().isPartialContent())
                    .andExpect(result -> {
                        assertThat(result.getResponse().getContentType()).isEqualTo("video/mp4");
                        assertThat(result.getResponse().getHeader("Accept-Ranges")).isEqualTo("bytes");
                        assertThat(result.getResponse().getHeader("Content-Range"))
                                .isEqualTo("bytes 0-63/" + all.length);
                        assertThat(result.getResponse().getContentLength()).isEqualTo(64);
                        assertThat(result.getResponse().getHeader("Cache-Control"))
                                .contains("max-age=604800");
                        assertThat(result.getResponse().getHeader("X-Content-Type-Options"))
                                .isEqualTo("nosniff");
                        assertThat(result.getResponse().getContentAsByteArray())
                                .isEqualTo(Arrays.copyOfRange(all, 0, 64));
                    });

            mockMvc.perform(get(path)
                            .header("Authorization", bearer(reader))
                            .header("Range", "bytes=-32"))
                    .andExpect(status().isPartialContent())
                    .andExpect(result -> {
                        int start = all.length - 32;
                        assertThat(result.getResponse().getHeader("Content-Range"))
                                .isEqualTo("bytes " + start + "-" + (all.length - 1) + "/" + all.length);
                        assertThat(result.getResponse().getContentLength()).isEqualTo(32);
                        assertThat(result.getResponse().getContentAsByteArray())
                                .isEqualTo(Arrays.copyOfRange(all, start, all.length));
                    });

            for (String badRange : List.of(
                    "bytes=" + all.length + "-",
                    "bytes=-0",
                    "bytes=20-10",
                    "bytes=abc-def")) {
                mockMvc.perform(get(path)
                                .header("Authorization", bearer(reader))
                                .header("Range", badRange))
                        .andExpect(status().isRequestedRangeNotSatisfiable())
                        .andExpect(jsonPath("$.error.code").value("RANGE_NOT_SATISFIABLE"))
                        .andExpect(result -> {
                            assertThat(result.getResponse().getHeader("Accept-Ranges"))
                                    .isEqualTo("bytes");
                            assertThat(result.getResponse().getHeader("Content-Range"))
                                    .isEqualTo("bytes */" + all.length);
                        });
            }
        }

        // Deleted post's video still answers 404 (not 416) even with a Range header.
        deleteAs(author, "/api/v1/feed/posts/" + postId).andExpect(status().isNoContent());
        mockMvc.perform(get("/api/social/v1/videos/" + videoId)
                        .header("Authorization", bearer(reader))
                        .header("Range", "bytes=999999-"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("FILE_NOT_FOUND"));
    }

    @Test
    public void editingPostsAndCommentsEnforcesOwnershipVisibilityValidationAndEditedAt() throws Exception {
        Actor author = newUser("Edit Author");
        Actor other = newUser("Edit Bystander");

        JsonNode createdPost = createPost(author, "initial post");
        assertThat(createdPost.get("editedAt").isNull()).isTrue();
        UUID postId = UUID.fromString(createdPost.get("id").asText());

        // Blank & over-limit rejected.
        patchAs(author, "/api/v1/feed/posts/" + postId, Map.of("body", "   "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        patchAs(author, "/api/v1/feed/posts/" + postId, Map.of("body", "x".repeat(1001)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        // Non-author gets 403 on visible post.
        patchAs(other, "/api/v1/feed/posts/" + postId, Map.of("body", "hijack"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));

        // Valid edit via legacy and canonical alias stamps editedAt and updates body.
        JsonNode editedPost = json(patchAs(author, "/api/social/v1/posts/" + postId,
                Map.of("body", "  edited post body  "))
                .andExpect(status().isOk()));
        assertThat(editedPost.get("body").asText()).isEqualTo("edited post body");
        assertThat(editedPost.get("editedAt").asText()).isNotBlank();
        assertThat(editedPost.get("createdAt").asText())
                .isEqualTo(createdPost.get("createdAt").asText());

        JsonNode fetchedPost = json(getAs(other, "/api/v1/feed/posts/" + postId)
                .andExpect(status().isOk()));
        assertThat(fetchedPost.get("body").asText()).isEqualTo("edited post body");
        assertThat(fetchedPost.get("editedAt").asText())
                .isEqualTo(editedPost.get("editedAt").asText());

        // Comment edit lifecycle.
        JsonNode createdComment = json(postAs(other,
                "/api/v1/feed/posts/" + postId + "/comments",
                Map.of("body", "initial comment", "clientCommentId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated()));
        assertThat(createdComment.get("editedAt").isNull()).isTrue();
        UUID commentId = UUID.fromString(createdComment.get("id").asText());

        patchAs(other, "/api/v1/feed/comments/" + commentId, Map.of("body", "   "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        patchAs(other, "/api/v1/feed/comments/" + commentId, Map.of("body", "y".repeat(501)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        patchAs(author, "/api/v1/feed/comments/" + commentId, Map.of("body", "not mine"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));

        JsonNode editedComment = json(patchAs(other, "/api/v1/feed/comments/" + commentId,
                Map.of("body", "  edited comment  "))
                .andExpect(status().isOk()));
        assertThat(editedComment.get("body").asText()).isEqualTo("edited comment");
        assertThat(editedComment.get("editedAt").asText()).isNotBlank();

        JsonNode editedCommentCanonical = json(patchAs(other, "/api/social/v1/comments/" + commentId,
                Map.of("body", "edited again"))
                .andExpect(status().isOk()));
        assertThat(editedCommentCanonical.get("body").asText()).isEqualTo("edited again");

        // Block hides parent post -> comment edit returns 404 COMMENT_NOT_FOUND, post edit 404.
        postAs(author, "/api/v1/users/" + other.id() + "/block", null)
                .andExpect(status().isNoContent());
        patchAs(other, "/api/v1/feed/comments/" + commentId, Map.of("body", "after block"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("COMMENT_NOT_FOUND"));
        deleteAs(other, "/api/v1/feed/comments/" + commentId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("COMMENT_NOT_FOUND"));
        patchAs(other, "/api/v1/feed/posts/" + postId, Map.of("body", "after block"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("POST_NOT_FOUND"));

        // Deleting post returns 404 on subsequent edit.
        deleteAs(author, "/api/v1/feed/posts/" + postId).andExpect(status().isNoContent());
        patchAs(author, "/api/v1/feed/posts/" + postId, Map.of("body", "after delete"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("POST_NOT_FOUND"));
    }

    @Test
    public void privateWallpaperIsScopedVersionedAndRemovable() throws Exception {
        Actor owner = newUser("Wallpaper Owner");
        Actor peer = newUser("Other Account");
        String path = "/api/v1/users/me/wallpaper";
        mockMvc.perform(get(path)).andExpect(status().isUnauthorized());
        var bytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(
                16, 12, java.awt.image.BufferedImage.TYPE_INT_RGB), "jpeg", bytes);
        bytes.write("private-metadata".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        JsonNode first = json(saveWallpaper(owner, Map.of("photo", bytes.toByteArray()))
                .andExpect(status().isOk()));
        assertThat(first.get("photo").binaryValue().length).isLessThan(bytes.size());
        String rev = first.get("revision").asText();
        getAs(peer, path).andExpect(jsonPath("$.photo").doesNotExist())
                .andExpect(jsonPath("$.revision").doesNotExist());
        getAs(peer, "/api/social/v1/authors/" + owner.id()).andExpect(jsonPath("$.wallpaper").doesNotExist());
        saveWallpaper(peer, Map.of("revision", rev)).andExpect(status().isConflict());
        saveWallpaper(owner, Map.of("preset", "mint")).andExpect(status().isConflict());
        getAs(owner, path).andExpect(jsonPath("$.revision").value(rev))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));
        JsonNode changed = json(saveWallpaper(owner, Map.of("revision", rev, "preset", "mint"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.photo").doesNotExist()));
        saveWallpaper(owner, Map.of("revision", rev)).andExpect(status().isConflict());
        saveWallpaper(owner, Map.of("revision", changed.get("revision").asText())).andExpect(status().isOk());
        getAs(owner, path).andExpect(jsonPath("$.revision").isString())
                .andExpect(jsonPath("$.preset").doesNotExist()).andExpect(jsonPath("$.photo").doesNotExist());
        saveWallpaper(owner, Map.of("photo", bytes.toByteArray())).andExpect(status().isConflict());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT photo IS NULL AND preset IS NULL FROM personal_wallpapers WHERE user_id=?",
                Boolean.class, owner.id())).isTrue();
    }

    private org.springframework.test.web.servlet.ResultActions saveWallpaper(Actor actor, Object data)
            throws Exception {
        return mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .put("/api/v1/users/me/wallpaper").header("Authorization", bearer(actor))
                .contentType("application/json").content(objectMapper.writeValueAsBytes(data)));
    }

    @Test
    public void profileCoverIsOwnerManagedAndVisibleToOtherViewersWithProfileAccess() throws Exception {
        Actor author = newUser("Cover Author");
        Actor viewer = newUser("Cover Viewer");
        String path = "/api/v1/users/me/cover";
        String profile = "/api/social/v1/authors/" + author.id();
        var bytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(
                32, 12, java.awt.image.BufferedImage.TYPE_INT_RGB), "jpeg", bytes);
        var file = new MockMultipartFile("file", "cover.jpg", "image/jpeg", bytes.toByteArray());
        mockMvc.perform(multipart(path).file(file)).andExpect(status().isUnauthorized());
        mockMvc.perform(multipart(path).file(file).file(file).header("Authorization", bearer(author)))
                .andExpect(status().isBadRequest());
        String first = json(mockMvc.perform(multipart(path).file(file).header("Authorization", bearer(author)))
                .andExpect(status().isOk())).get("coverUrl").asText();
        assertThat(first).startsWith("/api/v1/files/avatars/");
        getAs(author, "/api/v1/users/me").andExpect(jsonPath("$.coverUrl").value(first));
        getAs(viewer, profile).andExpect(jsonPath("$.coverUrl").value(first))
                .andExpect(jsonPath("$.email").doesNotExist());
        getAs(viewer, first).andExpect(status().isOk());
        deleteAs(viewer, path).andExpect(status().isNoContent());
        mockMvc.perform(multipart(path).file(new MockMultipartFile("file", "bad.jpg", "image/jpeg", PNG_BYTES))
                        .header("Authorization", bearer(author))).andExpect(status().is4xxClientError());
        getAs(viewer, profile).andExpect(jsonPath("$.coverUrl").value(first));
        String second = json(mockMvc.perform(multipart(path).file(file).header("Authorization", bearer(author)))
                .andExpect(status().isOk())).get("coverUrl").asText();
        assertThat(second).isNotEqualTo(first);
        getAs(viewer, first).andExpect(status().isNotFound());
        getAs(viewer, profile).andExpect(jsonPath("$.coverUrl").value(second));
        postAs(author, "/api/v1/users/" + viewer.id() + "/block", null).andExpect(status().isNoContent());
        getAs(viewer, profile).andExpect(status().isNotFound());
        deleteAs(author, path).andExpect(status().isNoContent());
        getAs(author, "/api/v1/users/me").andExpect(jsonPath("$.coverUrl").doesNotExist());
        getAs(author, second).andExpect(status().isNotFound());
    }

    @Test
    public void authorProfileCountsLivePostsAndRespectsBlocksAndDeletes() throws Exception {
        Actor author = newUser("Profile Author");
        Actor viewer = newUser("Profile Viewer");
        createPostId(author, "live one");
        createPostId(author, "live two");
        UUID deletedPostId = createPostId(author, "deleted three");
        deleteAs(author, "/api/v1/feed/posts/" + deletedPostId).andExpect(status().isNoContent());

        for (String path : List.of(
                "/api/v1/feed/authors/" + author.id(),
                "/api/social/v1/authors/" + author.id())) {
            JsonNode profile = json(getAs(viewer, path).andExpect(status().isOk()));
            assertThat(profile.get("userId").asText()).isEqualTo(author.id().toString());
            assertThat(profile.get("displayName").asText()).isEqualTo("Profile Author");
            assertThat(profile.get("postCount").asLong()).isEqualTo(2L);
        }

        getAs(viewer, "/api/v1/feed/authors/" + UUID.randomUUID())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("USER_NOT_FOUND"));

        // Bidirectional block: author blocks viewer -> 404 USER_NOT_FOUND.
        postAs(author, "/api/v1/users/" + viewer.id() + "/block", null)
                .andExpect(status().isNoContent());
        getAs(viewer, "/api/social/v1/authors/" + author.id())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("USER_NOT_FOUND"));

        // Deleted user -> 404 USER_NOT_FOUND.
        Actor deletedUser = newUser("Deleted Profile");
        jdbcTemplate.update("UPDATE users SET deleted_at = now() WHERE id = ?", deletedUser.id());
        getAs(viewer, "/api/v1/feed/authors/" + deletedUser.id())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("USER_NOT_FOUND"));
    }

    @Test
    public void feedSupportsAuthorFilterAndAccentInsensitiveKeywordSearch() throws Exception {
        Actor alice = newUser("Search Alice");
        Actor bob = newUser("Search Bob");
        Actor blocked = newUser("Search Blocked");
        Actor viewer = newUser("Search Viewer");

        UUID imageId = UUID.fromString(json(uploadImage(alice)
                .andExpect(status().isCreated())).get("imageId").asText());
        UUID aliceImageOnly = UUID.fromString(json(postAs(alice, "/api/v1/feed/posts", Map.of(
                "imageId", imageId.toString(),
                "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated())).get("id").asText());
        UUID aliceCoffee = createPostId(alice, "Cà phê sáng ở Hà Nội");
        UUID aliceLiteral = createPostId(alice, "100% real_test\\path here");
        UUID bobCoffee = createPostId(bob, "Cà phê chiều Sài Gòn");
        createPostId(bob, "1000 false_positive path");
        createPostId(blocked, "Cà phê blocked");

        postAs(viewer, "/api/v1/users/" + blocked.id() + "/block", null)
                .andExpect(status().isNoContent());

        // Author filter isolates Alice's posts (including image-only).
        assertThat(ids(feed(viewer, "?authorId=" + alice.id())))
                .containsExactlyInAnyOrder(
                        aliceImageOnly.toString(), aliceCoffee.toString(), aliceLiteral.toString());

        // Blocked or unknown authorId returns an empty page (no 404 existence leak).
        for (UUID hiddenAuthor : List.of(blocked.id(), UUID.randomUUID())) {
            JsonNode emptyPage = feed(viewer, "?authorId=" + hiddenAuthor);
            assertThat(emptyPage.get("items")).isEmpty();
            assertThat(emptyPage.get("nextCursor").isNull()).isTrue();
        }

        // Accent- & case-insensitive search matches Alice and Bob, excludes blocked & image-only.
        JsonNode coffeeResults = json(mockMvc.perform(get("/api/social/v1/posts")
                        .queryParam("q", "ca phe")
                        .header("Authorization", bearer(viewer)))
                .andExpect(status().isOk()));
        assertThat(ids(coffeeResults))
                .containsExactlyInAnyOrder(aliceCoffee.toString(), bobCoffee.toString());

        // Combined authorId + q + keyset pagination.
        JsonNode combined = json(mockMvc.perform(get("/api/v1/feed/posts")
                        .queryParam("authorId", alice.id().toString())
                        .queryParam("q", "ha noi")
                        .queryParam("limit", "1")
                        .header("Authorization", bearer(viewer)))
                .andExpect(status().isOk()));
        assertThat(ids(combined)).containsExactly(aliceCoffee.toString());
        assertThat(combined.get("nextCursor").isNull()).isTrue();

        // LIKE wildcards (%, _, \) are escaped literally.
        JsonNode percentMatch = json(mockMvc.perform(get("/api/v1/feed/posts")
                        .queryParam("q", "100%")
                        .header("Authorization", bearer(viewer)))
                .andExpect(status().isOk()));
        assertThat(ids(percentMatch)).containsExactly(aliceLiteral.toString());
        JsonNode underscoreMatch = json(mockMvc.perform(get("/api/v1/feed/posts")
                        .queryParam("q", "_test\\path")
                        .header("Authorization", bearer(viewer)))
                .andExpect(status().isOk()));
        assertThat(ids(underscoreMatch)).containsExactly(aliceLiteral.toString());

        // Blank q behaves as unfiltered; >100 chars returns 400 VALIDATION_FAILED.
        JsonNode blankQuery = json(mockMvc.perform(get("/api/v1/feed/posts")
                        .queryParam("authorId", bob.id().toString())
                        .queryParam("q", "   ")
                        .header("Authorization", bearer(viewer)))
                .andExpect(status().isOk()));
        assertThat(ids(blankQuery)).hasSize(2);
        mockMvc.perform(get("/api/v1/feed/posts")
                        .queryParam("q", "a".repeat(101))
                        .header("Authorization", bearer(viewer)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
    }

    @Test
    public void nulBytesInPostCommentSearchAndReportReturnValidationFailed() throws Exception {
        Actor author = newUser("Nul Author");
        UUID postId = createPostId(author, "clean post");
        UUID commentId = UUID.fromString(json(postAs(author,
                "/api/v1/feed/posts/" + postId + "/comments",
                Map.of("body", "clean comment", "clientCommentId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated())).get("id").asText());

        postAs(author, "/api/v1/feed/posts", Map.of(
                "body", "bad\u0000post", "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        patchAs(author, "/api/v1/feed/posts/" + postId, Map.of("body", "bad\u0000edit"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        postAs(author, "/api/v1/feed/posts/" + postId + "/comments", Map.of(
                "body", "bad\u0000comment", "clientCommentId", UUID.randomUUID().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        patchAs(author, "/api/v1/feed/comments/" + commentId, Map.of("body", "bad\u0000cedit"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        mockMvc.perform(get("/api/v1/feed/posts")
                        .queryParam("q", "bad\u0000search")
                        .header("Authorization", bearer(author)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        postAs(author, "/api/v1/reports", Map.of(
                "targetType", "POST",
                "targetId", postId.toString(),
                "reason", "SPAM",
                "details", "bad\u0000details"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
    }

}
