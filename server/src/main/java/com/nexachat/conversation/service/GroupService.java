package com.nexachat.conversation.service;


import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.entity.ConversationMember;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.event.ConversationMembershipChangedEvent;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.conversation.event.ConversationUpdatedEvent;
import com.nexachat.conversation.support.GroupCallPresence;
import com.nexachat.attachment.controller.AvatarController.AvatarResponse;
import com.nexachat.attachment.service.AvatarReferenceCoordinator;
import com.nexachat.attachment.support.AvatarUrlPolicy;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.attachment.support.StorageTransactionCleanup;
import com.nexachat.attachment.support.UploadAdmission;
import com.nexachat.common.util.MagicBytes;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.dto.AddMemberRequest;
import com.nexachat.conversation.dto.ConversationMemberView;
import com.nexachat.conversation.dto.ConversationResponse;
import com.nexachat.conversation.dto.ConversationUpdatePayload;
import com.nexachat.conversation.dto.CreateGroupRequest;
import com.nexachat.conversation.dto.MemberResponse;
import com.nexachat.conversation.dto.PatchGroupRequest;
import com.nexachat.contact.service.ContactAliasResolver;
import com.nexachat.message.repository.MessageAttachmentRepository;
import com.nexachat.message.service.MessageService;
import com.nexachat.user.support.ActiveUserSupport;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.broker.AbstractBrokerMessageHandler;
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.simp.user.SimpSession;
import org.springframework.messaging.simp.user.SimpSubscription;
import org.springframework.messaging.simp.user.SimpUser;
import org.springframework.messaging.simp.user.SimpUserRegistry;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.socket.messaging.SessionUnsubscribeEvent;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.regex.Pattern;

/**
 * GROUP use cases (plan §10.2, phase-08): create, member add/remove, self-leave,
 * rename/avatar. The DIRECT path lives in {@link ConversationService} — this
 * service only accepts {@code type='GROUP'} conversations.
 *
 * <p><b>Invariants:</b>
 * <ul>
 *   <li>A GROUP has ≥ 2 people at creation: creator (ADMIN) plus ≥ 1 listed
 *       member (deduped, creator-skipped) — phase-08 "≥2 members".</li>
 *   <li>The member cap ({@code nexachat.group.max-members}) bounds every
 *       membership entry path, creation included: creator plus listed members
 *       must fit inside it → {@code VALIDATION_FAILED}.</li>
 *   <li>A group with members must keep ≥ 1 ADMIN: the SOLE admin cannot leave
 *       or be removed while other members remain → {@code VALIDATION_FAILED}
 *       (a domain invariant, not a permission question — no caller may break
 *       it, hence 400 not 403). The client must promote another admin first;
 *       an admin-promotion endpoint is intentionally out of scope.</li>
 *   <li>The LAST member may leave — the conversation row, title and message
 *       history are NOT deleted; the group simply becomes unowned (nobody can
 *       read or act on it: every member op fails {@code NOT_MEMBER}).</li>
 * </ul>
 *
 * <p><b>Side effects:</b> every mutation that changes visible state writes a
 * {@code SYSTEM} message via {@link MessageService#postSystemMessage} (so the
 * same persist-before-broadcast path delivers {@code MESSAGE_CREATED}), then
 * publishes a {@link ConversationUpdatedEvent} that fans out
 * {@code CONVERSATION_UPDATED} to the topic plus every affected
 * {@code /user/queue/inbox} — including users who just stopped being members
 * ({@link ConversationUpdatedEvent#extraAudienceUserIds()}).
 */
@Service
public class GroupService {

    private static final Logger log = LoggerFactory.getLogger(GroupService.class);

    public static final int MAX_TITLE_LENGTH = 80;
    public static final int MAX_AVATAR_URL_LENGTH = 255;
    private static final String FILES_PATH = "/api/v1/files/";
    private static final Pattern ATTACHMENT_STORAGE_KEY =
            Pattern.compile("^attachments/[0-9a-fA-F-]{36}\\.[a-z0-9]+$");

    private final ConversationRepository conversationRepository;
    private final ConversationMemberRepository memberRepository;
    private final UserRepository userRepository;
    private final UserBlockRepository blockRepository;
    private final MessageAttachmentRepository attachmentRepository;
    private final MessageService messageService;
    private final ApplicationEventPublisher eventPublisher;
    private final StorageService storageService;
    private final AvatarReferenceCoordinator avatarReferenceCoordinator;
    private final UploadAdmission uploadAdmission;
    private final ObjectProvider<PlatformTransactionManager> transactionManagerProvider;
    private final SimpUserRegistry simpUserRegistry;
    private final AbstractBrokerMessageHandler simpleBrokerMessageHandler;
    private final GroupCallPresence groupCallPresence;
    private final int maxMembers;
    private ContactAliasResolver contactAliasResolver;

