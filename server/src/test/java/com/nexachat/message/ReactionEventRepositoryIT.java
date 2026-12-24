package com.nexachat.message;

import com.nexachat.conversation.service.GroupService;
import com.nexachat.conversation.dto.CreateGroupRequest;
import com.nexachat.message.dto.MessageResponse;
import com.nexachat.message.dto.ReactionEventId;
import com.nexachat.message.dto.SendMessageRequest;
import com.nexachat.testutil.ItPhoneRanges;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.message.repository.ReactionEventRepository;
import com.nexachat.message.service.MessageService;
/**
 * B-M4 regression: the delta-sync reaction feed must not leak reaction events
 * of {@code peer_suppressed} messages to anyone but the sender — the blocked
 * peer cannot see the hidden message, so its reaction updates must not
 * reveal that the message (or its reactions) exist.
 */
@SpringBootTest
@ActiveProfiles("it")
public class ReactionEventRepositoryIT {

    private static final String PHONE_PREFIX = ItPhoneRanges.prefixFor(ReactionEventRepositoryIT.class);

    @DynamicPropertySource
    public static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> env("IT_DB_URL", "jdbc:postgresql://localhost:5433/nexachat_test"));
        registry.add("spring.datasource.username", () -> env("IT_DB_USER", "nexachat"));
        registry.add("spring.datasource.password", () -> env("IT_DB_PASSWORD", "nexachat"));
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "8");
        registry.add("nexachat.scheduled.enabled", () -> "false");
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    @Autowired
    private ReactionEventRepository reactionEvents;
    @Autowired
    private UserRepository users;
    @Autowired
    private GroupService groups;
    @Autowired
    private MessageService messages;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformTransactionManager transactionManager;

    private final AtomicInteger phones = new AtomicInteger();

    @BeforeEach
    public void cleanFixtures() {
        // Conversations first (their members/messages/events cascade), then users.
        jdbc.update("DELETE FROM conversations WHERE id IN ("
                + "SELECT DISTINCT m.conversation_id FROM conversation_members m "
                + "JOIN users u ON u.id = m.user_id WHERE u.phone LIKE ?)", PHONE_PREFIX + "%");
        jdbc.update("DELETE FROM users WHERE phone LIKE ?", PHONE_PREFIX + "%");
    }

    private User user(String name) {
        return users.save(User.create(
                PHONE_PREFIX + String.format("%05d", phones.incrementAndGet()),
                "x".repeat(60), name));
    }

    @Test
    public void syncEventIdsExcludePeerSuppressedMessagesForNonSendersButNotForTheSender() {
        User sender = user("Sender");
        User peer = user("Peer");
        User fixture = user("Passive fixture");
        UUID conversation = groups.createGroup(sender.getId(),
                new CreateGroupRequest("Reaction leak", List.of(peer.getId(), fixture.getId()))).id();

        MessageResponse visible = messages.send(sender.getId(), conversation, new SendMessageRequest(
                UUID.randomUUID(), "TEXT", "visible reaction target", null, List.of())).message();
        MessageResponse suppressed = messages.send(sender.getId(), conversation, new SendMessageRequest(
                UUID.randomUUID(), "TEXT", "suppressed reaction target", null, List.of())).message();
        jdbc.update("UPDATE messages SET peer_suppressed = true WHERE id = ?", suppressed.id());

        // The append path is @Modifying and serializes on the conversation
        // advisory lock, so the inserts run in one short transaction.
        new TransactionTemplate(transactionManager).execute(status -> {
            reactionEvents.lockConversationEvents(conversation);
            reactionEvents.insert(conversation, visible.id(), peer.getId(), "\uD83D\uDC4D", "ADD");
            reactionEvents.insert(conversation, suppressed.id(), peer.getId(), "\uD83D\uDC4D", "ADD");
            return null;
        });

        Instant since = Instant.now().minusSeconds(120);
        List<ReactionEventId> forPeer = reactionEvents.findSyncEventIdsSince(
                peer.getId(), conversation, since, null, 10);
        assertThat(forPeer).extracting(ReactionEventId::getMessageId)
                .containsExactly(visible.id());

        List<ReactionEventId> forSender = reactionEvents.findSyncEventIdsSince(
                sender.getId(), conversation, since, null, 10);
        assertThat(forSender).extracting(ReactionEventId::getMessageId)
                .containsExactlyInAnyOrder(visible.id(), suppressed.id());
    }
}
