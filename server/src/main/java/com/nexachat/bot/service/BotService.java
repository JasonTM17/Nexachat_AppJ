package com.nexachat.bot.service;


import com.nexachat.bot.support.BotCatalog;
import com.nexachat.bot.support.BotCommandRouter;
import com.nexachat.bot.support.BotCommands;
import com.nexachat.bot.repository.BotRegistryRepository;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.entity.ConversationMember;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.message.entity.Message;
import com.nexachat.message.dto.MessageRow;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
public class BotService {
    public static final int MAX_INSTALLED_BOTS = 32;
    public static final int DEFAULT_DISCOVER_LIMIT = 20;
    public static final int MAX_DISCOVER_LIMIT = BotRegistryRepository.MAX_PAGE_LIMIT;

    /** Wire page returned by the additive bounded discovery route. */
    public record BotPage(List<BotCatalog.BotDto> items, String nextCursor) {
        public BotPage {
            items = List.copyOf(items);
        }
    }

    private static final Comparator<BotCatalog.BotDto> DISPLAY_ORDER = (left, right) -> {
        boolean leftBuiltin = BotCatalog.KIND_BUILTIN.equals(left.kind());
        boolean rightBuiltin = BotCatalog.KIND_BUILTIN.equals(right.kind());
        if (leftBuiltin != rightBuiltin) {
            return leftBuiltin ? -1 : 1;
        }
        if (leftBuiltin) {
            return left.id().compareTo(right.id());
        }
        int byUsername = left.username().compareTo(right.username());
        return byUsername != 0 ? byUsername : left.id().compareTo(right.id());
    };

    private final JdbcTemplate jdbc;
    private final ConversationRepository conversations;
    private final ConversationMemberRepository members;
    private final UserRepository users;
    private final UserBlockRepository blocks;
    private final BotRegistryRepository registry;
    private final BotCommands commands = new BotCommands();
    private final BotCommandRouter router = new BotCommandRouter(commands);

    public BotService(JdbcTemplate jdbc, ConversationRepository conversations,
                      ConversationMemberRepository members, UserRepository users,
                      UserBlockRepository blocks, BotRegistryRepository registry) {
        this.jdbc = jdbc;
        this.conversations = conversations;
        this.members = members;
        this.users = users;
        this.blocks = blocks;
        this.registry = registry;
    }

    @Transactional(readOnly = true)
    public List<BotCatalog.BotDto> catalog() {
        List<BotRegistryRepository.BotProfile> profiles =
                registry.listAvailable(BotRegistryRepository.MAX_PAGE_LIMIT);
        Map<UUID, List<BotRegistryRepository.StoredCommand>> commandsByBot =
                loadCommands(profiles);
        return profiles.stream()
                .map(profile -> dto(profile, false, commandsByBot))
                .toList();
    }

    @Transactional(readOnly = true)
    public BotPage discover(String q, Integer limit, String cursor) {
        int pageSize = limit == null ? DEFAULT_DISCOVER_LIMIT : limit;
        if (pageSize < 1 || pageSize > MAX_DISCOVER_LIMIT) {
            throw validation("limit must be between 1 and " + MAX_DISCOVER_LIMIT, "limit");
        }
        BotRegistryRepository.DiscoveryPage page;
        try {
            page = registry.discover(q, pageSize, cursor);
        } catch (IllegalArgumentException invalid) {
            throw validation(invalid.getMessage() == null ? "Invalid discovery request" : invalid.getMessage(),
                    discoveryField(invalid.getMessage()));
        } catch (org.springframework.dao.InvalidDataAccessApiUsageException invalid) {
            // @Repository proxies translate the repository's IllegalArgumentException
            // (cursor/query validation) into Spring's DataAccess usage exception.
            if (invalid.getCause() instanceof IllegalArgumentException argument) {
                throw validation(argument.getMessage() == null ? "Invalid discovery request" : argument.getMessage(),
                        discoveryField(argument.getMessage()));
            }
            throw invalid;
        }
        Map<UUID, List<BotRegistryRepository.StoredCommand>> commandsByBot =
                loadCommands(page.items());
        List<BotCatalog.BotDto> items = page.items().stream()
                .map(profile -> dto(profile, false, commandsByBot))
                .toList();
        return new BotPage(items, page.nextCursor());
    }

