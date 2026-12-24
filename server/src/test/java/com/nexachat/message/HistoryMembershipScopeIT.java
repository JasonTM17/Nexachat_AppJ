package com.nexachat.message;

import com.nexachat.conversation.ConcurrentDatabaseITSupport;
import com.nexachat.conversation.dto.AddMemberRequest;
import com.nexachat.message.dto.MessageResponse;
import com.nexachat.message.dto.SendMessageRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.message.service.MessageService;
import com.nexachat.message.service.PinService;
import com.nexachat.message.service.StarService;
/** History, forward resync and search obey the same admission boundary as /sync. */
public class HistoryMembershipScopeIT extends ConcurrentDatabaseITSupport {
    @Autowired private MessageService messages;
    @Autowired private PinService pins;
    @Autowired private StarService stars;
    @Autowired private com.nexachat.archive.service.ArchiveService archive;
    @Autowired private com.nexachat.summary.service.SummaryWindowService summaryWindows;
    @Autowired private com.nexachat.rag.support.RagMessageIndex ragIndex;
    @Autowired private com.nexachat.rag.service.RagRetrievalService retrieval;

    private record Scenario(UUID conversation, UUID owner, UUID reader,
                            MessageResponse before, MessageResponse hidden, MessageResponse visible) { }

    private Scenario rejoined() {
        var owner = user("Owner");
        var reader = user("Reader");
        UUID conversation = group(owner, reader);
        MessageResponse before = send(owner.getId(), conversation, "needle before removal");
        groups.removeMember(owner.getId(), conversation, reader.getId());
        MessageResponse hidden = send(owner.getId(), conversation, "needle while removed https://example.test/private-gap");
        groups.addMembers(owner.getId(), conversation, new AddMemberRequest(List.of(reader.getId())));
        MessageResponse visible = messages.send(owner.getId(), conversation, new SendMessageRequest(
                UUID.randomUUID(), "TEXT", "needle after rejoin https://example.test/visible", hidden.id(), List.of())).message();
        Instant joined = Instant.now().minusSeconds(10);
        jdbc.update("UPDATE messages SET created_at=? WHERE conversation_id=?",
                Timestamp.from(joined.minusSeconds(1)), conversation);
        jdbc.update("UPDATE conversation_members SET joined_at=? WHERE conversation_id=? AND user_id=?",
                Timestamp.from(joined), conversation, reader.getId());
        jdbc.update("UPDATE messages SET created_at=? WHERE id=?",
                Timestamp.from(joined.plusSeconds(1)), visible.id());
        jdbc.update("UPDATE conversation_members SET joined_at=? WHERE conversation_id=? AND user_id=?",
                Timestamp.from(joined.minusSeconds(60)), conversation, owner.getId());
        return new Scenario(conversation, owner.getId(), reader.getId(), before, hidden, visible);
    }

    @Test
    public void backwardHistoryExcludesTheAbsenceInterval() {
        Scenario s = rejoined();
        var page = messages.getHistory(s.reader(), s.conversation(), null, null, 50);
        assertThat(page.items()).extracting(MessageResponse::id)
                .contains(s.visible().id()).doesNotContain(s.before().id(), s.hidden().id());
    }

    @Test
    public void forwardResyncCannotReadTheAbsenceIntervalEvenFromTheGapBoundary() {
        Scenario s = rejoined();
        var page = messages.getHistory(s.reader(), s.conversation(), null, s.hidden().seq() - 1, 1);
        assertThat(page.items()).extracting(MessageResponse::id).doesNotContain(s.hidden().id());
        var all = messages.getHistory(s.reader(), s.conversation(), null, 0L, 50);
        assertThat(all.items()).extracting(MessageResponse::id)
                .containsExactly(s.visible().id());
    }

    @Test
    public void quoteOfAnInaccessibleMessageIsNotHydrated() {
        Scenario s = rejoined();
        var page = messages.getHistory(s.reader(), s.conversation(), null, null, 50);
        assertThat(page.items()).singleElement().satisfies(message -> {
            assertThat(message.id()).isEqualTo(s.visible().id());
            assertThat(message.replyTo()).isNull();
        });
    }

    @Test
    public void searchExcludesTheAbsenceInterval() {
        Scenario s = rejoined();
        var page = messages.search(s.reader(), s.conversation(), "needle", 50, null);
        assertThat(page.items()).extracting(MessageResponse::id)
                .containsExactly(s.visible().id());
    }

    @Test
    public void pinnedGapMessageIsNotListedToTheRejoinedMember() {
        Scenario s = rejoined();
        pins.pin(s.owner(), s.conversation(), new com.nexachat.message.dto.PinRequest(s.hidden().id()));
        pins.pin(s.owner(), s.conversation(), new com.nexachat.message.dto.PinRequest(s.visible().id()));
        assertThat(pins.listPins(s.reader(), s.conversation())).extracting(p -> p.messageId())
                .containsExactly(s.visible().id());
        assertThat(pins.listPins(s.owner(), s.conversation())).extracting(p -> p.messageId())
                .contains(s.hidden().id(), s.visible().id());
    }

