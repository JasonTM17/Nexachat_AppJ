package com.nexachat.notes;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.testutil.FeatureItSupport;
import com.nexachat.testutil.TestWaits;
import com.nexachat.user.entity.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.StreamSupport;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
@TestPropertySource(properties = "nexachat.notes.enabled=true")
public class NotesFlowIT extends FeatureItSupport {

    private static final String NOTES = "/api/v1/notes";
    private static final String SOCIAL_NOTES = "/api/social/v1/notes";
    private static final String CONTACTS = "/api/v1/contacts/";
    private static final String FRIENDS = "FRIENDS";
    private static final String EVERYONE = "EVERYONE";
    private static final String CLOSE_FRIENDS = "CLOSE_FRIENDS";
    private static final String SOURCE_TEXT = "Hẹn nhau ở phòng đọc";
    private static final String REPLY_TEXT = "Mình sẽ đến sau giờ học.";
    private int nextFixturePhone = 70;

    @BeforeEach
    public void enableNotesOnWebSocial() {
        enableSocialFeatures();
    }

    @Test
    public void appliesReciprocalAndDirectionalAudiencesAcrossBothAliases() throws Exception {
        Actor author = actor("Notes Author");
        Actor close = actor("Close Friend");
        Actor mutual = actor("Other Friend");
        Actor oneWay = actor("One-way Contact");
        Actor stranger = actor("Unrelated Reader");
        becomeFriends(author, close);
        becomeFriends(author, mutual);
        addContact(author, oneWay);

        assertThat(directoryIds(author)).containsExactlyInAnyOrder(close.id().toString(), mutual.id().toString());
        putAs(author, SOCIAL_NOTES + "/close-friends/" + close.id()).andExpect(status().is2xxSuccessful());
        putAs(author, NOTES + "/close-friends/" + oneWay.id()).andExpect(status().isNotFound());
        assertThat(selection(author, close)).isTrue();
        assertThat(selection(close, author)).isFalse();

        String noteId = publish(author, SOCIAL_NOTES, SOURCE_TEXT, FRIENDS);
        JsonNode own = read(author, NOTES).path("own");
        assertThat(own.path("audience").asText()).isEqualTo(FRIENDS);
        assertThat(own.path("authorId").asText()).isEqualTo(author.id().toString());
        for (Actor viewer : List.of(close, mutual)) {
            for (String alias : List.of(NOTES, SOCIAL_NOTES)) {
                JsonNode page = read(viewer, alias);
                assertThat(page.path("notes").size()).isEqualTo(1);
                JsonNode note = page.path("notes").get(0);
                assertThat(note.path("id").asText()).isEqualTo(noteId);
                assertThat(note.path("text").asText()).isEqualTo(SOURCE_TEXT);
                assertThat(note.hasNonNull("audience")).isFalse();
            }
        }
        assertHidden(oneWay, noteId);
        assertHidden(stranger, noteId);

        save(author, NOTES, noteId, SOURCE_TEXT, CLOSE_FRIENDS).andExpect(status().is2xxSuccessful());
        assertThat(read(close, NOTES).path("notes").size()).isEqualTo(1);
        assertHidden(mutual, noteId);
        deleteAs(author, SOCIAL_NOTES + "/close-friends/" + close.id()).andExpect(status().is2xxSuccessful());
        assertHidden(close, noteId);
        assertThat(countRows("SELECT count(*) FROM conversations")).isZero();
        assertThat(countRows("SELECT count(*) FROM messages")).isZero();
    }

