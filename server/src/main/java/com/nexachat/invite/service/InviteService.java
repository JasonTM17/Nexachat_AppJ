package com.nexachat.invite.service;


import com.nexachat.invite.repository.GroupInviteBanRepository;
import com.nexachat.invite.entity.GroupInviteLink;
import com.nexachat.invite.repository.GroupInviteLinkRepository;
import com.nexachat.invite.entity.GroupJoinRequest;
import com.nexachat.invite.repository.GroupJoinRequestRepository;
import com.nexachat.invite.support.InviteRateLimiter;
import com.nexachat.invite.support.InviteTokenGenerator;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.common.error.ConstraintNames;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.entity.ConversationMember;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.conversation.service.GroupService;
import com.nexachat.invite.dto.CreateInviteLinkRequest;
import com.nexachat.invite.dto.InviteLinkResponse;
import com.nexachat.invite.dto.InvitePreviewResponse;
import com.nexachat.invite.dto.JoinRequestResponse;
import com.nexachat.invite.dto.JoinResponse;
import com.nexachat.invite.dto.PatchInviteLinkRequest;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Core business service for group invite links, safe previews, approval flows,
 * banned member enforcement, and member cap enforcement.
 */
@Service
public class InviteService {

    private static final Logger log = LoggerFactory.getLogger(InviteService.class);
    private static final Duration MAX_EXPIRY = Duration.ofDays(30);
    private static final int DEFAULT_JOIN_REQUEST_LIST_LIMIT = 100;
    private static final int MAX_JOIN_REQUEST_LIST_LIMIT = 100;

    private final GroupInviteLinkRepository linkRepository;
    private final GroupJoinRequestRepository joinRequestRepository;
    private final GroupInviteBanRepository banRepository;
    private final ConversationRepository conversationRepository;
    private final ConversationMemberRepository memberRepository;
    private final UserRepository userRepository;
    private final UserBlockRepository blockRepository;
    private final GroupService groupService;
    private final InviteTokenGenerator tokenGenerator;
    private final InviteRateLimiter rateLimiter;
    private final EntityManager entityManager;
    private final int maxMembers;

    public InviteService(
            GroupInviteLinkRepository linkRepository,
            GroupJoinRequestRepository joinRequestRepository,
            GroupInviteBanRepository banRepository,
            ConversationRepository conversationRepository,
            ConversationMemberRepository memberRepository,
            UserRepository userRepository,
            UserBlockRepository blockRepository,
            GroupService groupService,
            InviteTokenGenerator tokenGenerator,
            InviteRateLimiter rateLimiter,
            EntityManager entityManager,
            @Value("${nexachat.group.max-members:100}") int maxMembers) {
        this.linkRepository = linkRepository;
        this.joinRequestRepository = joinRequestRepository;
        this.banRepository = banRepository;
        this.conversationRepository = conversationRepository;
        this.memberRepository = memberRepository;
        this.userRepository = userRepository;
        this.blockRepository = blockRepository;
        this.groupService = groupService;
        this.tokenGenerator = tokenGenerator;
        this.rateLimiter = rateLimiter;
        this.entityManager = entityManager;
        this.maxMembers = Math.max(2, maxMembers);
    }