    @Test
    public void archivedLinksFromTheAbsenceIntervalAreNotBrowsable() {
        Scenario s = rejoined();
        var forReader = archive.browse(s.reader(), s.conversation(), "LINK", null, null, null, 50, null);
        assertThat(forReader.items()).extracting(i -> i.messageId()).containsExactly(s.visible().id());
        var forOwner = archive.browse(s.owner(), s.conversation(), "LINK", null, null, null, 50, null);
        assertThat(forOwner.items()).extracting(i -> i.messageId()).contains(s.hidden().id(), s.visible().id());
    }

    @Test
    public void summaryWindowExcludesTheAbsenceInterval() {
        Scenario s = rejoined();
        var forReader = summaryWindows.load(s.conversation(), s.reader(),
                new com.nexachat.summary.dto.SummaryRequest(com.nexachat.summary.model.SummaryScope.LAST_N, 50, null, null));
        assertThat(forReader.window().messages()).extracting(m -> m.id())
                .containsExactly(s.visible().id());
        var forOwner = summaryWindows.load(s.conversation(), s.owner(),
                new com.nexachat.summary.dto.SummaryRequest(com.nexachat.summary.model.SummaryScope.LAST_N, 50, null, null));
        assertThat(forOwner.window().messages()).extracting(m -> m.id())
                .contains(s.before().id(), s.hidden().id(), s.visible().id());
    }

    @Test
    public void askRetrievalAndSharedAnswersExcludeTheAbsenceInterval() {
        Scenario s = rejoined();
        Instant readerJoined = jdbc.queryForObject(
                "SELECT joined_at FROM conversation_members WHERE conversation_id=? AND user_id=?",
                Timestamp.class, s.conversation(), s.reader()).toInstant();
        assertThat(ragIndex.lexicalCandidates(s.conversation(), List.of("needle"), 50, readerJoined))
                .extracting(m -> m.id()).containsExactly(s.visible().id());
        assertThat(ragIndex.recentMessages(s.conversation(), 50, readerJoined))
                .extracting(m -> m.id()).containsExactly(s.visible().id());
        assertThat(retrieval.hasContentBeforeAdmission(s.conversation(), readerJoined)).isTrue();
        Instant ownerJoined = jdbc.queryForObject(
                "SELECT joined_at FROM conversation_members WHERE conversation_id=? AND user_id=?",
                Timestamp.class, s.conversation(), s.owner()).toInstant();
        assertThat(retrieval.hasContentBeforeAdmission(s.conversation(), ownerJoined)).isFalse();
    }

    @Test
    public void editResponseOmitsTheQuoteOfAMessageOutsideAdmission() {
        var owner = user("Owner");
        var reader = user("Reader");
        UUID conversation = group(owner, reader);
        MessageResponse target = send(owner.getId(), conversation, "needle quoted target");
        MessageResponse quoting = messages.send(reader.getId(), conversation, new SendMessageRequest(
                UUID.randomUUID(), "TEXT", "needle quoting line", target.id(), List.of())).message();
        groups.removeMember(owner.getId(), conversation, reader.getId());
        groups.addMembers(owner.getId(), conversation,
                new AddMemberRequest(List.of(reader.getId())));
        Instant joined = Instant.now();
        jdbc.update("UPDATE messages SET created_at=? WHERE conversation_id=?",
                Timestamp.from(joined.minusSeconds(1)), conversation);
        jdbc.update("UPDATE conversation_members SET joined_at=? WHERE conversation_id=? AND user_id=?",
                Timestamp.from(joined), conversation, reader.getId());
        jdbc.update("UPDATE conversation_members SET joined_at=? WHERE conversation_id=? AND user_id=?",
                Timestamp.from(joined.minusSeconds(60)), conversation, owner.getId());
        jdbc.update("UPDATE messages SET created_at=? WHERE id=?",
                Timestamp.from(joined.plusSeconds(1)), quoting.id());

        MessageResponse edited = messages.edit(reader.getId(), conversation, quoting.id(),
                new com.nexachat.message.dto.EditMessageRequest("needle edited line"));
        assertThat(edited.content()).isEqualTo("needle edited line");
        assertThat(edited.replyTo()).isNull();
        assertThat(edited.replyToId()).isEqualTo(target.id());
    }