    @Autowired(required = false)
    void setContactAliasResolver(ContactAliasResolver contactAliasResolver) {
        this.contactAliasResolver = contactAliasResolver;
    }

    public GroupService(ConversationRepository conversationRepository,
                        ConversationMemberRepository memberRepository,
                        UserRepository userRepository,
                        MessageAttachmentRepository attachmentRepository,
                        MessageService messageService,
                        ApplicationEventPublisher eventPublisher,
                        StorageService storageService,
                        AvatarReferenceCoordinator avatarReferenceCoordinator,
                        UploadAdmission uploadAdmission,
                        SimpUserRegistry simpUserRegistry,
                        AbstractBrokerMessageHandler simpleBrokerMessageHandler,
                        ObjectProvider<PlatformTransactionManager> transactionManagerProvider,
                        UserBlockRepository blockRepository,
                        GroupCallPresence groupCallPresence,
                        @Value("${nexachat.group.max-members:100}") int maxMembers) {
        this.conversationRepository = conversationRepository;
        this.memberRepository = memberRepository;
        this.userRepository = userRepository;
        this.attachmentRepository = attachmentRepository;
        this.blockRepository = blockRepository;
        this.messageService = messageService;
        this.eventPublisher = eventPublisher;
        this.storageService = storageService;
        this.avatarReferenceCoordinator = avatarReferenceCoordinator;
        this.uploadAdmission = uploadAdmission;
        this.simpUserRegistry = simpUserRegistry;
        this.simpleBrokerMessageHandler = simpleBrokerMessageHandler;
        this.transactionManagerProvider = transactionManagerProvider;
        this.groupCallPresence = groupCallPresence;
        this.maxMembers = Math.max(2, maxMembers);
    }

    private TransactionTemplate avatarBindTransaction() {
        return new TransactionTemplate(transactionManagerProvider.getObject());
    }

