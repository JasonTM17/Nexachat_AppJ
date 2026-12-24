package com.nexachat.conversation;

import com.nexachat.testutil.FeatureItSupport;
import org.junit.jupiter.api.Test;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
public class GroupInfoIT extends FeatureItSupport {
    @Test
    public void descriptionRequiresAdminAndSettingsAndStarsArePersonal() throws Exception {
        Actor owner = newUser("Owner"), other = newUser("Other"), member = newUser("Member");
        UUID group = createGroup(owner, "First group", member, other);
        String path = "/api/v1/conversations/" + group + "/group-info";
        patchAs(member, path, Map.of("description", "not allowed", "savePhotos", "ALWAYS"))
                .andExpect(status().isForbidden());
        getAs(member, path).andExpect(jsonPath("$.savePhotos").value("DEFAULT"));
        patchAs(owner, path, Map.of("description", "  Friends  ", "savePhotos", "ALWAYS"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.description").value("Friends"));
        patchAs(owner, path, Map.of("description", "x".repeat(513))).andExpect(status().isBadRequest());
        patchAs(member, path, Map.of("savePhotos", "NEVER")).andExpect(status().isOk())
                .andExpect(jsonPath("$.description").value("Friends"));
        getAs(owner, path).andExpect(jsonPath("$.savePhotos").value("ALWAYS"));
        UUID second = createGroup(owner, "Second group", member, other);
        for (UUID id : new UUID[]{ group, second, group }) {
            String message = json(sendText(id, owner, "Saved message")).get("id").asText();
            putAs(member, "/api/v1/messages/" + message + "/star").andExpect(status().isNoContent());
        }
        getAs(owner, path).andExpect(jsonPath("$.starredCount").value(0));
        getAs(member, path).andExpect(jsonPath("$.starredCount").value(2));
        String stars = "/api/v1/messages/starred?conversationId=" + group + "&limit=1";
        var first = json(getAs(member, stars).andExpect(status().isOk()));
        assertThat(first.path("items").size()).isEqualTo(1);
        assertThat(first.path("nextCursor").asText()).isNotBlank();
        var last = json(getAs(member, stars + "&cursor=" + first.get("nextCursor").asText()));
        assertThat(last.path("items").size()).isEqualTo(1);
        assertThat(last.path("nextCursor").isNull() || last.path("nextCursor").isMissingNode()).isTrue();
        deleteAs(owner, "/api/v1/conversations/" + group + "/members/" + member.id())
                .andExpect(status().isNoContent());
        getAs(member, path).andExpect(status().isForbidden());
        getAs(member, stars).andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    public void roomRejectsOverCapacityAndDoesNotDeliverAcrossBlocks() throws Exception {
        Actor host = newUser("Host"), guest = newUser("Guest"), late = newUser("Late");
        Actor a = newUser("A"), b = newUser("B"), c = newUser("C"), d = newUser("D");
        UUID room = createGroup(host, "Room", guest, a, b, c, d, late);
        String prefix = "/api/v1/conversations/" + room;
        String root = prefix + "/group-call/";
        String one = join(host, root), two = join(guest, root);
        for (Actor actor : java.util.List.of(a, b, c, d)) join(actor, root);
        postAs(late, root + "join", Map.of("video", false)).andExpect(status().isConflict());
        getAs(host, prefix + "/group-info")
                .andExpect(jsonPath("$.callParticipants").value(6))
                .andExpect(jsonPath("$.callActive").value(true))
                .andExpect(jsonPath("$.callVideo").value(true));
        var payload = Map.of("sessionId", one, "to", two, "payload", "offer");
        postAs(host, root + "signal", payload).andExpect(status().isNoContent());
        jdbcTemplate.update("INSERT INTO user_blocks(blocker_id,blocked_id) VALUES (?,?)", guest.id(), host.id());
        postAs(host, root + "signal", payload).andExpect(status().isNotFound());
        postAs(guest, root + "poll", Map.of("sessionId", two)).andExpect(jsonPath("$.signals").isEmpty())
                .andExpect(jsonPath("$.peers.length()").value(4));
        postAs(guest, root + "leave", Map.of("sessionId", two)).andExpect(status().isNoContent());
        // A blocked peer (host) still holds a seat, but that must not hide the free
        // seat: with only 5 of 6 sessions active the guest may rejoin.
        var rejoined = json(postAs(guest, root + "join", Map.of("video", false))
                .andExpect(status().isOk()));
        assertThat(rejoined.get("sessionId").asText()).isNotEqualTo(two);
        // All six seats are held again (host, a, b, c, d and the rejoined guest).
        postAs(late, root + "join", Map.of("video", false)).andExpect(status().isConflict());
    }

    @Test
    public void groupInfoRejectsDirectConversationsAsNotAGroupButKeepsNonMembersForbidden() throws Exception {
        Actor a = newUser("A"), b = newUser("B"), outsider = newUser("Outsider");
        UUID direct = openDirect(a, b);
        String directPath = "/api/v1/conversations/" + direct + "/group-info";
        // A member of a DIRECT conversation gets the type error, not NOT_MEMBER.
        getAs(a, directPath).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("NOT_A_GROUP"));
        patchAs(a, directPath, Map.of("savePhotos", "NEVER"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("NOT_A_GROUP"));
        // Non-members keep the neutral NOT_MEMBER refusal on DIRECT and GROUP.
        getAs(outsider, directPath).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_MEMBER"));
        patchAs(outsider, directPath, Map.of("savePhotos", "NEVER"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_MEMBER"));
        UUID group = createGroup(a, "Group", b);
        String groupPath = "/api/v1/conversations/" + group + "/group-info";
        getAs(outsider, groupPath).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_MEMBER"));
        // A non-admin member still gets NOT_ADMIN for a real group edit.
        patchAs(b, groupPath, Map.of("description", "not allowed"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
    }

    @Test
    public void mediaCountMatchesArchiveMediaSemantics() throws Exception {
        Actor owner = newUser("Owner"), member = newUser("Member");
        UUID group = createGroup(owner, "Media group", member);
        UUID image = seedAttachmentMessage(group, owner.id(), "IMAGE", "image/png", "photo.png");
        seedAttachmentMessage(group, owner.id(), "VIDEO", "video/mp4", "clip.mp4");
        seedAttachmentMessage(group, owner.id(), "FILE", "application/pdf", "document.pdf");
        seedAttachmentMessage(group, owner.id(), "AUDIO", "audio/mp4", "voice.m4a");

        getAs(owner, "/api/v1/conversations/" + group + "/group-info")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mediaCount").value(2));
        var media = json(getAs(owner, "/api/v1/conversations/" + group + "/archive?type=MEDIA")
                .andExpect(status().isOk()));
        assertThat(media.get("items").size()).isEqualTo(2);
        assertThat(media.toString()).contains(image.toString(), "video/mp4");
        assertThat(media.toString()).doesNotContain("application/pdf", "audio/mp4");
        var files = json(getAs(owner, "/api/v1/conversations/" + group + "/archive?type=FILE")
                .andExpect(status().isOk()));
        assertThat(files.get("items").size()).isEqualTo(1);
        assertThat(files.toString()).contains("application/pdf");
    }

    @Test
    public void pollFiltersDeadAndBlockedSendersBeforeTheSignalLimit() throws Exception {
        Actor owner = newUser("Owner"), peer = newUser("Peer"), spammer = newUser("Spammer"),
                blockedSender = newUser("Blocked");
        UUID group = createGroup(owner, "Signal filter", peer, spammer, blockedSender);
        String root = "/api/v1/conversations/" + group + "/group-call/";
        String ownerSession = join(owner, root);
        String peerSession = join(peer, root);
        String spammerSession = join(spammer, root);
        String blockedSession = join(blockedSender, root);

        // 32 signals from a sender whose session then expires, followed by 32 signals
        // from a sender the recipient blocks, then one live signal. Together the dead
        // batches have 64 lower seq values than the live one, so they would fill an
        // unfiltered LIMIT 64 and hide it (while staying below the 128-message mailbox cap).
        for (int i = 0; i < 32; i++) {
            insertSignal(spammerSession, peerSession, "spam-" + i);
        }
        jdbcTemplate.update("UPDATE group_call_sessions SET expires_at = now() - interval '1 second' WHERE id = ?",
                UUID.fromString(spammerSession));
        for (int i = 0; i < 32; i++) {
            insertSignal(blockedSession, peerSession, "blocked-" + i);
        }
        jdbcTemplate.update("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)",
                peer.id(), blockedSender.id());
        postAs(owner, root + "signal", Map.of("sessionId", ownerSession, "to", peerSession, "payload", "live"))
                .andExpect(status().isNoContent());

        var updates = json(postAs(peer, root + "poll", Map.of("sessionId", peerSession, "after", 0))
                .andExpect(status().isOk()));
        assertThat(updates.get("signals").size()).isOne();
        assertThat(updates.at("/signals/0/from").asText()).isEqualTo(ownerSession);
        assertThat(updates.at("/signals/0/payload").asText()).isEqualTo("live");
        assertThat(updates.toString()).doesNotContain("spam-", "blocked-");
        assertThat(updates.get("peers").size()).isOne();
        assertThat(updates.at("/peers/0/displayName").asText()).isEqualTo("Owner");
    }

    private void insertSignal(String senderSession, String recipientSession, String payload) {
        jdbcTemplate.update("INSERT INTO group_call_signals (sender, recipient, payload) VALUES (?, ?, ?)",
                UUID.fromString(senderSession), UUID.fromString(recipientSession), payload);
    }

    private UUID seedAttachmentMessage(UUID conversationId, UUID sender, String type,
                                       String mimeType, String fileName) {
        UUID messageId = jdbcTemplate.queryForObject("""
                INSERT INTO messages (conversation_id, sender_id, client_message_id,
                                      type, content, created_at)
                VALUES (?, ?, ?, ?, NULL, now())
                RETURNING id
                """, UUID.class, conversationId, sender, UUID.randomUUID(), type);
        jdbcTemplate.update("""
                INSERT INTO message_attachments (message_id, owner_id, storage_key,
                                                 original_name, mime_type, size_bytes)
                VALUES (?, ?, ?, ?, ?, 1024)
                """, messageId, sender, "attachments/" + UUID.randomUUID(), fileName, mimeType);
        return messageId;
    }

    private String join(Actor user, String root) throws Exception {
        return join(user, root, true);
    }

    private String join(Actor user, String root, boolean video) throws Exception {
        return json(postAs(user, root + "join", Map.of("video", video))
                .andExpect(status().isOk())).get("sessionId").asText();
    }

    @Test
    public void groupInfoCallStateTracksAudioVideoLeaveAndExpiry() throws Exception {
        Actor owner = newUser("Owner"), peer = newUser("Peer"), third = newUser("Third");
        UUID group = createGroup(owner, "Call flags", peer, third);
        String root = "/api/v1/conversations/" + group + "/group-call/";
        String info = "/api/v1/conversations/" + group + "/group-info";

        getAs(third, info).andExpect(status().isOk())
                .andExpect(jsonPath("$.callParticipants").value(0))
                .andExpect(jsonPath("$.callActive").value(false))
                .andExpect(jsonPath("$.callVideo").value(false));

        String audio = join(owner, root, false);
        getAs(third, info)
                .andExpect(jsonPath("$.callParticipants").value(1))
                .andExpect(jsonPath("$.callActive").value(true))
                .andExpect(jsonPath("$.callVideo").value(false));

        // Mixed audio + video: the room flag reflects any visible video session.
        String video = join(peer, root, true);
        getAs(third, info)
                .andExpect(jsonPath("$.callParticipants").value(2))
                .andExpect(jsonPath("$.callActive").value(true))
                .andExpect(jsonPath("$.callVideo").value(true));

        // The only video participant leaves: still active, no longer video.
        postAs(peer, root + "leave", Map.of("sessionId", video)).andExpect(status().isNoContent());
        getAs(third, info)
                .andExpect(jsonPath("$.callParticipants").value(1))
                .andExpect(jsonPath("$.callActive").value(true))
                .andExpect(jsonPath("$.callVideo").value(false));

        postAs(owner, root + "leave", Map.of("sessionId", audio)).andExpect(status().isNoContent());
        getAs(third, info)
                .andExpect(jsonPath("$.callParticipants").value(0))
                .andExpect(jsonPath("$.callActive").value(false))
                .andExpect(jsonPath("$.callVideo").value(false));

        // Expiry is driven by the stored lease timestamp, with no cleanup sweep required.
        String expired = join(owner, root, true);
        jdbcTemplate.update("UPDATE group_call_sessions SET expires_at=now()-interval '1 second' WHERE id=?",
                UUID.fromString(expired));
        getAs(third, info)
                .andExpect(jsonPath("$.callParticipants").value(0))
                .andExpect(jsonPath("$.callActive").value(false))
                .andExpect(jsonPath("$.callVideo").value(false));
    }

    @Test
    public void roomSessionsArePrivateScopedAndRevokedOnRemovalOrExpiry() throws Exception {
        Actor owner = newUser("Host"), peer = newUser("Guest"), other = newUser("Visitor");
        UUID group = createGroup(owner, "Video", peer, other);
        String root = "/api/v1/conversations/" + group + "/group-call/";
        String one = join(owner, root), two = join(peer, root);
        // Retrying a join whose response was lost returns the existing session
        // (idempotent 200) so the client can poll/leave instead of being stranded.
        var retried = json(postAs(owner, root + "join", Map.of("video", true)).andExpect(status().isOk()));
        assertThat(retried.get("sessionId").asText()).isEqualTo(one);
        assertThat(retried.get("peers").size()).isEqualTo(1);
        postAs(other, root + "poll", Map.of("sessionId", two)).andExpect(status().isNotFound());
        String third = join(other, "/api/v1/conversations/" + createGroup(owner, "Other group", peer, other)
                + "/group-call/");
        postAs(owner, root + "signal", Map.of("sessionId", one, "to", third, "payload", "{}"))
                .andExpect(status().isNotFound());
        postAs(other, root + "leave", Map.of("sessionId", two)).andExpect(status().isNoContent());
        postAs(owner, root + "signal", Map.of("sessionId", one, "to", two, "payload", "{}"))
                .andExpect(status().isNoContent());
        var poll = json(postAs(peer, root + "poll", Map.of("sessionId", two, "after", 0))
                .andExpect(jsonPath("$.signals[0].from").value(one))
                .andExpect(jsonPath("$.peers[0].displayName").value("Host")));
        long seq = poll.get("signals").get(0).get("seq").asLong();
        postAs(peer, root + "poll", Map.of("sessionId", two, "after", seq))
                .andExpect(jsonPath("$.signals").isEmpty());
        deleteAs(owner, "/api/v1/conversations/" + group + "/members/" + peer.id())
                .andExpect(status().isNoContent());
        postAs(peer, root + "poll", Map.of("sessionId", two)).andExpect(status().isForbidden());
        postAs(owner, root + "poll", Map.of("sessionId", one)).andExpect(jsonPath("$.peers").isEmpty());
        jdbcTemplate.update("UPDATE group_call_sessions SET expires_at=now() WHERE id=?", UUID.fromString(one));
        postAs(owner, root + "poll", Map.of("sessionId", one)).andExpect(status().isNotFound());
        assertThat(join(owner, root)).isNotEqualTo(one);
    }
}