    @Test
    public void aRejoinedMemberCannotEditOrDeleteAMessageFromTheirAbsence() {
        Scenario s = rejoined();
        // The fence answers MESSAGE_NOT_FOUND (not NOT_MESSAGE_AUTHOR): the
        // re-admitted member must not be able to probe or mutate pre-join
        // content at all.
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> messages.edit(s.reader(), s.conversation(),
                        s.hidden().id(),
                        new com.nexachat.message.dto.EditMessageRequest("edited gap message")))
                .isInstanceOfSatisfying(com.nexachat.common.error.ApiException.class, e ->
                        assertThat(e.getCode()).isEqualTo(com.nexachat.common.error.ApiErrorCode.MESSAGE_NOT_FOUND));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> messages.delete(
                        s.reader(), s.conversation(), s.hidden().id()))
                .isInstanceOfSatisfying(com.nexachat.common.error.ApiException.class, e ->
                        assertThat(e.getCode()).isEqualTo(com.nexachat.common.error.ApiErrorCode.MESSAGE_NOT_FOUND));
        // The message is untouched.
        assertThat(messages.getHistory(s.owner(), s.conversation(), null, null, 50).items())
                .extracting(MessageResponse::id).contains(s.hidden().id());
    }

    @Test
    public void aGroupAdminAdmittedOnlyAfterTheMessageCannotDeleteIt() {
        Scenario s = rejoined();
        var lateAdmin = user("LateAdmin");
        groups.addMembers(s.owner(), s.conversation(),
                new AddMemberRequest(List.of(lateAdmin.getId())));
        // Admin role granted strictly after the hidden message's created_at.
        jdbc.update("UPDATE conversation_members SET role='ADMIN', joined_at=?"
                        + " WHERE conversation_id=? AND user_id=?",
                Timestamp.from(Instant.now().plusSeconds(5)), s.conversation(), lateAdmin.getId());

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> messages.delete(
                        lateAdmin.getId(), s.conversation(), s.hidden().id()))
                .isInstanceOfSatisfying(com.nexachat.common.error.ApiException.class, e ->
                        assertThat(e.getCode()).isEqualTo(com.nexachat.common.error.ApiErrorCode.MESSAGE_NOT_FOUND));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> messages.edit(
                        lateAdmin.getId(), s.conversation(), s.hidden().id(),
                        new com.nexachat.message.dto.EditMessageRequest("admin edit")))
                .isInstanceOfSatisfying(com.nexachat.common.error.ApiException.class, e ->
                        assertThat(e.getCode()).isEqualTo(com.nexachat.common.error.ApiErrorCode.MESSAGE_NOT_FOUND));
    }

    @Test
    public void aRejoinedMemberCannotReplyToAMessageFromTheirAbsence() {
        Scenario s = rejoined();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> messages.send(s.reader(), s.conversation(),
                        new SendMessageRequest(UUID.randomUUID(), "TEXT", "quoting the gap", s.hidden().id(), List.of())))
                .isInstanceOfSatisfying(com.nexachat.common.error.ApiException.class, e ->
                        assertThat(e.getCode()).isEqualTo(com.nexachat.common.error.ApiErrorCode.MESSAGE_NOT_FOUND));
        MessageResponse reply = messages.send(s.reader(), s.conversation(),
                new SendMessageRequest(UUID.randomUUID(), "TEXT", "quoting what I can see", s.visible().id(), List.of()))
                .message();
        assertThat(reply.replyTo()).isNotNull();
        assertThat(reply.replyTo().id()).isEqualTo(s.visible().id());
    }

    @Test
    public void anUninterruptedMemberStillSeesEverything() {
        var owner = user("Owner");
        var reader = user("Reader");
        UUID conversation = group(owner, reader);
        MessageResponse first = send(owner.getId(), conversation, "needle one");
        MessageResponse second = send(owner.getId(), conversation, "needle two");
        assertThat(messages.getHistory(reader.getId(), conversation, null, null, 50).items())
                .extracting(MessageResponse::id).contains(first.id(), second.id());
        assertThat(messages.search(reader.getId(), conversation, "needle", 50, null).items())
                .extracting(MessageResponse::id).contains(first.id(), second.id());
    }

    @Test
    public void archiveBrowseAndStarredLookupEnforceSuppressionAndAdmissionBoundaries() {
        Scenario s = rejoined();
        MessageResponse suppressedLink = messages.send(s.owner(), s.conversation(), new SendMessageRequest(
                UUID.randomUUID(), "TEXT", "https://example.test/blocked-link", null, List.of())).message();
        jdbc.update("UPDATE messages SET peer_suppressed = true WHERE id = ?", suppressedLink.id());

        var readerArchive = archive.browse(s.reader(), s.conversation(), "LINK", null, null, null, 50, null);
        assertThat(readerArchive.items()).extracting(i -> i.messageId())
                .doesNotContain(suppressedLink.id(), s.hidden().id())
                .contains(s.visible().id());
        var ownerArchive = archive.browse(s.owner(), s.conversation(), "LINK", null, null, null, 50, null);
        assertThat(ownerArchive.items()).extracting(i -> i.messageId())
                .contains(suppressedLink.id(), s.visible().id());

        // Even if a stale star row pre-dates removal/rejoin, starred lookup enforces joined_at.
        jdbc.update("INSERT INTO message_stars (user_id, message_id) VALUES (?, ?)",
                s.reader(), s.hidden().id());
        assertThat(stars.listStarred(s.reader(), 50, null).items())
                .extracting(i -> i.message().id())
                .doesNotContain(s.hidden().id());
    }

    private MessageResponse send(UUID user, UUID conversation, String content) {
        return messages.send(user, conversation,
                new SendMessageRequest(UUID.randomUUID(), "TEXT", content, null, List.of())).message();
    }
}