    @Test
    public void everyoneOnlyWidensViewingAndFriendsStillControlsPrivateReplies() throws Exception {
        Actor author = actor("Everyone author");
        Actor friend = actor("Everyone mutual");
        Actor guest = actor("Everyone viewer");
        becomeFriends(author, friend);
        String noteId = publish(author, SOCIAL_NOTES, SOURCE_TEXT, EVERYONE);
        JsonNode own = read(author, NOTES).path("own");
        assertThat(own.path("audience").asText()).isEqualTo(EVERYONE);
        for (String alias : List.of(NOTES, SOCIAL_NOTES)) {
            JsonNode friendsCard = read(friend, alias).path("notes").get(0);
            JsonNode guestCard = read(guest, alias).path("notes").get(0);
            assertThat(friendsCard.path("id").asText()).isEqualTo(noteId);
            assertThat(guestCard.path("id").asText()).isEqualTo(noteId);
            assertThat(friendsCard.path("canReply").booleanValue()).isTrue();
            assertThat(guestCard.path("canReply").isBoolean()).isTrue();
            assertThat(guestCard.path("canReply").booleanValue()).isFalse();
            assertThat(guestCard.has("audience")).isFalse();
            assertThat(guestCard.has("revision")).isFalse();
            mockMvc.perform(get(alias)).andExpect(status().isUnauthorized());
            reply(guest, alias, noteId, UUID.randomUUID()).andExpect(status().isNotFound());
        }
        assertThat(countRows("SELECT count(*) FROM conversations")).isZero();

        postAs(guest, blockPath(author), null).andExpect(status().isNoContent());
        assertHidden(guest, noteId);
        deleteAs(guest, blockPath(author)).andExpect(status().isNoContent());
        postAs(author, blockPath(guest), null).andExpect(status().isNoContent());
        assertHidden(guest, noteId);
        deleteAs(author, blockPath(guest)).andExpect(status().isNoContent());

        reply(friend, SOCIAL_NOTES, noteId, UUID.randomUUID()).andExpect(status().is2xxSuccessful());
        assertThat(countRows("SELECT count(*) FROM messages")).isEqualTo(1);
        save(author, NOTES, noteId, SOURCE_TEXT, FRIENDS).andExpect(status().is2xxSuccessful());
        assertHidden(guest, noteId);
        assertThat(read(author, NOTES).path("own").path("expiresAt")).isEqualTo(own.path("expiresAt"));
        assertThat(read(friend, SOCIAL_NOTES).path("notes").get(0).path("canReply").asBoolean()).isTrue();
    }

    @Test
    public void editsPreserveExpiryAndExpiredOrRemovedIdsNeverReactivate() throws Exception {
        Actor author = actor("Notes Author");
        Actor friend = actor("Notes Friend");
        becomeFriends(author, friend);

        String noteId = publish(author, NOTES, SOURCE_TEXT, FRIENDS);
        UUID storedId = UUID.fromString(noteId);
        JsonNode original = read(author, NOTES);
        Instant expiry = Instant.parse(original.path("own").path("expiresAt").asText());
        assertThat(expiry).isAfter(Instant.parse(original.path("serverNow").asText()));
        Long lifetimeSeconds = jdbcTemplate.queryForObject("""
                SELECT extract(epoch FROM (expires_at - created_at))::bigint
                FROM account_notes
                WHERE id = ?
                """, Long.class, storedId);
        assertThat(lifetimeSeconds).isEqualTo(86_400L);

        save(author, SOCIAL_NOTES, noteId, "Hẹn giờ khác", FRIENDS).andExpect(status().is2xxSuccessful());
        JsonNode edited = read(author, NOTES).path("own");
        assertThat(edited.path("id").asText()).isEqualTo(noteId);
        assertThat(edited.path("text").asText()).isEqualTo("Hẹn giờ khác");
        assertThat(Instant.parse(edited.path("expiresAt").asText())).isEqualTo(expiry);
        save(author, NOTES, null, "A second active note", FRIENDS)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("NOTE_CONFLICT"));
        assertThat(countRows("SELECT count(*) FROM account_notes WHERE author_id = ?", author.id())).isEqualTo(1);