    /**
     * Creates a GROUP conversation: creator becomes ADMIN, every listed member
     * becomes MEMBER, all in this one transaction. {@code memberIds} is
     * deduped and the creator is dropped if listed; at least two other members
     * must remain after block filtering (three distinct people including the
     * creator). A {@code SYSTEM} "created the group" line seeds the history
     * (and the denormalized last-message pointer, so the group surfaces in
     * inboxes immediately).
     *
     * @throws ApiException {@code VALIDATION_FAILED} (bad title /
     *                      roster below 3 / roster over the member cap),
     *                      {@code USER_NOT_FOUND} (creator or a
     *                      listed member does not exist)
     */
    @Transactional
    public ConversationResponse createGroup(UUID creatorId, CreateGroupRequest request) {
        ActiveUserSupport.requireHumanAccount(userRepository, creatorId);
        String title = normalizeTitle(request == null ? null : request.title());
        List<UUID> memberIds = dedupeExcluding(
                request == null ? null : request.memberIds(), creatorId);
        if (memberIds.size() > maxMembers * 2) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Group has reached maximum member capacity",
                    Map.of("limit", maxMembers));
        }
        // V38: a user the creator blocked — or who blocked the creator —
        // cannot be pulled into a new group. Filtering (not an error) keeps
        // the blocked direction indistinguishable from an ordinary skip.
        Set<UUID> blockRelated = new HashSet<>(
                blockRepository.findRelatedIdsEitherDirection(creatorId, memberIds));
        memberIds = memberIds.stream()
                .filter(id -> !blockRelated.contains(id))
                .toList();
        if (memberIds.size() < 2) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Group needs at least two other members");
        }
        // The same member cap the join, admin-add and approval paths enforce,
        // applied to the initial roster (creator + listed members): without it
        // a group could be born already past the limit every other entry path
        // then refuses. Checked after the block filter so the count matches
        // the rows actually inserted, and before the user locks so an
        // over-cap request holds nothing.
        if (memberIds.size() + 1 > maxMembers) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Group has reached maximum member capacity",
                    Map.of("limit", maxMembers));
        }
        List<UUID> userIdsToLock = new ArrayList<>(memberIds);
        userIdsToLock.add(creatorId);
        Map<UUID, User> lockedUsers = lockActiveUsers(userIdsToLock);
        User creator = lockedUsers.get(creatorId);
        List<User> members = memberIds.stream().map(lockedUsers::get).toList();

        Conversation conversation = Conversation.group(creator, title);
        conversationRepository.save(conversation);

        List<ConversationMember> rows = new ArrayList<>(members.size() + 1);
        rows.add(ConversationMember.join(
                conversation, creator, ConversationMember.Role.ADMIN));
        for (User member : members) {
            rows.add(ConversationMember.join(
                    conversation, member, ConversationMember.Role.MEMBER));
        }
        memberRepository.saveAll(rows);
        eventPublisher.publishEvent(new ConversationMembershipChangedEvent(
                conversation.getId(), List.of()));

        messageService.postSystemMessage(creatorId, conversation.getId(),
                creator.getDisplayName() + " created the group");
        publishUpdate(conversation, "CREATED", List.of());

        log.info("Group conversation {} created by {} with {} members",
                conversation.getId(), creatorId, rows.size());
        List<ConversationMemberView> memberViews = withContactAliases(
                creatorId, memberRepository.findMemberViews(conversation.getId()));
        return new ConversationResponse(
                conversation.getId(), conversation.getType().name(), memberViews,
                conversation.getCreatedAt(), false, conversation.isE2eeEnabled(),
                conversation.getDisappearingSeconds() == null
                        ? 0 : conversation.getDisappearingSeconds());
    }

    /**
     * Adds users to a GROUP — ADMIN only, idempotent: ids that already belong
     * to the group are skipped, not errors. One {@code SYSTEM} line is posted
     * per actually-added user ("Alice added Bob"), each broadcast as
     * {@code MESSAGE_CREATED}; one {@code CONVERSATION_UPDATED} snapshot then
     * covers the whole add.
     *
     * @throws ApiException {@code CONVERSATION_NOT_FOUND},
     *                      {@code VALIDATION_FAILED} (not a GROUP / empty
     *                      list), {@code NOT_MEMBER}, {@code NOT_ADMIN},
     *                      {@code USER_NOT_FOUND}
     */
    @Transactional
    public void addMembers(UUID callerId, UUID conversationId, AddMemberRequest request) {
        ActiveUserSupport.requireHumanAccount(userRepository, callerId);
        requireGroupAsMember(conversationId, callerId);
        ConversationMember caller = requireMember(conversationId, callerId);
        requireAdmin(caller);

        List<UUID> userIds = dedupeExcluding(
                request == null ? null : request.userIds(), null);
        if (userIds.isEmpty()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "userIds must not be empty");
        }
        if (userIds.size() > maxMembers) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Group has reached maximum member capacity",
                    Map.of("limit", maxMembers));
        }
        Set<UUID> preExisting = new HashSet<>(memberRepository.findMemberUserIds(conversationId));
        Set<UUID> preBlocked = new HashSet<>(blockRepository.findRelatedIdsEitherDirection(callerId, userIds));
        List<UUID> candidateIds = userIds.stream()
                .filter(id -> !preExisting.contains(id) && !preBlocked.contains(id))
                .toList();
        if (candidateIds.isEmpty()) {
            return;
        }
        if (preExisting.size() + candidateIds.size() > maxMembers) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Group has reached maximum member capacity",
                    Map.of("limit", maxMembers));
        }
        List<UUID> userIdsToLock = new ArrayList<>(candidateIds);
        userIdsToLock.add(callerId);
        Map<UUID, User> lockedUsers = lockActiveUsers(userIdsToLock);
        // The user parents are held first; take the conversation row as a full
        // lock at entry so the member INSERT (conversation FK) and the SYSTEM
        // lines cannot perform a key-share -> write upgrade later.
        Conversation conversation = lockGroup(conversationId);
        requireCurrentAdmin(conversationId, callerId);
        List<User> candidates = candidateIds.stream().map(lockedUsers::get).toList();

        Set<UUID> existing = new HashSet<>(memberRepository.findMemberUserIds(conversationId));
        // V38: candidates with a block edge to the adder (either direction)
        // are skipped like already-members — the add never starts, and the
        // block stays indistinguishable from an ordinary no-op.
        Set<UUID> blockRelated = new HashSet<>(
                blockRepository.findRelatedIdsEitherDirection(callerId,
                        candidates.stream().map(User::getId).toList()));
        List<User> toAdd = candidates.stream()
                .filter(user -> !existing.contains(user.getId())
                        && !blockRelated.contains(user.getId()))
                .toList();
        if (toAdd.isEmpty()) {
            return; // idempotent no-op: nothing changed → no message, no broadcast
        }
        // The same member cap the invite paths enforce, under the same
        // conversation row lock: without it a direct admin add could push a
        // group past the limit, after which every invite join and join-request
        // approval is refused permanently while admin adds keep succeeding.
        long memberCount = memberRepository.countByConversation_Id(conversationId);
        if (memberCount + toAdd.size() > maxMembers) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Group has reached maximum member capacity",
                    Map.of("limit", maxMembers));
        }

        String actorName = lockedUsers.get(callerId).getDisplayName();
        for (User user : toAdd) {
            memberRepository.save(ConversationMember.join(
                    conversation, user, ConversationMember.Role.MEMBER));
        }
        eventPublisher.publishEvent(new ConversationMembershipChangedEvent(
                conversationId, List.of()));
        for (User user : toAdd) {
            messageService.postSystemMessage(callerId, conversationId,
                    actorName + " added " + user.getDisplayName());
        }
        publishUpdate(conversation, "MEMBERS_ADDED", List.of());
        log.info("{} added {} member(s) to group {}", callerId, toAdd.size(), conversationId);
    }

    /**
     * Adds a member to a GROUP when joining via invite link or approval.
     * Checks that the conversation is a GROUP and that the member is not already present.
     * If already present, acts idempotently without re-posting a system message.
     * Posts a SYSTEM message and publishes CONVERSATION_UPDATED event.
     */
    @Transactional
    public void addMemberFromInvite(UUID userId, UUID conversationId, UUID approverId) {
        List<UUID> userIdsToLock = new ArrayList<>();
        userIdsToLock.add(userId);
        if (approverId != null) {
            userIdsToLock.add(approverId);
        }
        Map<UUID, User> lockedUsers = lockActiveUsers(userIdsToLock);
        User user = lockedUsers.get(userId);

        Conversation conversation = lockGroup(conversationId);
        if (memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)) {
            return; // Idempotent no-op
        }
        memberRepository.saveAndFlush(ConversationMember.join(
                conversation, user, ConversationMember.Role.MEMBER));
        eventPublisher.publishEvent(new ConversationMembershipChangedEvent(
                conversationId, List.of()));

        String text;
        if (approverId != null) {
            String approverName = lockedUsers.get(approverId).getDisplayName();
            text = approverName + " approved " + user.getDisplayName() + " to join the group";
        } else {
            text = user.getDisplayName() + " joined the group via invite link";
        }
        UUID actorId = approverId != null ? approverId : userId;
        messageService.postSystemMessage(actorId, conversationId, text);
        publishUpdate(conversation, "MEMBER_JOINED", List.of());
        log.info("User {} joined group {} via invite link (approver: {})", userId, conversationId, approverId);
    }

    /**
     * Removes a member — ADMIN removing another user, OR any member removing
     * themselves (self-leave via DELETE, per plan §10.2 "ADMIN hoặc chính
     * userId"). A non-self remove requires {@code NOT_MEMBER}-checked admin.
     *
     * @throws ApiException {@code CONVERSATION_NOT_FOUND},
     *                      {@code VALIDATION_FAILED} (not a GROUP / removing
     *                      the sole ADMIN while members remain),
     *                      {@code NOT_MEMBER} (caller or target),
     *                      {@code NOT_ADMIN}
     */
    @Transactional
    public void removeMember(UUID callerId, UUID conversationId, UUID targetUserId) {
        ActiveUserSupport.requireHumanAccount(userRepository, callerId);
        ActiveUserSupport.requireHumanAccount(userRepository, targetUserId);
        // The SYSTEM line's sender FK takes the acting user key-share; take it
        // before the conversation lock instead of after it.
        userRepository.lockForKeyShareSorted(List.of(callerId));
        Conversation conversation = lockConversationAsMember(conversationId, callerId);
        removeMemberInternal(conversation, callerId, targetUserId, false);
    }

    /**
     * Self-leave (POST /{id}/leave) — any member. Sole ADMIN with other
     * members remaining is rejected; the last member may leave (the empty
     * conversation persists — see class doc).
     */
    @Transactional
    public void leave(UUID callerId, UUID conversationId) {
        ActiveUserSupport.requireHumanAccount(userRepository, callerId);
        userRepository.lockForKeyShareSorted(List.of(callerId));
        Conversation conversation = lockConversationAsMember(conversationId, callerId);
        removeMemberInternal(conversation, callerId, callerId, false);
    }

    /**
     * Removes a user from a group as part of account deletion. Serializes on
     * the conversation row; when the departure would leave members but no admin,
     * promotes the earliest remaining member before the leave line is posted.
     * Self-leave from the app keeps using {@link #leave} and its validation.
     */
    @Transactional
    public void leaveForAccountDeletion(UUID userId, UUID conversationId) {
        // AccountDeletionService already holds this user row FOR UPDATE; the
        // explicit key-share documents and keeps the user -> conversation order
        // for any other caller of this entry point.
        userRepository.lockForKeyShareSorted(List.of(userId));
        Conversation conversation = lockGroup(conversationId);
        removeMemberInternal(conversation, userId, userId, true);
    }

    private void removeMemberInternal(Conversation conversation, UUID callerId, UUID targetUserId,
                                      boolean accountDeletion) {
        UUID conversationId = conversation.getId();
        ConversationMember caller = requireMember(conversationId, callerId);
        requireHumanMember(caller);
        boolean selfRemoval = targetUserId.equals(callerId);
        if (!selfRemoval) {
            // AuthZ before target resolution: a non-admin learns nothing about
            // other users' membership state.
            requireAdmin(caller);
        }
        ConversationMember target = memberRepository
                .findByConversation_IdAndUser_Id(conversationId, targetUserId)
                .orElseThrow(() -> ApiException.of(
                        ApiErrorCode.NOT_MEMBER, "User is not a member of this group"));
        requireHumanMember(target);
        long adminCount = memberRepository.countByConversation_IdAndRole(
                conversationId, ConversationMember.Role.ADMIN);
        long memberCount = memberRepository.countByConversation_Id(conversationId);
        boolean soleAdminWithOthers = target.getRole() == ConversationMember.Role.ADMIN
                && adminCount <= 1
                && memberCount > 1;
        if (!accountDeletion && soleAdminWithOthers) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "The last admin cannot leave or be removed — assign another admin first");
        }
        if (accountDeletion
                && target.getRole() == ConversationMember.Role.ADMIN
                && adminCount > 0
                && adminCount - 1 == 0
                && memberCount - 1 > 0) {
            promoteSuccessorToAdmin(conversation, callerId, conversationId, targetUserId);
        }

        String actorName = accountDeletion && selfRemoval
                ? com.nexachat.user.support.DeletedAccountPolicy.DISPLAY_NAME
                : caller.getUser().getDisplayName();
        // The system line is posted BEFORE the member row is deleted so the
        // acting user is still a member when postSystemMessage checks. A
        // removed member is the event subject so push gating can still reach
        // them (a self-leave is not a removal and carries no subject).
        messageService.postSystemMessage(callerId, conversationId, selfRemoval
                ? actorName + " left the group"
                : actorName + " removed " + target.getUser().getDisplayName(),
                selfRemoval ? null : targetUserId);
        groupCallPresence.memberRemoving(conversationId, targetUserId,
                target.getUser().getDisplayName(), conversation.getTitle());
        memberRepository.delete(target);
        eventPublisher.publishEvent(new ConversationMembershipChangedEvent(
                conversationId, List.of(targetUserId)));
        revokeTopicSubscriptionsAfterCommit(targetUserId, conversationId);
        publishUpdate(conversation,
                selfRemoval ? "MEMBER_LEFT" : "MEMBER_REMOVED", List.of(targetUserId));
        log.info("{} {} {} in group {}",
                callerId, selfRemoval ? "left" : "removed", targetUserId, conversationId);
    }

    private void promoteSuccessorToAdmin(
            Conversation conversation, UUID actorId, UUID conversationId, UUID excludeUserId) {
        UUID successorUserId = memberRepository.findSuccessorUserIdForAccountDeletion(
                conversationId, excludeUserId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "No member available to promote before account deletion"));
        ConversationMember successor = memberRepository
                .findByConversation_IdAndUser_Id(conversationId, successorUserId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_MEMBER,
                        "Successor is not a member of this group"));
        successor.changeRole(ConversationMember.Role.ADMIN);
        memberRepository.save(successor);
        String actorName = memberRepository.findByConversation_IdAndUser_Id(conversationId, actorId)
                .map(member -> member.getUser().getDisplayName())
                .orElse("Admin");
        messageService.postSystemMessage(actorId, conversationId,
                actorName + " made " + successor.getUser().getDisplayName() + " a group admin");
        publishUpdate(conversation, "UPDATED", List.of());
        log.info("Promoted {} to admin in group {} during account deletion of {}",
                successor.getUser().getId(), conversationId, excludeUserId);
    }

    private void revokeTopicSubscriptionsAfterCommit(UUID userId, UUID conversationId) {
        Runnable revoke = () -> revokeTopicSubscriptions(userId, conversationId);
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            revoke.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                revoke.run();
            }
        });
    }

    private void revokeTopicSubscriptions(UUID userId, UUID conversationId) {
        SimpUser user = simpUserRegistry.getUser(userId.toString());
        if (user == null) {
            return;
        }
        String destination = "/topic/conversations." + conversationId;
        for (SimpSession session : List.copyOf(user.getSessions())) {
            List<SimpSubscription> subscriptions = session.getSubscriptions().stream()
                    .filter(subscription -> destination.equals(subscription.getDestination()))
                    .toList();
            for (SimpSubscription subscription : subscriptions) {
                StompHeaderAccessor headers = StompHeaderAccessor.create(StompCommand.UNSUBSCRIBE);
                headers.setSessionId(session.getId());
                headers.setSubscriptionId(subscription.getId());
                headers.setUser(user.getPrincipal());
                Message<byte[]> unsubscribe = MessageBuilder.createMessage(
                        new byte[0], headers.getMessageHeaders());
                if (simpleBrokerMessageHandler instanceof SimpleBrokerMessageHandler broker) {
                    broker.getSubscriptionRegistry().unregisterSubscription(unsubscribe);
                }
                eventPublisher.publishEvent(new SessionUnsubscribeEvent(
                        this, unsubscribe, user.getPrincipal()));
            }
        }
    }

    /**
     * Renames / re-avatars a GROUP — ADMIN only. At least one field must be
     * present. A {@code SYSTEM} "renamed" line is posted ONLY when the title
     * actually changed; {@code CONVERSATION_UPDATED} is broadcast regardless
     * (avatar-only changes still need client resync).
     */
    @Transactional
    public ConversationUpdatePayload updateGroup(
            UUID callerId, UUID conversationId, PatchGroupRequest request) {
        Conversation conversation = requireGroupAsMember(conversationId, callerId);
        ConversationMember caller = requireMember(conversationId, callerId);
        requireAdmin(caller);
        if (request == null || (request.title() == null && request.avatarUrl() == null)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Provide title and/or avatarUrl");
        }

        // Lock order: avatar advisory -> attachment -> acting user -> conversation.
        // Nothing is dirtied before all four are held, so the managed-entity
        // flush during postSystemMessage cannot upgrade a key-share lock.
        boolean renamed = false;
        String newTitle = null;
        if (request.title() != null) {
            newTitle = normalizeTitle(request.title());
            renamed = !newTitle.equals(conversation.getTitle());
        }
        boolean avatarProvided = request.avatarUrl() != null;
        String normalizedAvatarUrl = null;
        if (avatarProvided) {
            avatarReferenceCoordinator.lockForTransaction();
            String avatarUrl = request.avatarUrl().trim();
            if (avatarUrl.length() > MAX_AVATAR_URL_LENGTH) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "avatarUrl must be at most " + MAX_AVATAR_URL_LENGTH + " characters");
            }
            normalizedAvatarUrl = avatarUrl.isEmpty()
                    ? null
                    : AvatarUrlPolicy.toRelativeFilesUrl(avatarUrl);
            if (normalizedAvatarUrl != null) {
                normalizedAvatarUrl = lockAndCanonicalizeAttachmentAvatarReference(
                        normalizedAvatarUrl, callerId, conversationId);
                String storageKey = AvatarUrlPolicy.storageKeyFromUrl(normalizedAvatarUrl);
                if (AvatarUrlPolicy.isServerGeneratedAvatarStorageKey(storageKey)
                        && !storageService.exists(storageKey)) {
                    throw ApiException.of(ApiErrorCode.ATTACHMENT_NOT_FOUND, "Avatar file not found");
                }
            }
        }
        userRepository.lockForKeyShareSorted(List.of(callerId));
        conversation = lockGroup(conversationId);
        requireCurrentAdmin(conversationId, callerId);
        if (renamed) {
            conversation.changeTitle(newTitle);
        }
        if (avatarProvided) {
            conversation.changeAvatarUrl(normalizedAvatarUrl);
        }

        if (renamed) {
            messageService.postSystemMessage(callerId, conversationId,
                    caller.getUser().getDisplayName() + " renamed the group to \""
                            + conversation.getTitle() + "\"");
        }
        return publishUpdate(conversation, "UPDATED", List.of());
    }

    /**
     * Group avatar upload (FR-D4): ADMIN only. Same sniff+store contract as
     * {@code POST /users/me/avatar} — only image content passes, the file is
     * kept under {@code avatars/} and served from the authed files endpoint.
     * {@code CONVERSATION_UPDATED} carries the new {@code avatarUrl} so every
     * member resyncs without a pull. The whole-file buffer is admitted by
     * {@link UploadAdmission}; a saturated gate answers {@code 429
     * RATE_LIMITED} with a {@code Retry-After} header.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AvatarResponse setGroupAvatar(
            UUID callerId, UUID conversationId, MultipartFile file) throws IOException {
        // Bound the derived membership query's EntityManager lifecycle too:
        // NOT_SUPPORTED still has Spring synchronization, which otherwise can
        // retain its non-transactional JDBC connection until this method exits.
        avatarBindTransaction().executeWithoutResult(status -> {
            requireGroupAsMember(conversationId, callerId);
            requireAdmin(requireMember(conversationId, callerId));
        });
        if (file == null || file.isEmpty()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Avatar file is required");
        }
        if (file.getSize() > StorageService.MAX_FILE_SIZE_BYTES) {
            throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
        }
        // The whole-file copy and the store that consumes it share one
        // admission slot so a burst of group avatars cannot exhaust the heap.
        try (UploadAdmission.Permit permit = uploadAdmission.acquire()) {
            byte[] bytes = file.getBytes();
            String sniffed = MagicBytes.sniff(bytes);
            if (sniffed == null || !sniffed.startsWith("image/")) {
                throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
            }
            StorageService.StoredFile stored = storageService.store(
                    "avatars", file.getOriginalFilename(), file.getContentType(), bytes);
            return StorageTransactionCleanup.bind(storageService, stored.storageKey(), avatarBindTransaction(), () -> {
                // No attachment adoption in this route. Keep A -> U -> C,
                // matching updateGroup and the part A SYSTEM writer order.
                avatarReferenceCoordinator.lockForTransaction();
                User caller = userRepository.findByIdForUpdate(callerId)
                        .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
                if (caller.getDeletedAt() != null) {
                    throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
                }
                Conversation conversation = lockGroup(conversationId);
                requireAdmin(requireMember(conversationId, callerId));
                if (!storageService.exists(stored.storageKey())) {
                    throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
                }
                String previousKey = AvatarUrlPolicy.storageKeyFromUrl(conversation.getAvatarUrl());
                String nextKey = stored.storageKey();
                conversation.changeAvatarUrl(storageService.resolveUrl(nextKey));
                if (AvatarUrlPolicy.isServerGeneratedAvatarStorageKey(previousKey)
                        && !previousKey.equals(nextKey)) {
                    StorageTransactionCleanup.deleteAfterCommit(storageService, previousKey);
                }
                publishUpdate(conversation, "UPDATED", List.of());
                log.info("Group {} avatar set by {}", conversationId, callerId);
                return new AvatarResponse(conversation.getAvatarUrl());
            });
        }
    }

    // ------------------------------------------------------------- internals

    private Conversation requireGroupAsMember(UUID conversationId, UUID callerId) {
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> ApiException.of(
                        ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
        requireMember(conversationId, callerId);
        if (conversation.getType() != Conversation.Type.GROUP) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Group operations only apply to GROUP conversations");
        }
        return conversation;
    }

    private Conversation lockConversationAsMember(UUID conversationId, UUID callerId) {
        Conversation conversation = conversationRepository.findByIdForUpdate(conversationId)
                .orElseThrow(() -> ApiException.of(
                        ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
        requireMember(conversationId, callerId);
        if (conversation.getType() != Conversation.Type.GROUP) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Group operations only apply to GROUP conversations");
        }
        return conversation;
    }

    /**
     * Full conversation lock at entry for group writers. Taking it once, after
     * the user parents, avoids a later FK key-share followed by a write-mode
     * upgrade on the same row.
     */
    private Conversation lockGroup(UUID conversationId) {
        Conversation conversation = conversationRepository.findByIdForUpdate(conversationId)
                .orElseThrow(() -> ApiException.of(
                        ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
        if (conversation.getType() != Conversation.Type.GROUP) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Group operations only apply to GROUP conversations");
        }
        return conversation;
    }

    private ConversationMember requireMember(UUID conversationId, UUID userId) {
        return memberRepository.findByConversation_IdAndUser_Id(conversationId, userId)
                .orElseThrow(() -> ApiException.of(
                        ApiErrorCode.NOT_MEMBER, "Not a member of this conversation"));
    }

    private static void requireAdmin(ConversationMember member) {
        if (member.getRole() != ConversationMember.Role.ADMIN) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Group admin role required");
        }
    }

    private static void requireHumanMember(ConversationMember member) {
        if (member.getUser() == null || member.getUser().getDeletedAt() != null
                || member.getUser().isBot()) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
    }

    private void requireCurrentAdmin(UUID conversationId, UUID userId) {
        ConversationMember.Role role = memberRepository.findCurrentRole(conversationId, userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a member of this conversation"));
        if (role != ConversationMember.Role.ADMIN) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Group admin role required");
        }
    }

    private String lockAndCanonicalizeAttachmentAvatarReference(
            String avatarUrl, UUID callerId, UUID conversationId) {
        URI uri;
        try {
            uri = URI.create(avatarUrl);
        } catch (IllegalArgumentException malformedUrl) {
            return avatarUrl;
        }

        String path = uri.getPath();
        if (path == null) {
            return avatarUrl;
        }
        int filePath = path.lastIndexOf(FILES_PATH);
        if (filePath < 0) {
            return avatarUrl;
        }
        String storageKey = path.substring(filePath + FILES_PATH.length());
        if (!ATTACHMENT_STORAGE_KEY.matcher(storageKey).matches()) {
            if (storageKey.startsWith("attachments/")) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "Invalid attachment avatar URL");
            }
            return avatarUrl;
        }

        String rawPath = uri.getRawPath();
        String canonicalRawPath = normalizeUnreservedPercentEncodings(rawPath);
        if (!canonicalRawPath.endsWith(FILES_PATH + storageKey)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Local attachment avatar URL must use canonical path separators");
        }
        if (attachmentRepository.lockStorageKeyForReference(storageKey).isEmpty()
                || !attachmentRepository.isAccessibleForGroupAvatar(storageKey, callerId, conversationId)) {
            throw ApiException.of(ApiErrorCode.ATTACHMENT_NOT_FOUND, "Attachment not found");
        }
        if (!storageService.exists(storageKey)) {
            throw ApiException.of(ApiErrorCode.ATTACHMENT_NOT_FOUND, "Attachment not found");
        }

        if (rawPath.equals(canonicalRawPath)) {
            return avatarUrl;
        }
        int rawPathOffset = avatarUrl.indexOf(rawPath);
        if (rawPathOffset < 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid attachment avatar URL");
        }
        return avatarUrl.substring(0, rawPathOffset) + canonicalRawPath
                + avatarUrl.substring(rawPathOffset + rawPath.length());
    }

    private static String normalizeUnreservedPercentEncodings(String rawPath) {
        StringBuilder normalized = new StringBuilder(rawPath.length());
        for (int i = 0; i < rawPath.length(); i++) {
            char current = rawPath.charAt(i);
            if (current == '%' && i + 2 < rawPath.length()) {
                int octet = Integer.parseInt(rawPath.substring(i + 1, i + 3), 16);
                if (isUnreservedAscii(octet)) {
                    normalized.append((char) octet);
                } else {
                    normalized.append(rawPath, i, i + 3);
                }
                i += 2;
            } else {
                normalized.append(current);
            }
        }
        return normalized.toString();
    }

    private static boolean isUnreservedAscii(int octet) {
        return (octet >= 'a' && octet <= 'z')
                || (octet >= 'A' && octet <= 'Z')
                || (octet >= '0' && octet <= '9')
                || octet == '-' || octet == '.' || octet == '_' || octet == '~';
    }

    private static String normalizeTitle(String rawTitle) {
        if (rawTitle == null || rawTitle.isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "title is required");
        }
        String title = rawTitle.trim();
        if (title.length() > MAX_TITLE_LENGTH) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "title must be at most " + MAX_TITLE_LENGTH + " characters");
        }
        return title;
    }

    /** Overlays the caller's private contact aliases on member display names. */
    private List<ConversationMemberView> withContactAliases(
            UUID viewerId, List<ConversationMemberView> members) {
        if (contactAliasResolver == null || members == null || members.isEmpty()) {
            return members == null ? List.of() : members;
        }
        Map<UUID, String> aliases = contactAliasResolver.resolveAll(
                viewerId, members.stream().map(ConversationMemberView::userId).toList());
        if (aliases.isEmpty()) {
            return members;
        }
        return members.stream()
                .map(member -> new ConversationMemberView(
                        member.userId(),
                        ContactAliasResolver.label(aliases, member.userId(), member.displayName()),
                        member.deleted()))
                .toList();
    }

    /** Deduped, null-free id list; {@code excludeId} (the creator/self) is dropped. */
    private static List<UUID> dedupeExcluding(List<UUID> ids, UUID excludeId) {
        if (ids == null) {
            return List.of();
        }
        return ids.stream()
                .filter(Objects::nonNull)
                .filter(id -> !id.equals(excludeId))
                .distinct()
                .toList();
    }

    /** Locks active users in database UUID order before a relationship write. */
    private Map<UUID, User> lockActiveUsers(List<UUID> userIds) {
        List<UUID> orderedIds = userIds.stream().filter(Objects::nonNull).distinct().sorted().toList();
        Map<UUID, User> byId = userRepository.findActiveUsersByIdsForUpdate(orderedIds).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));
        List<UUID> missing = new ArrayList<>();
        for (UUID id : orderedIds) {
            User user = byId.get(id);
            if (user == null || user.getDeletedAt() != null || user.isBot()) {
                missing.add(id);
            }
        }
        if (!missing.isEmpty()) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found",
                    Map.of("userIds", missing));
        }
        return byId;
    }

    /**
     * Emits the {@code CONVERSATION_UPDATED} signal with a post-mutation member
     * snapshot (the JPQL read auto-flushes pending member writes first).
     *
     * @return the payload carried by the event — reused as the PATCH body
     */
    private ConversationUpdatePayload publishUpdate(
            Conversation conversation, String change, List<UUID> extraAudienceUserIds) {
        List<MemberResponse> members = memberRepository.findMembers(conversation.getId());
        ConversationUpdatePayload payload = new ConversationUpdatePayload(
                conversation.getId(), conversation.getTitle(), conversation.getAvatarUrl(),
                change, members, conversation.isE2eeEnabled(),
                conversation.getDisappearingSeconds() == null
                        ? 0 : conversation.getDisappearingSeconds(),
                conversation.getWallpaperKey(),
                conversation.getWallpaperDim());
        eventPublisher.publishEvent(new ConversationUpdatedEvent(
                conversation.getId(), payload, extraAudienceUserIds));
        return payload;
    }
}
