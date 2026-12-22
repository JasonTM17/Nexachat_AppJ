package com.nexachat.bot;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.Conversation;
import com.nexachat.conversation.ConversationMember;
import com.nexachat.conversation.ConversationMemberRepository;
import com.nexachat.conversation.ConversationRepository;
import com.nexachat.message.Message;
import com.nexachat.message.dto.MessageRow;
import com.nexachat.user.UserBlockRepository;
import com.nexachat.user.UserRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class BotService {
    private final JdbcTemplate jdbc;
    private final ConversationRepository conversations;
    private final ConversationMemberRepository members;
    private final UserRepository users;
    private final UserBlockRepository blocks;
    private final BotCommands commands = new BotCommands();
    public BotService(JdbcTemplate jdbc, ConversationRepository conversations,
                      ConversationMemberRepository members, UserRepository users, UserBlockRepository blocks) {
        this.jdbc = jdbc; this.conversations = conversations; this.members = members; this.users = users; this.blocks = blocks;
    }
    public List<BotCatalog.BotDto> catalog() { return BotCatalog.dtos(Set.of()); }

    @Transactional(readOnly = true)
    public BotCatalog.ConversationBotsDto list(UUID caller, UUID conversationId) {
        Conversation conversation = conversations.findById(conversationId)
            .orElseThrow(() -> ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND));
        return state(conversation, requireRole(caller, conversationId), caller);
    }
    @Transactional
    public BotCatalog.ConversationBotsDto setInstalled(UUID caller, UUID conversationId, String username, boolean install) {
        // Same user-before-conversation order as message and group relationship writers.
        users.lockForKeyShareSorted(List.of(caller));
        Conversation conversation = conversations.findByIdForUpdate(conversationId)
            .orElseThrow(() -> ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND));
        var role = requireRole(caller, conversationId);
        if (conversation.getType() == Conversation.Type.GROUP && role != ConversationMember.Role.ADMIN) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Group admin role required");
        }
        String unavailable = unavailableToCaller(conversation, caller);
        if (unavailable != null) {
            throw ApiException.of("E2EE".equals(unavailable) ? ApiErrorCode.E2EE_AI_UNAVAILABLE : ApiErrorCode.BLOCKED,
                "Bots are unavailable in this conversation");
        }
        var bot = BotCatalog.find(username).orElseThrow(() -> ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Unknown bot username"));
        if (install) {
            jdbc.update("INSERT INTO conversation_bots (conversation_id,bot_id,installed_by) VALUES (?,?,?) ON CONFLICT DO NOTHING",
                conversationId, bot.id(), caller);
        } else {
            jdbc.update("DELETE FROM conversation_bots WHERE conversation_id=? AND bot_id=?", conversationId, bot.id());
        }
        return state(conversation, role, caller);
    }
    private ConversationMember.Role requireRole(UUID caller, UUID conversationId) {
        return members.findCurrentRole(conversationId, caller)
            .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a member of this conversation"));
    }
    private BotCatalog.ConversationBotsDto state(Conversation conversation, ConversationMember.Role role, UUID caller) {
        String unavailable = unavailableToCaller(conversation, caller);
        return new BotCatalog.ConversationBotsDto(BotCatalog.dtos(installed(conversation.getId())),
            unavailable == null && (conversation.getType() == Conversation.Type.DIRECT || role == ConversationMember.Role.ADMIN),
            unavailable == null, unavailable);
    }
    private Set<UUID> installed(UUID conversationId) {
        return new HashSet<>(jdbc.queryForList("SELECT bot_id FROM conversation_bots WHERE conversation_id=?", UUID.class, conversationId));
    }
    /** Outward state reveals only a block created by this caller, matching ordinary chat privacy. */
    private String unavailableToCaller(Conversation conversation, UUID caller) {
        if (conversation.isE2eeEnabled()) return "E2EE";
        if (conversation.getType() == Conversation.Type.DIRECT) {
            String[] peers = conversation.getDirectKey().split(":", -1);
            UUID first = UUID.fromString(peers[0]), second = UUID.fromString(peers[1]);
            UUID peer = caller.equals(first) ? second : first;
            if (blocks.existsByBlocker_IdAndBlocked_Id(caller, peer)) return "BLOCKED";
        }
        return null;
    }
    /** Internal processing must remain disabled for either block direction without exposing that edge. */
    private String unavailableForDispatch(Conversation conversation) {
        if (conversation.isE2eeEnabled()) return "E2EE";
        if (conversation.getType() == Conversation.Type.DIRECT) {
            String[] peers = conversation.getDirectKey().split(":", -1);
            if (blocks.existsBetweenEitherDirection(UUID.fromString(peers[0]), UUID.fromString(peers[1]))) return "BLOCKED";
        }
        return null;
    }
    /** Internal call only: the sender and conversation locks are already held by MessageService.send. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<BotCommands.Reply> replyFor(Conversation conversation, MessageRow source) {
        if (BotCatalog.isBot(source.senderId()) || source.type() != Message.Type.TEXT || source.deletedAt() != null
                || source.content() == null || !source.content().startsWith("/") || unavailableForDispatch(conversation) != null) {
            return Optional.empty();
        }
        requireRole(source.senderId(), conversation.getId());
        Set<UUID> enabled = installed(conversation.getId());
        return commands.respond(source.id(), source.createdAt(), source.content(),
            BotCatalog.all().stream().filter(bot -> enabled.contains(bot.id())).toList());
    }
}