        deleteAs(friend, SOCIAL_NOTES + "/" + noteId).andExpect(status().isNotFound());
        save(friend, NOTES, noteId, "Wrong author", FRIENDS)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("NOTE_CONFLICT"));
        assertThat(read(friend, SOCIAL_NOTES).path("notes").get(0).path("id").asText()).isEqualTo(noteId);

        jdbcTemplate.update("""
                UPDATE account_notes
                SET created_at = CURRENT_TIMESTAMP - INTERVAL '24 hours', expires_at = CURRENT_TIMESTAMP
                WHERE id = ?
                """, storedId);
        assertThat(read(author, NOTES).hasNonNull("own")).isFalse();
        assertHidden(friend, noteId);
        save(author, NOTES, noteId, "Stale edit", FRIENDS)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("NOTE_CONFLICT"));

        String replacementId = publish(author, SOCIAL_NOTES, "Ghi chú mới", FRIENDS);
        assertThat(replacementId).isNotEqualTo(noteId);
        deleteAs(author, NOTES + "/" + replacementId).andExpect(status().is2xxSuccessful());
        assertThat(read(author, SOCIAL_NOTES).hasNonNull("own")).isFalse();
        assertHidden(friend, replacementId);
        assertThat(publish(author, NOTES, "Đã đăng lại", FRIENDS)).isNotIn(noteId, replacementId);
        assertThat(countRows("SELECT count(*) FROM account_notes WHERE author_id = ?", author.id())).isEqualTo(1);
    }

    @Test
    public void validatesOneLineAndCountsGraphemeClusters() throws Exception {
        Actor author = actor("Notes Author");
        String emoji = "👩🏽‍💻";
        for (String invalid : List.of("   ", "Hàng một\nHàng hai", "A\u2028B", "x\u0000y", emoji.repeat(81))) {
            save(author, NOTES, null, invalid, FRIENDS).andExpect(status().isBadRequest());
        }
        assertThat(read(author, NOTES).hasNonNull("own")).isFalse();
        String valid = emoji.repeat(80);
        publish(author, SOCIAL_NOTES, valid, FRIENDS);
        assertThat(read(author, NOTES).path("own").path("text").asText()).isEqualTo(valid);
    }

    @Test
    public void bothBlocksAndInactiveAuthorsHideNotesAndDenySendsWithoutCreatingChat() throws Exception {
        Actor author = actor("Notes Author");
        Actor friend = actor("Notes Friend");
        becomeFriends(author, friend);
        String noteId = publish(author, NOTES, SOURCE_TEXT, FRIENDS);

        postAs(author, blockPath(friend), null).andExpect(status().isNoContent());
        assertHidden(friend, noteId);
        deleteAs(author, blockPath(friend)).andExpect(status().isNoContent());
        assertThat(read(friend, NOTES).path("notes").size()).isEqualTo(1);

        postAs(friend, blockPath(author), null).andExpect(status().isNoContent());
        assertHidden(friend, noteId);
        deleteAs(friend, blockPath(author)).andExpect(status().isNoContent());
        assertThat(read(friend, SOCIAL_NOTES).path("notes").size()).isEqualTo(1);

        jdbcTemplate.update("UPDATE users SET suspended_at = CURRENT_TIMESTAMP WHERE id = ?", author.id());
        assertHidden(friend, noteId);
        assertThat(countRows("SELECT count(*) FROM conversations")).isZero();
        assertThat(countRows("SELECT count(*) FROM messages")).isZero();
    }

    @Test
    public void concurrentRepliesShareOneFreshChatAndDeliverOnlyTheEnteredText() throws Exception {
        Actor author = actor("Notes Author");
        Actor friend = actor("Notes Friend");
        Actor stranger = actor("Unrelated Reader");
        becomeFriends(author, friend);
        String noteId = publish(author, NOTES, SOURCE_TEXT, FRIENDS);
        JsonNode post = json(postAs(stranger, "/api/social/v1/posts", Map.of(
                "clientPostId", UUID.randomUUID(), "body", "Existing public post")).andExpect(status().isCreated()));
        assertHidden(stranger, noteId);
        assertThat(countRows("SELECT count(*) FROM conversations")).isZero();

        UUID clientMessageId = UUID.randomUUID();
        List<JsonNode> replies = concurrent(
                () -> json(reply(friend, NOTES, noteId, clientMessageId).andExpect(status().isOk())),
                () -> json(reply(friend, SOCIAL_NOTES, noteId, clientMessageId).andExpect(status().isOk())));
        assertThat(replies.get(0)).isEqualTo(replies.get(1));
        UUID chat = UUID.fromString(replies.get(0).path("conversationId").asText());
        UUID message = UUID.fromString(replies.get(0).path("messageId").asText());
        assertThat(countRows("SELECT count(*) FROM conversations WHERE type = 'DIRECT'")).isEqualTo(1);
        assertThat(jdbcTemplate.queryForList(
                "SELECT user_id FROM conversation_members WHERE conversation_id = ?", UUID.class, chat))
                .containsExactlyInAnyOrder(author.id(), friend.id());
        assertThat(countRows("SELECT count(*) FROM messages WHERE conversation_id = ?", chat)).isEqualTo(1);
        assertThat(countRows("SELECT count(*) FROM messages WHERE id = ? AND client_message_id = ?",
                message, clientMessageId)).isEqualTo(1);

        String historyPath = "/api/v1/conversations/" + chat + "/messages";
        getAs(author, historyPath).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(message.toString()))
                .andExpect(jsonPath("$.items[0].content").value(REPLY_TEXT))
                .andExpect(jsonPath("$.items[0].senderId").value(friend.id().toString()));
        getAs(stranger, historyPath).andExpect(status().isForbidden());
        getAs(stranger, "/api/social/v1/posts").andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(post.path("id").asText()))
                .andExpect(jsonPath("$.items[0].body").value("Existing public post"));
    }

    @Test
    public void staleEditorCannotExpandAnotherSessionsRestrictedAudience() throws Exception {
        Actor author = actor("Notes Author");
        Actor unselected = actor("Mutual Friend");
        becomeFriends(author, unselected);
        String id = publish(author, NOTES, SOURCE_TEXT, FRIENDS);
        JsonNode original = read(author, SOCIAL_NOTES).path("own");
        int revision = original.path("revision").asInt();

        save(author, NOTES, id, "New private note", CLOSE_FRIENDS, revision)
                .andExpect(status().isOk());
        save(author, SOCIAL_NOTES, id, "Stale wider audience", FRIENDS, revision)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("NOTE_CONFLICT"));

        JsonNode restricted = read(author, NOTES).path("own");
        assertThat(restricted.path("id").asText()).isEqualTo(id);
        assertThat(restricted.path("expiresAt")).isEqualTo(original.path("expiresAt"));
        assertThat(restricted.path("revision").asInt()).isEqualTo(revision + 1);
        assertThat(restricted.path("audience").asText()).isEqualTo(CLOSE_FRIENDS);
        assertThat(restricted.path("text").asText()).isEqualTo("New private note");
        assertHidden(unselected, id);
    }

    @Test
    public void pendingReplyRevalidatesAudienceAfterWaitingOnTheAuthorLock() throws Exception {
        Actor author = actor("Notes Author");
        Actor friend = actor("Notes Friend");
        becomeFriends(author, friend);
        String noteId = publish(author, NOTES, SOURCE_TEXT, FRIENDS);
        assertThat(read(friend, NOTES).path("notes").size()).isEqualTo(1);

        var executor = Executors.newVirtualThreadPerTaskExecutor();
        try (var gate = Objects.requireNonNull(jdbcTemplate.getDataSource()).getConnection()) {
            gate.setAutoCommit(false);
            try {
                int gatePid;
                try (var lock = gate.prepareStatement("SELECT pg_backend_pid() FROM users WHERE id = ? FOR UPDATE")) {
                    lock.setObject(1, author.id());
                    try (var rows = lock.executeQuery()) {
                        assertThat(rows.next()).isTrue();
                        gatePid = rows.getInt(1);
                    }
                }

                var pending = executor.submit(() -> reply(friend, SOCIAL_NOTES, noteId, UUID.randomUUID())
                        .andExpect(status().isNotFound())
                        .andExpect(jsonPath("$.error.code").value("NOTE_UNAVAILABLE"))
                        .andReturn());
                TestWaits.until("Notes reply blocked by the author row lock", () -> countRows("""
                        SELECT count(*) FROM pg_stat_activity
                        WHERE datname = current_database() AND ? = ANY(pg_blocking_pids(pid))
                        """, gatePid) > 0);
                try (var revoke = gate.prepareStatement(
                        "UPDATE account_notes SET audience = 'CLOSE_FRIENDS' WHERE id = ?")) {
                    revoke.setObject(1, UUID.fromString(noteId));
                    assertThat(revoke.executeUpdate()).isEqualTo(1);
                }
                gate.commit();
                pending.get(15, TimeUnit.SECONDS);
            } finally {
                gate.rollback();
            }
        } finally {
            executor.shutdownNow();
        }
        assertThat(countRows("SELECT count(*) FROM conversations")).isZero();
        assertThat(countRows("SELECT count(*) FROM messages")).isZero();
    }

    @Test
    public void removingBothReciprocalEdgesConcurrentlyClearsTheCanonicalClosePair() throws Exception {
        Actor author = actor("Notes Author");
        Actor friend = actor("Notes Friend");
        becomeFriends(author, friend);
        putAs(author, NOTES + "/close-friends/" + friend.id()).andExpect(status().is2xxSuccessful());
        putAs(friend, SOCIAL_NOTES + "/close-friends/" + author.id()).andExpect(status().is2xxSuccessful());
        String authorNote = publish(author, NOTES, SOURCE_TEXT, CLOSE_FRIENDS);
        String friendNote = publish(friend, SOCIAL_NOTES, "Ghi chú của bạn thân", CLOSE_FRIENDS);
        assertThat(countRows("SELECT count(*) FROM notes_close_friends")).isEqualTo(1);
        assertThat(read(friend, NOTES).path("notes").get(0).path("id").asText()).isEqualTo(authorNote);
        assertThat(read(author, SOCIAL_NOTES).path("notes").get(0).path("id").asText()).isEqualTo(friendNote);

        concurrent(
                () -> deleteAs(author, CONTACTS + friend.id()).andExpect(status().isNoContent()).andReturn(),
                () -> deleteAs(friend, CONTACTS + author.id()).andExpect(status().isNoContent()).andReturn());
        assertThat(countRows("SELECT count(*) FROM notes_close_friends")).isZero();
        assertHidden(friend, authorNote);
        assertHidden(author, friendNote);

        becomeFriends(author, friend);
        assertThat(selection(author, friend)).isFalse();
        assertThat(selection(friend, author)).isFalse();
        assertHidden(friend, authorNote);
        assertHidden(author, friendNote);
    }

    @Test
    public void encryptedDirectConversationRejectsPlaintextNotesReplies() throws Exception {
        Actor author = actor("Notes Author");
        Actor friend = actor("Notes Friend");
        becomeFriends(author, friend);
        String noteId = publish(author, SOCIAL_NOTES, SOURCE_TEXT, FRIENDS);
        UUID direct = openDirect(author, friend);
        jdbcTemplate.update("UPDATE conversations SET e2ee_enabled = TRUE WHERE id = ?", direct);

        reply(friend, SOCIAL_NOTES, noteId, UUID.randomUUID())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("E2EE_REQUIRED"));
        assertThat(countRows("SELECT count(*) FROM messages WHERE conversation_id = ?", direct)).isZero();
        assertThat(countRows("SELECT count(*) FROM conversations")).isEqualTo(1);
    }

    @Test
    public void noteReplyReplayDoesNotDuplicateActivityAndDeletingTheNoteClearsIt() throws Exception {
        Actor author = actor("Activity Note Author");
        Actor friend = actor("Activity Note Friend");
        becomeFriends(author, friend);
        String noteId = publish(author, SOCIAL_NOTES, SOURCE_TEXT, FRIENDS);
        UUID clientMessageId = UUID.randomUUID();

        reply(friend, SOCIAL_NOTES, noteId, clientMessageId).andExpect(status().isOk());
        reply(friend, SOCIAL_NOTES, noteId, clientMessageId).andExpect(status().isOk());

        assertThat(countRows("""
                SELECT count(*) FROM activity_notifications
                WHERE recipient_id = ? AND kind = 'NOTE_REPLY'
                """, author.id())).isEqualTo(1);
        assertThat(countRows("""
                SELECT count(*) FROM activity_notifications
                WHERE recipient_id = ? AND kind = 'NOTE_REPLY' AND secondary_id = ?
                """, author.id(), UUID.fromString(noteId))).isEqualTo(1);

        deleteAs(author, SOCIAL_NOTES + "/" + noteId).andExpect(status().is2xxSuccessful());
        assertThat(countRows("""
                SELECT count(*) FROM activity_notifications
                WHERE recipient_id = ? AND kind = 'NOTE_REPLY'
                """, author.id())).isZero();
    }

    @Test
    public void disabledWebSocialAliasLeavesAndroidNotesUsable() throws Exception {
        Actor author = actor("Notes Author");
        String noteId = publish(author, SOCIAL_NOTES, SOURCE_TEXT, FRIENDS);
        jdbcTemplate.update("UPDATE social_settings SET web_enabled = false WHERE id = 1");

        getAs(author, SOCIAL_NOTES).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("SOCIAL_FEATURE_DISABLED"));
        assertThat(read(author, NOTES).path("own").path("id").asText()).isEqualTo(noteId);
    }

    private Actor actor(String name) {
        User user = userRepository.saveAndFlush(User.create("+120255501" + nextFixturePhone++, "x".repeat(60), name));
        return new Actor(user.getId(), jwtService.generateAccessToken(user), name);
    }

    private void becomeFriends(Actor a, Actor b) {
        addContact(a, b);
        addContact(b, a);
    }

    private void addContact(Actor owner, Actor contact) {
        jdbcTemplate.update("INSERT INTO contacts (owner_id, contact_user_id) VALUES (?, ?)", owner.id(), contact.id());
    }

    private static String blockPath(Actor target) {
        return "/api/v1/users/" + target.id() + "/block";
    }

    private String publish(Actor author, String alias, String text, String audience) throws Exception {
        save(author, alias, null, text, audience).andExpect(status().is2xxSuccessful());
        String id = read(author, alias).path("own").path("id").asText();
        assertThat(id).isNotBlank();
        return id;
    }

    private ResultActions save(Actor author, String alias, String id, String text, String audience) throws Exception {
        return save(author, alias, id, text, audience, id == null ? null : 1);
    }

    private ResultActions save(Actor author, String alias, String id, String text, String audience,
                               Integer expectedRevision) throws Exception {
        var body = objectMapper.createObjectNode().put("text", text).put("audience", audience);
        if (id != null) {
            body.put("noteId", id).put("expectedRevision", expectedRevision);
        }
        return putAs(author, alias + "/me", body);
    }

    private JsonNode read(Actor viewer, String alias) throws Exception {
        return json(getAs(viewer, alias).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store"))));
    }

    private List<String> directoryIds(Actor author) throws Exception {
        return StreamSupport.stream(directory(author).spliterator(), false)
                .map(entry -> entry.path("userId").asText()).toList();
    }

    private boolean selection(Actor author, Actor candidate) throws Exception {
        return StreamSupport.stream(directory(author).spliterator(), false)
                .filter(entry -> candidate.id().toString().equals(entry.path("userId").asText()))
                .findFirst().orElseThrow().path("selected").asBoolean();
    }

    private JsonNode directory(Actor author) throws Exception {
        return json(getAs(author, NOTES + "/close-friends").andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store"))));
    }

    private ResultActions reply(Actor viewer, String alias, String noteId, UUID clientMessageId) throws Exception {
        return postAs(viewer, alias + "/" + noteId + "/reply", Map.of(
                "clientMessageId", clientMessageId, "text", REPLY_TEXT));
    }

    private void assertHidden(Actor viewer, String noteId) throws Exception {
        for (String alias : List.of(NOTES, SOCIAL_NOTES)) {
            JsonNode notes = read(viewer, alias).path("notes");
            assertThat(notes.isArray()).isTrue();
            assertThat(notes.size()).isZero();
            var denied = reply(viewer, alias, noteId, UUID.randomUUID()).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error.code").value("NOTE_UNAVAILABLE"));
            assertThat(denied.andReturn().getResponse().getContentAsString()).doesNotContain(SOURCE_TEXT, REPLY_TEXT);
        }
    }

    private static <T> List<T> concurrent(Callable<T> first, Callable<T> second) throws Exception {
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try {
            var firstResult = executor.submit(() -> waitForStart(ready, start, first));
            var secondResult = executor.submit(() -> waitForStart(ready, start, second));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            return List.of(firstResult.get(15, TimeUnit.SECONDS), secondResult.get(15, TimeUnit.SECONDS));
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    private static <T> T waitForStart(CountDownLatch ready, CountDownLatch start, Callable<T> action) throws Exception {
        ready.countDown();
        assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
        return action.call();
    }
}