    @Transactional(readOnly = true)
    public BotCatalog.ConversationBotsDto list(UUID caller, UUID conversationId) {
        Conversation conversation = conversations.findById(conversationId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND));
        return state(conversation, requireRole(caller, conversationId), caller);
    }

    @Transactional
    public BotCatalog.ConversationBotsDto setInstalled(UUID caller, UUID conversationId, String username, boolean install) {
        Conversation preRead = conversations.findById(conversationId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND));
        requireRole(caller, conversationId);
        String normalized = username == null ? null : username.trim().toLowerCase(Locale.ROOT);
        BotRegistryRepository.BotProfile target = registry.findByUsername(normalized)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Unknown bot username"));

        // Canonical parent order: sorted users -> sorted bot rows -> conversation.
        List<UUID> userParents = new ArrayList<>();
        userParents.add(caller);
        if (preRead.getType() == Conversation.Type.DIRECT && preRead.getDirectKey() != null) {
            for (String peer : preRead.getDirectKey().split(":", -1)) {
                try {
                    userParents.add(UUID.fromString(peer));
                } catch (IllegalArgumentException ignored) {
                    // Charset is DDL-tied to the DIRECT type; ignore only malformed legacy data.
                }
            }
        }
        userParents.addAll(registry.installedParentUserIds(conversationId));
        userParents.add(target.id());
        if (target.ownerId() != null) {
            userParents.add(target.ownerId());
        }
        users.lockForShareSorted(userParents.stream().filter(Objects::nonNull).distinct().toList());

        List<UUID> botIds = new ArrayList<>(registry.installed(conversationId).stream()
                .map(installed -> installed.profile().id())
                .toList());
        botIds.add(target.id());
        registry.lockForShareSorted(botIds);

        Conversation conversation = conversations.findByIdForUpdate(conversationId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND));
        ConversationMember.Role role = requireRole(caller, conversationId);
        if (conversation.getType() == Conversation.Type.GROUP && role != ConversationMember.Role.ADMIN) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Group admin role required");
        }
        String unavailable = unavailableToCaller(conversation, caller);
        if (unavailable != null) {
            throw ApiException.of("E2EE".equals(unavailable) ? ApiErrorCode.E2EE_AI_UNAVAILABLE : ApiErrorCode.BLOCKED,
                    "Bots are unavailable in this conversation");
        }
        // Fresh locked bot state. Removal of an installed unavailable bot stays allowed.
        if (install && registry.findAvailableById(target.id()).isEmpty()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Bot is unavailable");
        }
        List<UUID> installedIds = jdbc.queryForList(
                "SELECT bot_id FROM conversation_bots WHERE conversation_id=? ORDER BY bot_id",
                UUID.class, conversationId);
        if (install) {
            if (!installedIds.contains(target.id())) {
                if (installedIds.size() >= MAX_INSTALLED_BOTS) {
                    throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Installed bot quota exceeded",
                            Map.of("field", "bots", "reason", "quota", "limit", MAX_INSTALLED_BOTS));
                }
                jdbc.update("INSERT INTO conversation_bots (conversation_id,bot_id,installed_by) VALUES (?,?,?) ON CONFLICT DO NOTHING",
                        conversationId, target.id(), caller);
            }
        } else {
            jdbc.update("DELETE FROM conversation_bots WHERE conversation_id=? AND bot_id=?", conversationId, target.id());
        }
        return state(conversation, role, caller);
    }

    private ConversationMember.Role requireRole(UUID caller, UUID conversationId) {
        return members.findCurrentRole(conversationId, caller)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a member of this conversation"));
    }

    private BotCatalog.ConversationBotsDto state(Conversation conversation, ConversationMember.Role role, UUID caller) {
        String unavailable = unavailableToCaller(conversation, caller);
        return new BotCatalog.ConversationBotsDto(completeBots(conversation.getId()),
                unavailable == null && (conversation.getType() == Conversation.Type.DIRECT || role == ConversationMember.Role.ADMIN),
                unavailable == null, unavailable);
    }

    /** Complete installed set (including unavailable rows) plus available uninstalled built-ins. */
    private List<BotCatalog.BotDto> completeBots(UUID conversationId) {
        List<BotRegistryRepository.InstalledBot> installedBots = registry.installed(conversationId);
        List<BotRegistryRepository.BotProfile> builtins = registry.availableBuiltins();
        List<UUID> ids = new ArrayList<>(installedBots.size() + builtins.size());
        for (BotRegistryRepository.InstalledBot installed : installedBots) {
            ids.add(installed.profile().id());
        }
        for (BotRegistryRepository.BotProfile builtin : builtins) {
            ids.add(builtin.id());
        }
        Map<UUID, List<BotRegistryRepository.StoredCommand>> commandsByBot =
                registry.commandsByBotIds(ids);
        Map<UUID, BotCatalog.BotDto> byId = new LinkedHashMap<>();
        for (BotRegistryRepository.InstalledBot installed : installedBots) {
            BotRegistryRepository.BotProfile profile = installed.profile();
            byId.put(profile.id(), dto(profile, true, commandsByBot));
        }
        for (BotRegistryRepository.BotProfile builtin : builtins) {
            byId.putIfAbsent(builtin.id(), dto(builtin, false, commandsByBot));
        }
        List<BotCatalog.BotDto> bots = new ArrayList<>(byId.values());
        bots.sort(DISPLAY_ORDER);
        return List.copyOf(bots);
    }

    private Map<UUID, List<BotRegistryRepository.StoredCommand>> loadCommands(
            List<BotRegistryRepository.BotProfile> profiles) {
        if (profiles.isEmpty()) {
            return Map.of();
        }
        return registry.commandsByBotIds(
                profiles.stream().map(BotRegistryRepository.BotProfile::id).toList());
    }

    private BotCatalog.BotDto dto(BotRegistryRepository.BotProfile profile, boolean installed,
                                  Map<UUID, List<BotRegistryRepository.StoredCommand>> commandsByBot) {
        List<BotRegistryRepository.StoredCommand> stored =
                commandsByBot.getOrDefault(profile.id(), List.of());
        List<BotCatalog.BotCommandDto> botCommands =
                registry.commandDtos(profile.username(), stored);
        return BotRegistryRepository.toDto(profile, installed, botCommands);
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

    /**
     * Dynamic route over the current installed profiles and authoritative
     * commands. Callers consume Builtin now; plan 03-06 consumes External and
     * the deterministic SYSTEM Notice, so no queue stub exists here.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public BotCommandRouter.RouteResult route(Conversation conversation, MessageRow source) {
        if (source == null || source.type() != Message.Type.TEXT || source.deletedAt() != null
                || source.content() == null || !source.content().startsWith("/")
                || unavailableForDispatch(conversation) != null) {
            return new BotCommandRouter.None();
        }
        requireRole(source.senderId(), conversation.getId());
        boolean fromBot = users.findAccountKindById(source.senderId())
                .map(kind -> kind == User.AccountKind.BOT)
                .orElse(true) || BotCatalog.isBot(source.senderId());
        if (fromBot) {
            return new BotCommandRouter.None();
        }
        List<BotRegistryRepository.InstalledBot> installedRows = registry.installed(conversation.getId());
        Map<UUID, List<BotRegistryRepository.StoredCommand>> commandsByBot =
                registry.commandsByBotIds(installedRows.stream()
                        .map(installedBot -> installedBot.profile().id()).toList());
        List<BotCommandRouter.InstalledBot> installed = installedRows.stream()
                .map(installedBot -> routedBot(installedBot, commandsByBot))
                .toList();
        return router.route(new BotCommandRouter.Source(source.id(), source.senderId(),
                source.createdAt(), source.content(), false), installed);
    }

    /** Existing built-in reply path; external and notice routes are handled by 03-06. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<BotCommands.Reply> replyFor(Conversation conversation, MessageRow source) {
        return switch (route(conversation, source)) {
            case BotCommandRouter.Builtin builtin -> Optional.of(builtin.reply());
            case BotCommandRouter.External ignored -> Optional.empty();
            case BotCommandRouter.Notice ignored -> Optional.empty();
            case BotCommandRouter.None ignored -> Optional.empty();
        };
    }

    private BotCommandRouter.InstalledBot routedBot(
            BotRegistryRepository.InstalledBot installed,
            Map<UUID, List<BotRegistryRepository.StoredCommand>> commandsByBot) {
        BotRegistryRepository.BotProfile profile = installed.profile();
        return new BotCommandRouter.InstalledBot(
                profile.id(), profile.username(), profile.displayName(), profile.description(),
                profile.kind(), profile.enabled(), profile.metadataVersion(),
                registry.commandDtos(profile.username(),
                        commandsByBot.getOrDefault(profile.id(), List.of())));
    }

    private static ApiException validation(String message, String field) {
        return ApiException.of(ApiErrorCode.VALIDATION_FAILED, message, Map.of("field", field));
    }

    private static String discoveryField(String message) {
        String lower = message == null ? "" : message.toLowerCase(Locale.ROOT);
        return lower.contains("cursor") ? "cursor" : "q";
    }
}