    /**
     * Creates or rotates an invite link for a group (ADMIN only).
     * Any existing active link for this conversation is revoked.
     */
    @Transactional
    public InviteLinkResponse createOrRotateInviteLink(
            UUID callerId, UUID conversationId, CreateInviteLinkRequest request) {
        Conversation conversation = requireGroupAsMember(conversationId, callerId);
        ConversationMember callerMember = requireMember(conversationId, callerId);
        requireAdmin(callerMember);

        lockActiveUsers(callerId);
        conversationRepository.findByIdForUpdate(conversationId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
        requireCurrentAdmin(conversationId, callerId);

        Instant now = Instant.now();
        Instant expiresAt = null;
        Integer maxUses = null;
        boolean requiresApproval = false;

        if (request != null) {
            if (request.expiresAt() != null) {
                if (!request.expiresAt().isAfter(now)) {
                    throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "expiresAt must be in the future");
                }
                if (request.expiresAt().isAfter(now.plus(MAX_EXPIRY))) {
                    throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "expiresAt cannot exceed 30 days");
                }
                expiresAt = request.expiresAt();
            }
            if (request.maxUses() != null) {
                if (request.maxUses() < 1) {
                    throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "maxUses must be at least 1");
                }
                maxUses = request.maxUses();
            }
            if (Boolean.TRUE.equals(request.requiresApproval())) {
                requiresApproval = true;
            }
        }

        // Revoke any existing active links (link rotation)
        List<GroupInviteLink> existing = linkRepository.findAllByConversation_IdAndRevokedAtIsNull(conversationId);
        for (GroupInviteLink oldLink : existing) {
            oldLink.revoke(callerMember.getUser(), now);
        }
        if (!existing.isEmpty()) {
            linkRepository.saveAllAndFlush(existing);
        }

        String rawToken = tokenGenerator.generateToken();
        String tokenHash = tokenGenerator.hashToken(rawToken);

        GroupInviteLink link = new GroupInviteLink(
                conversation, callerMember.getUser(), tokenHash,
                requiresApproval, expiresAt, maxUses);
        try {
            link = linkRepository.save(link);
        } catch (DataIntegrityViolationException e) {
            // Only the constraint name is logged; the violation message can
            // embed the offending column values.
            log.info("Invite link insert hit unique constraint {}", ConstraintNames.of(e));
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Invite link was rotated concurrently; retry");
        }

        log.info("Invite link created/rotated for conversation {} by {}", conversationId, callerId);
        return toInviteLinkResponse(link, rawToken);
    }

    /**
     * Retrieves the current active invite link metadata for a group (ADMIN only).
     * Token plaintext is never returned here because it is stored hashed.
     */
    @Transactional(readOnly = true)
    public InviteLinkResponse getActiveInviteLink(UUID callerId, UUID conversationId) {
        requireGroupAsMember(conversationId, callerId);
        ConversationMember callerMember = requireMember(conversationId, callerId);
        requireAdmin(callerMember);

        GroupInviteLink link = linkRepository.findByConversation_IdAndRevokedAtIsNull(conversationId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_FOUND, "No active invite link found"));

        if (!link.isValid(Instant.now())) {
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "No active invite link found");
        }

        return toInviteLinkResponse(link, null);
    }

    /**
     * Updates an active invite link (e.g. toggling requiresApproval) (ADMIN only).
     */
    @Transactional
    public InviteLinkResponse patchInviteLink(
            UUID callerId, UUID conversationId, PatchInviteLinkRequest request) {
        requireGroupAsMember(conversationId, callerId);
        ConversationMember callerMember = requireMember(conversationId, callerId);
        requireAdmin(callerMember);

        lockActiveUsers(callerId);
        conversationRepository.findByIdForUpdate(conversationId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
        requireCurrentAdmin(conversationId, callerId);

        if (request == null || request.requiresApproval() == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "requiresApproval is required");
        }

        GroupInviteLink link = linkRepository.findByConversation_IdAndRevokedAtIsNull(conversationId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_FOUND, "No active invite link found"));

        if (!link.isValid(Instant.now())) {
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "No active invite link found");
        }

        link.setRequiresApproval(request.requiresApproval());
        link = linkRepository.save(link);

        log.info("Invite link patched for conversation {} (requiresApproval={})",
                conversationId, request.requiresApproval());
        return toInviteLinkResponse(link, null);
    }

    /**
     * Revokes the active invite link for a group (ADMIN only).
     */
    @Transactional
    public void revokeInviteLink(UUID callerId, UUID conversationId) {
        requireGroupAsMember(conversationId, callerId);
        ConversationMember callerMember = requireMember(conversationId, callerId);
        requireAdmin(callerMember);

        lockActiveUsers(callerId);
        conversationRepository.findByIdForUpdate(conversationId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
        requireCurrentAdmin(conversationId, callerId);

        Optional<GroupInviteLink> linkOpt = linkRepository.findByConversation_IdAndRevokedAtIsNull(conversationId);
        if (linkOpt.isPresent()) {
            GroupInviteLink link = linkOpt.get();
            link.revoke(callerMember.getUser(), Instant.now());
            linkRepository.save(link);
            log.info("Invite link revoked for conversation {} by {}", conversationId, callerId);
        }
    }

    /**
     * Resolves an invite link to a safe preview (group title, avatar, member count only).
     * Never returns member lists.
     * Uniform 404 is returned if token does not exist, is expired, revoked, or used up.
     */
    @Transactional(readOnly = true)
    public InvitePreviewResponse resolvePreview(UUID callerId, String rawToken, String clientIp) {
        rateLimiter.checkResolve(callerId, clientIp);

        String tokenHash = tokenGenerator.hashToken(rawToken);
        GroupInviteLink link = linkRepository.findByTokenHash(tokenHash)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_FOUND, "Invite link not found or inactive"));

        if (!tokenGenerator.constantTimeEquals(link.getTokenHash(), tokenHash) || !link.isValid(Instant.now())) {
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "Invite link not found or inactive");
        }

        if (callerId != null && blockRepository.existsBetweenEitherDirection(callerId, link.getCreatedBy().getId())) {
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "Invite link not found or inactive");
        }

        Conversation conversation = link.getConversation();
        if (conversation.getType() != Conversation.Type.GROUP) {
            throw ApiException.of(ApiErrorCode.NOT_A_GROUP, "Not a group conversation");
        }

        int memberCount = (int) memberRepository.countByConversation_Id(conversation.getId());
        boolean isMember = callerId != null && memberRepository.existsByConversation_IdAndUser_Id(conversation.getId(), callerId);

        return new InvitePreviewResponse(
                conversation.getId(),
                conversation.getTitle(),
                conversation.getAvatarUrl(),
                memberCount,
                link.isRequiresApproval(),
                isMember);
    }

    /**
     * Attempts to join a group via an invite link.
     * Idempotent: already a member returns ALREADY_MEMBER.
     * If approval required, creates or returns PENDING join request.
     * If approval not required, directly joins the group.
     * Serialized under a row lock to enforce member cap and max uses.
     */
    @Transactional
    public JoinResponse join(UUID callerId, String rawToken, String clientIp) {
        rateLimiter.checkJoin(callerId, clientIp);

        String tokenHash = tokenGenerator.hashToken(rawToken);
        GroupInviteLink link = linkRepository.findByTokenHash(tokenHash)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_FOUND, "Invite link not found or inactive"));

        // Exhaustion must not reject an acknowledgement of a join already committed by this user.
        // New admissions still check every validity condition on the locked row below.
        if (!tokenGenerator.constantTimeEquals(link.getTokenHash(), tokenHash)
                || link.isRevoked() || link.isExpired(Instant.now())) {
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "Invite link not found or inactive");
        }

        UUID linkId = link.getId();
        UUID conversationId = link.getConversation().getId();
        // The ManyToOne id survives detach — capture the link owner so a block
        // check below never re-initializes a detached proxy.
        UUID linkCreatorId = link.getCreatedBy().getId();
        if (link.getConversation().getType() != Conversation.Type.GROUP) {
            throw ApiException.of(ApiErrorCode.NOT_A_GROUP, "Not a group conversation");
        }
        entityManager.detach(link);

        // Account deletion takes this row lock before removing memberships or
        // join requests. Taking it first prevents a join from committing after
        // deletion cleanup has already run.
        User joiningUser = lockActiveUsers(callerId).get(callerId);

        // Idempotent: already a member
        if (memberRepository.existsByConversation_IdAndUser_Id(conversationId, callerId)) {
            return new JoinResponse("ALREADY_MEMBER", conversationId, null);
        }

        // Banned / removed-by-admin check
        if (banRepository.isBannedFromLink(conversationId, callerId, linkId)) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN,
                    "User was removed from this group by admin and cannot rejoin via this link");
        }

        // V38: a block edge in EITHER direction between the joiner and the
        // link's creator makes the invite a dead link — the same NOT_FOUND a
        // revoked or exhausted link gives, so the refusal reveals nothing
        // about which side blocked, or that anyone did.
        if (blockRepository.existsBetweenEitherDirection(callerId, linkCreatorId)) {
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "Invite link not found or inactive");
        }

        // Lock conversation row to serialize member cap check across concurrent joiners
        conversationRepository.findByIdForUpdate(conversationId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));

        long memberCount = memberRepository.countByConversation_Id(conversationId);
        if (memberCount >= maxMembers) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Group has reached maximum member capacity",
                    Map.of("limit", maxMembers));
        }

        // Lock link row to serialize max_uses check
        GroupInviteLink lockedLink = linkRepository.findByIdForUpdate(linkId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_FOUND, "Invite link not found or inactive"));

        if (!lockedLink.isValid(Instant.now())) {
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "Invite link not found or inactive");
        }

        if (!lockedLink.isRequiresApproval()) {
            if (linkRepository.tryConsumeUse(linkId) == 0) {
                throw ApiException.of(ApiErrorCode.NOT_FOUND, "Invite link not found or inactive");
            }

            groupService.addMemberFromInvite(callerId, conversationId, null);
            log.info("User {} joined group {} directly via invite link", callerId, conversationId);
            return new JoinResponse("JOINED", conversationId, null);
        } else {
            // Approval required: check existing pending request
            Optional<GroupJoinRequest> pending = joinRequestRepository
                    .findByConversation_IdAndUser_IdAndStatus(conversationId, callerId, GroupJoinRequest.Status.PENDING);
            if (pending.isPresent()) {
                return new JoinResponse("PENDING", conversationId, pending.get().getId());
            }

            // Check if latest request was rejected
            Optional<GroupJoinRequest> latest = joinRequestRepository
                    .findFirstByConversation_IdAndUser_IdOrderByCreatedAtDesc(conversationId, callerId);
            if (latest.isPresent() && latest.get().getStatus() == GroupJoinRequest.Status.REJECTED) {
                throw ApiException.of(ApiErrorCode.FORBIDDEN, "Your request to join this group was rejected");
            }

            GroupJoinRequest joinRequest = new GroupJoinRequest(
                    lockedLink.getConversation(), lockedLink, joiningUser);
            joinRequest = joinRequestRepository.save(joinRequest);

            log.info("Join request created for user {} in group {}", callerId, conversationId);
            return new JoinResponse("PENDING", conversationId, joinRequest.getId(), true);
        }
    }

    /**
     * Lists join requests for a group (ADMIN only).
     */
    @Transactional(readOnly = true)
    public List<JoinRequestResponse> listJoinRequests(
            UUID callerId, UUID conversationId, GroupJoinRequest.Status status, Integer limit) {
        requireGroupAsMember(conversationId, callerId);
        ConversationMember callerMember = requireMember(conversationId, callerId);
        requireAdmin(callerMember);

        int pageSize = resolveJoinRequestLimit(limit);
        PageRequest page = PageRequest.of(0, pageSize, Sort.by(Sort.Direction.DESC, "createdAt", "id"));

        List<GroupJoinRequest> requests;
        if (status != null) {
            requests = joinRequestRepository.findByConversation_IdAndStatusOrderByCreatedAtDescIdDesc(
                    conversationId, status, page);
        } else {
            requests = joinRequestRepository.findByConversation_IdOrderByCreatedAtDescIdDesc(conversationId, page);
        }
        return requests.stream().map(this::toJoinRequestResponse).toList();
    }

    /**
     * Returns the caller's own latest join request status for a group.
     */
    @Transactional(readOnly = true)
    public JoinRequestResponse getMyJoinRequest(UUID callerId, UUID conversationId) {
        requireGroup(conversationId);
        GroupJoinRequest request = joinRequestRepository
                .findFirstByConversation_IdAndUser_IdOrderByCreatedAtDesc(conversationId, callerId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_FOUND, "No join request found"));

        return toJoinRequestResponse(request);
    }

    /**
     * Approves a pending join request (ADMIN only).
     */
    @Transactional
    public JoinRequestResponse approveJoinRequest(UUID callerId, UUID conversationId, UUID requestId) {
        requireGroupAsMember(conversationId, callerId);
        ConversationMember callerMember = requireMember(conversationId, callerId);
        requireAdmin(callerMember);

        var inactiveAtStart = linkRepository.findInactiveLinkForReview(conversationId, requestId);
        ReviewContext review = lockReview(callerId, conversationId, requestId);
        GroupJoinRequest request = review.request();

        if (request.getStatus() == GroupJoinRequest.Status.APPROVED) {
            return toJoinRequestResponse(request); // Idempotent
        }
        if (request.getStatus() == GroupJoinRequest.Status.REJECTED) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Cannot approve a rejected request");
        }

        // V38: an approval is contact between the approver and the requester.
        // The approver's own block is the typed BLOCKED refusal; the
        // requester's block is the same FORBIDDEN any refused review gives.
        // Either refusal runs BEFORE the invite use is consumed.
        UUID requesterId = request.getUser().getId();
        if (blockRepository.existsByBlocker_IdAndBlocked_Id(callerId, requesterId)) {
            throw ApiException.of(ApiErrorCode.BLOCKED, "You blocked this user");
        }
        if (blockRepository.existsByBlocker_IdAndBlocked_Id(requesterId, callerId)) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Cannot approve this request");
        }

        UUID inviteLinkId = request.getInviteLink() != null ? request.getInviteLink().getId() : null;
        // The same removal ban join() enforces: a request can sit PENDING
        // across a remove-and-ban, and approving it must not re-admit the
        // user through the back door.
        if (inviteLinkId != null
                && banRepository.isBannedFromLink(conversationId, requesterId, inviteLinkId)) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN,
                    "User was removed from this group by admin and cannot rejoin via this link");
        }

        // The requester may have been added by another path while the request
        // was pending; approving must not burn a scarce link use or post a
        // duplicate join line for a user who is already a member.
        if (memberRepository.existsByConversation_IdAndUser_Id(conversationId, requesterId)) {
            request.approve(review.reviewer(), Instant.now());
            request = joinRequestRepository.save(request);
            log.info("Join request {} approved for already-member user {} by admin {}",
                    requestId, requesterId, callerId);
            return toJoinRequestResponse(request);
        }

        // lockReview holds the conversation row FOR UPDATE from this point
        // through the member insert below until commit — the same per-row
        // serialization join() gets from its own conversation lock — so
        // concurrent approvals cannot both pass this count and over-fill the
        // group, and an exhausted link cannot be oversubscribed.
        long memberCount = memberRepository.countByConversation_Id(conversationId);
        if (memberCount >= maxMembers) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Group has reached maximum member capacity",
                    Map.of("limit", maxMembers));
        }

        if (inviteLinkId != null) {
            consumeApprovalUse(conversationId, inviteLinkId, inactiveAtStart.filter(inviteLinkId::equals).isPresent());
        }

        // Add member to group
        groupService.addMemberFromInvite(request.getUser().getId(), conversationId, callerId);

        request.approve(review.reviewer(), Instant.now());
        request = joinRequestRepository.save(request);

        log.info("Join request {} approved by admin {} for user {}", requestId, callerId, request.getUser().getId());
        return toJoinRequestResponse(request);
    }

    /**
     * Consumes one link use for an admin-approved pending request.
     *
     * <p>A pending request may outlive the link it was created with. Rotation,
     * revocation and expiry must not strand it: the admin is explicitly approving the
     * requester, so the approval proceeds and still counts against the link's
     * {@code maxUses} (which keeps a rotation from turning pending requests into an
     * unbounded admission channel). When the original link is already used up, the
     * group's current valid link is charged instead, so rotating/creating a new link
     * is the way to admit the remaining pending requests; with no replacement link
     * the approval returns NOT_FOUND and the request stays actionable.
     */
    private void consumeApprovalUse(UUID conversationId, UUID inviteLinkId, boolean inactiveAtStart) {
        GroupInviteLink link = linkRepository.findByIdForUpdate(inviteLinkId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_FOUND, "Invite link not found or inactive"));
        // Only a fresh decision may approve an already-invalid link. An
        // in-flight decision cannot race past a revocation or expiry.
        boolean inactive = link.isRevoked() || link.isExpired(Instant.now());
        if (inactive && !inactiveAtStart) {
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "Invite link changed during approval");
        }
        if (!link.isUsedUp()) {
            if (inactive) {
                countApprovedUseOnDeadLink(link);
                return;
            }
            if (linkRepository.tryConsumeUse(inviteLinkId) == 1) return;
            // Expiry between the lock and the conditional update also wins.
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "Invite link changed during approval");
        }
        if (consumeReplacementLinkUse(conversationId, inviteLinkId)) return;
        throw ApiException.of(ApiErrorCode.NOT_FOUND,
                "Invite link is used up; create a new invite link to approve pending requests");
    }

    /** Counts an approval on a rotated/revoked/expired link so maxUses still bounds pending approvals. */
    private void countApprovedUseOnDeadLink(GroupInviteLink link) {
        link.incrementUseCount();
        linkRepository.save(link);
    }

    /** Charges the group's current valid link when the original link is already used up. */
    private boolean consumeReplacementLinkUse(UUID conversationId, UUID oldLinkId) {
        Instant now = Instant.now();
        GroupInviteLink replacement = linkRepository.findByConversation_IdAndRevokedAtIsNull(conversationId)
                .filter(candidate -> !candidate.getId().equals(oldLinkId))
                .filter(candidate -> candidate.isValid(now))
                .orElse(null);
        if (replacement == null) return false;
        GroupInviteLink locked = linkRepository.findByIdForUpdate(replacement.getId()).orElse(null);
        if (locked == null || !locked.isValid(Instant.now())) return false;
        return linkRepository.tryConsumeUse(locked.getId()) == 1;
    }

    /** Locks affected accounts in UUID order and rejects missing or tombstoned users. */
    private Map<UUID, User> lockActiveUsers(UUID... userIds) {
        List<UUID> orderedIds = java.util.Arrays.stream(userIds)
                .distinct()
                .sorted()
                .toList();
        Map<UUID, User> users = userRepository.findActiveUsersByIdsForUpdate(orderedIds).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));
        for (UUID userId : orderedIds) {
            User user = users.get(userId);
            if (user == null || user.getDeletedAt() != null || user.isBot()) {
                throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
            }
        }
        return users;
    }

    /**
     * Rejects a pending join request (ADMIN only).
     */
    @Transactional
    public JoinRequestResponse rejectJoinRequest(UUID callerId, UUID conversationId, UUID requestId) {
        requireGroupAsMember(conversationId, callerId);
        ConversationMember callerMember = requireMember(conversationId, callerId);
        requireAdmin(callerMember);

        ReviewContext review = lockReview(callerId, conversationId, requestId);
        GroupJoinRequest request = review.request();

        if (request.getStatus() == GroupJoinRequest.Status.REJECTED) {
            return toJoinRequestResponse(request); // Idempotent
        }
        if (request.getStatus() == GroupJoinRequest.Status.APPROVED) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Cannot reject an already approved request");
        }

        request.reject(review.reviewer(), Instant.now());
        request = joinRequestRepository.save(request);

        log.info("Join request {} rejected by admin {} for user {}", requestId, callerId, request.getUser().getId());
        return toJoinRequestResponse(request);
    }

    private record ReviewContext(GroupJoinRequest request, User reviewer) {
    }

    private ReviewContext lockReview(UUID callerId, UUID conversationId, UUID requestId) {
        GroupJoinRequest initial = joinRequestRepository.findById(requestId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_FOUND, "Join request not found"));
        if (!initial.getConversation().getId().equals(conversationId)) {
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "Join request not found for this group");
        }
        UUID requestedUserId = initial.getUser().getId();
        // Evict the pre-lock snapshot: a locking query alone does not refresh
        // an entity already held by this persistence context.
        entityManager.detach(initial);
        Map<UUID, User> lockedUsers = lockActiveUsers(callerId, requestedUserId);
        // Every review path uses users (UUID order) -> conversation -> request -> link.
        conversationRepository.findByIdForUpdate(conversationId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
        requireCurrentAdmin(conversationId, callerId);
        GroupJoinRequest request = joinRequestRepository.findByIdForUpdate(requestId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_FOUND, "Join request not found"));
        if (!request.getConversation().getId().equals(conversationId)
                || !request.getUser().getId().equals(requestedUserId)) {
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "Join request not found for this group");
        }
        return new ReviewContext(request, lockedUsers.get(callerId));
    }

    // ------------------------------------------------------------- helpers

    private Conversation requireGroupAsMember(UUID conversationId, UUID userId) {
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
        requireMember(conversationId, userId);
        if (conversation.getType() != Conversation.Type.GROUP) {
            throw ApiException.of(ApiErrorCode.NOT_A_GROUP, "Invite links are only supported for GROUP conversations");
        }
        return conversation;
    }

    private Conversation requireGroup(UUID conversationId) {
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
        if (conversation.getType() != Conversation.Type.GROUP) {
            throw ApiException.of(ApiErrorCode.NOT_A_GROUP, "Invite links are only supported for GROUP conversations");
        }
        return conversation;
    }

    private ConversationMember requireMember(UUID conversationId, UUID userId) {
        return memberRepository.findByConversation_IdAndUser_Id(conversationId, userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a member of this conversation"));
    }

    private void requireCurrentAdmin(UUID conversationId, UUID userId) {
        ConversationMember.Role role = memberRepository.findCurrentRole(conversationId, userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a member of this conversation"));
        if (role != ConversationMember.Role.ADMIN) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Group admin role required");
        }
    }

    private static void requireAdmin(ConversationMember member) {
        if (member.getRole() != ConversationMember.Role.ADMIN) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Group admin role required");
        }
    }

    private static int resolveJoinRequestLimit(Integer limit) {
        if (limit == null) {
            return DEFAULT_JOIN_REQUEST_LIST_LIMIT;
        }
        if (limit < 1) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "limit must be at least 1");
        }
        return Math.min(limit, MAX_JOIN_REQUEST_LIST_LIMIT);
    }

    private InviteLinkResponse toInviteLinkResponse(GroupInviteLink link, String rawToken) {
        return new InviteLinkResponse(
                link.getId(),
                link.getConversation().getId(),
                rawToken,
                link.isRequiresApproval(),
                link.getExpiresAt(),
                link.getMaxUses(),
                link.getUseCount(),
                link.getCreatedAt());
    }

    private JoinRequestResponse toJoinRequestResponse(GroupJoinRequest req) {
        JoinRequestResponse.UserSummary userSummary = new JoinRequestResponse.UserSummary(
                req.getUser().getId(),
                req.getUser().getDisplayName(),
                req.getUser().getAvatarUrl());
        return new JoinRequestResponse(
                req.getId(),
                req.getConversation().getId(),
                userSummary,
                req.getStatus().name(),
                req.getCreatedAt(),
                req.getReviewedAt(),
                req.getReviewedBy() != null ? req.getReviewedBy().getId() : null);
    }
}
