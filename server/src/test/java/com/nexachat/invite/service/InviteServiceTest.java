package com.nexachat.invite.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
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
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import jakarta.persistence.EntityManager;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.invite.entity.GroupInviteLink;
import com.nexachat.invite.entity.GroupJoinRequest;
import com.nexachat.invite.repository.GroupInviteBanRepository;
import com.nexachat.invite.repository.GroupInviteLinkRepository;
import com.nexachat.invite.repository.GroupJoinRequestRepository;
import com.nexachat.invite.support.InviteRateLimiter;
import com.nexachat.invite.support.InviteTokenGenerator;
@ExtendWith(MockitoExtension.class)
public class InviteServiceTest {

    @Mock
    private GroupInviteLinkRepository linkRepository;
    @Mock
    private GroupJoinRequestRepository joinRequestRepository;
    @Mock
    private GroupInviteBanRepository banRepository;
    @Mock
    private ConversationRepository conversationRepository;
    @Mock
    private ConversationMemberRepository memberRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private com.nexachat.user.repository.UserBlockRepository blockRepository;
    @Mock
    private GroupService groupService;
    @Mock
    private InviteRateLimiter rateLimiter;
    @Mock
    private EntityManager entityManager;

    private InviteTokenGenerator tokenGenerator;
    private InviteService inviteService;

    private final UUID adminId = UUID.randomUUID();
    private final UUID memberId = UUID.randomUUID();
    private final UUID strangerId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();

    private User adminUser;
    private User memberUser;
    private User strangerUser;
    private Conversation groupConversation;
    private Conversation directConversation;

    @BeforeEach
    public void setUp() {
        tokenGenerator = new InviteTokenGenerator();
        adminUser = userWithId(adminId, "+84900000001", "Admin");
        memberUser = userWithId(memberId, "+84900000002", "Member");
        strangerUser = userWithId(strangerId, "+84900000003", "Stranger");

        groupConversation = Conversation.group(adminUser, "Test Group");
        ReflectionTestUtils.setField(groupConversation, "id", conversationId);

        directConversation = Conversation.direct(adminUser, "direct_pair_key");
        ReflectionTestUtils.setField(directConversation, "id", UUID.randomUUID());

        inviteService = new InviteService(
                linkRepository, joinRequestRepository, banRepository,
                conversationRepository, memberRepository, userRepository,
                blockRepository,
                groupService, tokenGenerator, rateLimiter, entityManager, 5);

        lenient().when(joinRequestRepository.findByIdForUpdate(any()))
                .thenAnswer(invocation -> joinRequestRepository.findById(invocation.getArgument(0)));
        lenient().when(memberRepository.findCurrentRole(conversationId, adminId))
                .thenReturn(Optional.of(ConversationMember.Role.ADMIN));
        lenient().when(conversationRepository.findByIdForUpdate(conversationId))
                .thenReturn(Optional.of(groupConversation));
        lenient().when(userRepository.findActiveUsersByIdsForUpdate(anyList())).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            List<UUID> ids = invocation.getArgument(0);
            return ids.stream().map(this::userForId).filter(java.util.Objects::nonNull).toList();
        });
    }

    private User userForId(UUID id) {
        if (adminId.equals(id)) {
            return adminUser;
        }
        if (memberId.equals(id)) {
            return memberUser;
        }
        if (strangerId.equals(id)) {
            return strangerUser;
        }
        return null;
    }

    private User userWithId(UUID id, String phone, String name) {
        User u = User.create(phone, "hash", name);
        ReflectionTestUtils.setField(u, "id", id);
        return u;
    }

    private ConversationMember memberRow(Conversation c, User u, ConversationMember.Role role) {
        return ConversationMember.join(c, u, role);
    }

    // =========================================================================
    // AuthZ Matrix & Validation
    // =========================================================================

    @Test
    public void createLink_byNonMember_failsNotMember() {
        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, strangerId)).thenReturn(Optional.empty());

        ApiException ex = catchThrowableOfType(
                () -> inviteService.createOrRotateInviteLink(strangerId, conversationId, null),
                ApiException.class);
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
    }

    @Test
    public void createLink_byMemberNonAdmin_failsNotAdmin() {
        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, memberId))
                .thenReturn(Optional.of(memberRow(groupConversation, memberUser, ConversationMember.Role.MEMBER)));

        ApiException ex = catchThrowableOfType(
                () -> inviteService.createOrRotateInviteLink(memberId, conversationId, null),
                ApiException.class);
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);
    }

    @Test
    public void createLink_onDirectConversation_failsNotAGroup() {
        UUID directId = directConversation.getId();
        when(conversationRepository.findById(directId)).thenReturn(Optional.of(directConversation));
        when(memberRepository.findByConversation_IdAndUser_Id(directId, adminId))
                .thenReturn(Optional.of(memberRow(directConversation, adminUser, ConversationMember.Role.ADMIN)));

        ApiException ex = catchThrowableOfType(
                () -> inviteService.createOrRotateInviteLink(adminId, directId, null),
                ApiException.class);
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_A_GROUP);
    }

    @Test
    public void createLink_onDirectConversation_nonMemberGetsNotMemberWithoutTypeOracle() {
        UUID directId = directConversation.getId();
        when(conversationRepository.findById(directId)).thenReturn(Optional.of(directConversation));
        when(memberRepository.findByConversation_IdAndUser_Id(directId, memberId))
                .thenReturn(Optional.empty());

        ApiException ex = catchThrowableOfType(
                () -> inviteService.createOrRotateInviteLink(memberId, directId, null),
                ApiException.class);
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
    }

    @Test
    public void createLink_expiryInPast_failsValidation() {
        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, adminId))
                .thenReturn(Optional.of(memberRow(groupConversation, adminUser, ConversationMember.Role.ADMIN)));

        CreateInviteLinkRequest request = new CreateInviteLinkRequest(
                Instant.now().minus(Duration.ofHours(1)), null, false);

        ApiException ex = catchThrowableOfType(
                () -> inviteService.createOrRotateInviteLink(adminId, conversationId, request),
                ApiException.class);
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    public void createLink_expiryExceeds30Days_failsValidation() {
        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, adminId))
                .thenReturn(Optional.of(memberRow(groupConversation, adminUser, ConversationMember.Role.ADMIN)));

        CreateInviteLinkRequest request = new CreateInviteLinkRequest(
                Instant.now().plus(Duration.ofDays(31)), null, false);

        ApiException ex = catchThrowableOfType(
                () -> inviteService.createOrRotateInviteLink(adminId, conversationId, request),
                ApiException.class);
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    public void createLink_negativeMaxUses_failsValidation() {
        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, adminId))
                .thenReturn(Optional.of(memberRow(groupConversation, adminUser, ConversationMember.Role.ADMIN)));

        CreateInviteLinkRequest request = new CreateInviteLinkRequest(null, 0, false);

        ApiException ex = catchThrowableOfType(
                () -> inviteService.createOrRotateInviteLink(adminId, conversationId, request),
                ApiException.class);
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    public void patchLink_nullRequiresApproval_failsValidation() {
        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, adminId))
                .thenReturn(Optional.of(memberRow(groupConversation, adminUser, ConversationMember.Role.ADMIN)));

        ApiException ex = catchThrowableOfType(
                () -> inviteService.patchInviteLink(adminId, conversationId, new PatchInviteLinkRequest(null)),
                ApiException.class);
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    // =========================================================================
    // Create, Rotate, Revoke & Metadata
    // =========================================================================

    @Test
    public void createLink_success_generatesTokenAndStoresHashed() {
        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, adminId))
                .thenReturn(Optional.of(memberRow(groupConversation, adminUser, ConversationMember.Role.ADMIN)));
        when(linkRepository.findAllByConversation_IdAndRevokedAtIsNull(conversationId)).thenReturn(List.of());
        when(linkRepository.save(any(GroupInviteLink.class))).thenAnswer(i -> {
            GroupInviteLink link = i.getArgument(0);
            ReflectionTestUtils.setField(link, "id", UUID.randomUUID());
            return link;
        });

        CreateInviteLinkRequest request = new CreateInviteLinkRequest(
                Instant.now().plus(Duration.ofDays(7)), 10, true);

        InviteLinkResponse response = inviteService.createOrRotateInviteLink(adminId, conversationId, request);

        assertThat(response.token()).isNotBlank();
        assertThat(response.requiresApproval()).isTrue();
        assertThat(response.maxUses()).isEqualTo(10);
        assertThat(response.useCount()).isEqualTo(0);

        ArgumentCaptor<GroupInviteLink> captor = ArgumentCaptor.forClass(GroupInviteLink.class);
        verify(linkRepository).save(captor.capture());
        GroupInviteLink saved = captor.getValue();
        // Plaintext token is never stored in DB
        assertThat(saved.getTokenHash()).isNotEqualTo(response.token());
        assertThat(saved.getTokenHash()).isEqualTo(tokenGenerator.hashToken(response.token()));
    }

    @Test
    public void createLink_existingActiveLink_rotatesByRevokingOld() {
        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, adminId))
                .thenReturn(Optional.of(memberRow(groupConversation, adminUser, ConversationMember.Role.ADMIN)));

        GroupInviteLink existing = new GroupInviteLink(
                groupConversation, adminUser, "oldhash", false, null, null);
        when(linkRepository.findAllByConversation_IdAndRevokedAtIsNull(conversationId))
                .thenReturn(List.of(existing));
        when(linkRepository.save(any(GroupInviteLink.class))).thenAnswer(i -> i.getArgument(0));

        inviteService.createOrRotateInviteLink(adminId, conversationId, null);

        assertThat(existing.isRevoked()).isTrue();
        assertThat(existing.getRevokedBy()).isEqualTo(adminUser);
        verify(linkRepository).saveAllAndFlush(List.of(existing));
    }

    @Test
    public void revokeLink_success_marksRevoked() {
        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, adminId))
                .thenReturn(Optional.of(memberRow(groupConversation, adminUser, ConversationMember.Role.ADMIN)));

        GroupInviteLink active = new GroupInviteLink(
                groupConversation, adminUser, "hash123", false, null, null);
        when(linkRepository.findByConversation_IdAndRevokedAtIsNull(conversationId)).thenReturn(Optional.of(active));

        inviteService.revokeInviteLink(adminId, conversationId);

        assertThat(active.isRevoked()).isTrue();
        verify(linkRepository).save(active);
    }

    @Test
    public void getActiveLink_returnsMetadataWithoutPlaintextToken() {
        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, adminId))
                .thenReturn(Optional.of(memberRow(groupConversation, adminUser, ConversationMember.Role.ADMIN)));

        GroupInviteLink active = new GroupInviteLink(
                groupConversation, adminUser, "hash123", true, null, 5);
        ReflectionTestUtils.setField(active, "id", UUID.randomUUID());
        when(linkRepository.findByConversation_IdAndRevokedAtIsNull(conversationId)).thenReturn(Optional.of(active));

        InviteLinkResponse response = inviteService.getActiveInviteLink(adminId, conversationId);

        assertThat(response.id()).isEqualTo(active.getId());
        assertThat(response.token()).isNull(); // Plaintext token cannot be recovered from hash
        assertThat(response.requiresApproval()).isTrue();
        assertThat(response.maxUses()).isEqualTo(5);
    }

    // =========================================================================
    // Safe Preview & Uniform Errors
    // =========================================================================

    @Test
    public void resolvePreview_success_returnsTitleAvatarCountNeverMemberList() {
        String rawToken = "valid_preview_token";
        String hash = tokenGenerator.hashToken(rawToken);

        GroupInviteLink link = new GroupInviteLink(
                groupConversation, adminUser, hash, true, null, null);
        when(linkRepository.findByTokenHash(hash)).thenReturn(Optional.of(link));
        when(memberRepository.countByConversation_Id(conversationId)).thenReturn(3L);
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, strangerId)).thenReturn(false);

        InvitePreviewResponse preview = inviteService.resolvePreview(strangerId, rawToken, "127.0.0.1");

        assertThat(preview.conversationId()).isEqualTo(conversationId);
        assertThat(preview.title()).isEqualTo("Test Group");
        assertThat(preview.memberCount()).isEqualTo(3);
        assertThat(preview.requiresApproval()).isTrue();
        assertThat(preview.isMember()).isFalse();
        verify(rateLimiter).checkResolve(strangerId, "127.0.0.1");
    }

    @Test
    public void resolvePreview_blockedCreator_throwsUniformNotFound() {
        String rawToken = "blocked_preview_token";
        String hash = tokenGenerator.hashToken(rawToken);
        GroupInviteLink link = new GroupInviteLink(
                groupConversation, adminUser, hash, true, null, null);
        when(linkRepository.findByTokenHash(hash)).thenReturn(Optional.of(link));
        when(blockRepository.existsBetweenEitherDirection(strangerId, adminId)).thenReturn(true);

        ApiException ex = catchThrowableOfType(
                () -> inviteService.resolvePreview(strangerId, rawToken, "127.0.0.1"),
                ApiException.class);
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_FOUND);
    }

    @Test
    public void resolvePreview_uniformNotFound_forInvalidTokens() {
        // 1. Non-existent token
        String unknownToken = "unknown_token";
        String unknownHash = tokenGenerator.hashToken(unknownToken);
        when(linkRepository.findByTokenHash(unknownHash)).thenReturn(Optional.empty());

        ApiException ex1 = catchThrowableOfType(
                () -> inviteService.resolvePreview(strangerId, unknownToken, "127.0.0.1"),
                ApiException.class);
        assertThat(ex1.getCode()).isEqualTo(ApiErrorCode.NOT_FOUND);

        // 2. Expired token
        String expiredToken = "expired_token";
        String expiredHash = tokenGenerator.hashToken(expiredToken);
        GroupInviteLink expired = new GroupInviteLink(
                groupConversation, adminUser, expiredHash, false, Instant.now().minus(Duration.ofMinutes(1)), null);
        when(linkRepository.findByTokenHash(expiredHash)).thenReturn(Optional.of(expired));

        ApiException ex2 = catchThrowableOfType(
                () -> inviteService.resolvePreview(strangerId, expiredToken, "127.0.0.1"),
                ApiException.class);
        assertThat(ex2.getCode()).isEqualTo(ApiErrorCode.NOT_FOUND);
        assertThat(ex2.getMessage()).isEqualTo(ex1.getMessage()); // Uniform message

        // 3. Revoked token
        String revokedToken = "revoked_token";
        String revokedHash = tokenGenerator.hashToken(revokedToken);
        GroupInviteLink revoked = new GroupInviteLink(
                groupConversation, adminUser, revokedHash, false, null, null);
        revoked.revoke(adminUser, Instant.now());
        when(linkRepository.findByTokenHash(revokedHash)).thenReturn(Optional.of(revoked));

        ApiException ex3 = catchThrowableOfType(
                () -> inviteService.resolvePreview(strangerId, revokedToken, "127.0.0.1"),
                ApiException.class);
        assertThat(ex3.getCode()).isEqualTo(ApiErrorCode.NOT_FOUND);
        assertThat(ex3.getMessage()).isEqualTo(ex1.getMessage());

        // 4. Used-up token
        String usedToken = "used_token";
        String usedHash = tokenGenerator.hashToken(usedToken);
        GroupInviteLink usedUp = new GroupInviteLink(
                groupConversation, adminUser, usedHash, false, null, 1);
        usedUp.incrementUseCount();
        when(linkRepository.findByTokenHash(usedHash)).thenReturn(Optional.of(usedUp));

        ApiException ex4 = catchThrowableOfType(
                () -> inviteService.resolvePreview(strangerId, usedToken, "127.0.0.1"),
                ApiException.class);
        assertThat(ex4.getCode()).isEqualTo(ApiErrorCode.NOT_FOUND);
        assertThat(ex4.getMessage()).isEqualTo(ex1.getMessage());
    }

    // =========================================================================
    // Join Flow (Direct vs Approval) & Member Cap
    // =========================================================================

    @Test
    public void join_withoutApproval_directMemberAdditionAndUseCountIncremented() {
        String token = "direct_join_token";
        String hash = tokenGenerator.hashToken(token);

        GroupInviteLink link = new GroupInviteLink(
                groupConversation, adminUser, hash, false, null, 10);
        UUID linkId = UUID.randomUUID();
        ReflectionTestUtils.setField(link, "id", linkId);

        when(linkRepository.findByTokenHash(hash)).thenReturn(Optional.of(link));
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, strangerId)).thenReturn(false);
        when(banRepository.isBannedFromLink(conversationId, strangerId, linkId)).thenReturn(false);
        when(conversationRepository.findByIdForUpdate(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.countByConversation_Id(conversationId)).thenReturn(2L);
        when(linkRepository.findByIdForUpdate(linkId)).thenReturn(Optional.of(link));
        when(linkRepository.tryConsumeUse(linkId)).thenReturn(1);

        JoinResponse response = inviteService.join(strangerId, token, "127.0.0.1");

        assertThat(response.status()).isEqualTo("JOINED");
        assertThat(response.conversationId()).isEqualTo(conversationId);
        assertThat(response.requestId()).isNull();
        verify(linkRepository).tryConsumeUse(linkId);
        verify(groupService).addMemberFromInvite(strangerId, conversationId, null);
    }

    @Test
    public void join_alreadyMember_idempotentSuccess() {
        String token = "token123";
        String hash = tokenGenerator.hashToken(token);

        GroupInviteLink link = new GroupInviteLink(
                groupConversation, adminUser, hash, false, null, null);
        when(linkRepository.findByTokenHash(hash)).thenReturn(Optional.of(link));
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, memberId)).thenReturn(true);

        JoinResponse response = inviteService.join(memberId, token, "127.0.0.1");

        assertThat(response.status()).isEqualTo("ALREADY_MEMBER");
        verify(groupService, never()).addMemberFromInvite(any(), any(), any());
    }

    @Test
    public void join_removedByAdmin_forbiddenViaSameLink() {
        String token = "banned_user_token";
        String hash = tokenGenerator.hashToken(token);

        GroupInviteLink link = new GroupInviteLink(
                groupConversation, adminUser, hash, false, null, null);
        UUID linkId = UUID.randomUUID();
        ReflectionTestUtils.setField(link, "id", linkId);

        when(linkRepository.findByTokenHash(hash)).thenReturn(Optional.of(link));
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, strangerId)).thenReturn(false);
        when(banRepository.isBannedFromLink(conversationId, strangerId, linkId)).thenReturn(true);

        ApiException ex = catchThrowableOfType(
                () -> inviteService.join(strangerId, token, "127.0.0.1"),
                ApiException.class);
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);
        verify(groupService, never()).addMemberFromInvite(any(), any(), any());
    }

    @Test
    public void join_memberCapReached_failsValidation() {
        String token = "cap_token";
        String hash = tokenGenerator.hashToken(token);

        GroupInviteLink link = new GroupInviteLink(
                groupConversation, adminUser, hash, false, null, null);
        UUID linkId = UUID.randomUUID();
        ReflectionTestUtils.setField(link, "id", linkId);

        when(linkRepository.findByTokenHash(hash)).thenReturn(Optional.of(link));
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, strangerId)).thenReturn(false);
        when(banRepository.isBannedFromLink(conversationId, strangerId, linkId)).thenReturn(false);
        when(conversationRepository.findByIdForUpdate(conversationId)).thenReturn(Optional.of(groupConversation));
        // maxMembers = 5 configured in setUp()
        when(memberRepository.countByConversation_Id(conversationId)).thenReturn(5L);

        ApiException ex = catchThrowableOfType(
                () -> inviteService.join(strangerId, token, "127.0.0.1"),
                ApiException.class);
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(ex.getDetails()).containsEntry("limit", 5);
    }

    /**
     * Boundary of the join cap (cap 5): a join landing the group at cap-1
     * (resulting 4) or exactly cap (resulting 5) is admitted; a join into a
     * full group (5) is refused without burning a link use.
     */
    @ParameterizedTest
    @CsvSource({"3,true", "4,true", "5,false"})
    public void join_enforcesTheMemberCapAtTheBoundary(int membersBefore, boolean allowed) {
        String token = "join_cap_boundary";
        String hash = tokenGenerator.hashToken(token);

        GroupInviteLink link = new GroupInviteLink(
                groupConversation, adminUser, hash, false, null, null);
        UUID linkId = UUID.randomUUID();
        ReflectionTestUtils.setField(link, "id", linkId);

        when(linkRepository.findByTokenHash(hash)).thenReturn(Optional.of(link));
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, strangerId)).thenReturn(false);
        when(banRepository.isBannedFromLink(conversationId, strangerId, linkId)).thenReturn(false);
        when(memberRepository.countByConversation_Id(conversationId))
                .thenReturn((long) membersBefore);
        lenient().when(linkRepository.findByIdForUpdate(linkId)).thenReturn(Optional.of(link));
        lenient().when(linkRepository.tryConsumeUse(linkId)).thenReturn(1);

        if (allowed) {
            JoinResponse response = inviteService.join(strangerId, token, "127.0.0.1");

            assertThat(response.status()).isEqualTo("JOINED");
            verify(groupService).addMemberFromInvite(strangerId, conversationId, null);
        } else {
            ApiException ex = catchThrowableOfType(
                    () -> inviteService.join(strangerId, token, "127.0.0.1"),
                    ApiException.class);

            assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
            assertThat(ex.getDetails()).containsEntry("limit", 5);
            verify(linkRepository, never()).tryConsumeUse(any());
            verify(groupService, never()).addMemberFromInvite(any(), any(), any());
        }
    }

    @Test
    public void join_requiresApproval_createsPendingRequest() {
        String token = "approval_token";
        String hash = tokenGenerator.hashToken(token);

        GroupInviteLink link = new GroupInviteLink(
                groupConversation, adminUser, hash, true, null, null);
        UUID linkId = UUID.randomUUID();
        ReflectionTestUtils.setField(link, "id", linkId);

        when(linkRepository.findByTokenHash(hash)).thenReturn(Optional.of(link));
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, strangerId)).thenReturn(false);
        when(banRepository.isBannedFromLink(conversationId, strangerId, linkId)).thenReturn(false);
        when(conversationRepository.findByIdForUpdate(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.countByConversation_Id(conversationId)).thenReturn(2L);
        when(linkRepository.findByIdForUpdate(linkId)).thenReturn(Optional.of(link));
        when(joinRequestRepository.findByConversation_IdAndUser_IdAndStatus(
                conversationId, strangerId, GroupJoinRequest.Status.PENDING)).thenReturn(Optional.empty());
        when(joinRequestRepository.findFirstByConversation_IdAndUser_IdOrderByCreatedAtDesc(
                conversationId, strangerId)).thenReturn(Optional.empty());
        UUID reqId = UUID.randomUUID();
        when(joinRequestRepository.save(any(GroupJoinRequest.class))).thenAnswer(i -> {
            GroupJoinRequest r = i.getArgument(0);
            ReflectionTestUtils.setField(r, "id", reqId);
            return r;
        });

        JoinResponse response = inviteService.join(strangerId, token, "127.0.0.1");

        assertThat(response.status()).isEqualTo("PENDING");
        assertThat(response.requestId()).isEqualTo(reqId);
        verify(groupService, never()).addMemberFromInvite(any(), any(), any());
    }

    @Test
    public void join_alreadyPending_returnsExistingPendingIdempotently() {
        String token = "approval_token";
        String hash = tokenGenerator.hashToken(token);

        GroupInviteLink link = new GroupInviteLink(
                groupConversation, adminUser, hash, true, null, null);
        UUID linkId = UUID.randomUUID();
        ReflectionTestUtils.setField(link, "id", linkId);

        when(linkRepository.findByTokenHash(hash)).thenReturn(Optional.of(link));
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, strangerId)).thenReturn(false);
        when(banRepository.isBannedFromLink(conversationId, strangerId, linkId)).thenReturn(false);
        when(conversationRepository.findByIdForUpdate(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.countByConversation_Id(conversationId)).thenReturn(2L);
        when(linkRepository.findByIdForUpdate(linkId)).thenReturn(Optional.of(link));

        UUID existingReqId = UUID.randomUUID();
        GroupJoinRequest existingReq = new GroupJoinRequest(groupConversation, link, strangerUser);
        ReflectionTestUtils.setField(existingReq, "id", existingReqId);
        when(joinRequestRepository.findByConversation_IdAndUser_IdAndStatus(
                conversationId, strangerId, GroupJoinRequest.Status.PENDING)).thenReturn(Optional.of(existingReq));

        JoinResponse response = inviteService.join(strangerId, token, "127.0.0.1");

        assertThat(response.status()).isEqualTo("PENDING");
        assertThat(response.requestId()).isEqualTo(existingReqId);
        verify(joinRequestRepository, never()).save(any());
    }

    @Test
    public void join_previouslyRejected_failsForbidden() {
        String token = "approval_token";
        String hash = tokenGenerator.hashToken(token);

        GroupInviteLink link = new GroupInviteLink(
                groupConversation, adminUser, hash, true, null, null);
        UUID linkId = UUID.randomUUID();
        ReflectionTestUtils.setField(link, "id", linkId);

        when(linkRepository.findByTokenHash(hash)).thenReturn(Optional.of(link));
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, strangerId)).thenReturn(false);
        when(banRepository.isBannedFromLink(conversationId, strangerId, linkId)).thenReturn(false);
        when(conversationRepository.findByIdForUpdate(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.countByConversation_Id(conversationId)).thenReturn(2L);
        when(linkRepository.findByIdForUpdate(linkId)).thenReturn(Optional.of(link));
        when(joinRequestRepository.findByConversation_IdAndUser_IdAndStatus(
                conversationId, strangerId, GroupJoinRequest.Status.PENDING)).thenReturn(Optional.empty());

        GroupJoinRequest rejectedReq = new GroupJoinRequest(groupConversation, link, strangerUser);
        rejectedReq.reject(adminUser, Instant.now());
        when(joinRequestRepository.findFirstByConversation_IdAndUser_IdOrderByCreatedAtDesc(
                conversationId, strangerId)).thenReturn(Optional.of(rejectedReq));

        ApiException ex = catchThrowableOfType(
                () -> inviteService.join(strangerId, token, "127.0.0.1"),
                ApiException.class);
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);
    }

    // =========================================================================
    // Admin Approval & Rejection Flow
    // =========================================================================

    @Test
    public void approveJoinRequest_success_addsMemberAndUpdatesStatus() {
        UUID reqId = UUID.randomUUID();
        GroupInviteLink link = new GroupInviteLink(
                groupConversation, adminUser, "hash", true, null, 10);
        UUID linkId = UUID.randomUUID();
        ReflectionTestUtils.setField(link, "id", linkId);

        GroupJoinRequest request = new GroupJoinRequest(groupConversation, link, strangerUser);
        ReflectionTestUtils.setField(request, "id", reqId);

        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, adminId))
                .thenReturn(Optional.of(memberRow(groupConversation, adminUser, ConversationMember.Role.ADMIN)));
        when(joinRequestRepository.findById(reqId)).thenReturn(Optional.of(request));
        when(conversationRepository.findByIdForUpdate(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.countByConversation_Id(conversationId)).thenReturn(2L);
        when(linkRepository.findByIdForUpdate(linkId)).thenReturn(Optional.of(link));
        when(linkRepository.tryConsumeUse(linkId)).thenReturn(1);
        when(joinRequestRepository.save(request)).thenReturn(request);

        JoinRequestResponse response = inviteService.approveJoinRequest(adminId, conversationId, reqId);

        assertThat(response.status()).isEqualTo("APPROVED");
        assertThat(response.reviewedBy()).isEqualTo(adminId);
        verify(linkRepository).tryConsumeUse(linkId);
        verify(groupService).addMemberFromInvite(strangerId, conversationId, adminId);
    }

    @Test
    public void rejectJoinRequest_success_updatesStatus() {
        UUID reqId = UUID.randomUUID();
        GroupJoinRequest request = new GroupJoinRequest(groupConversation, null, strangerUser);
        ReflectionTestUtils.setField(request, "id", reqId);

        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, adminId))
                .thenReturn(Optional.of(memberRow(groupConversation, adminUser, ConversationMember.Role.ADMIN)));
        when(joinRequestRepository.findById(reqId)).thenReturn(Optional.of(request));
        when(joinRequestRepository.save(request)).thenReturn(request);

        JoinRequestResponse response = inviteService.rejectJoinRequest(adminId, conversationId, reqId);

        assertThat(response.status()).isEqualTo("REJECTED");
        assertThat(response.reviewedBy()).isEqualTo(adminId);
        verify(groupService, never()).addMemberFromInvite(any(), any(), any());
    }

    @Test
    public void approveJoinRequest_alreadyApproved_idempotent() {
        UUID reqId = UUID.randomUUID();
        GroupJoinRequest request = new GroupJoinRequest(groupConversation, null, strangerUser);
        ReflectionTestUtils.setField(request, "id", reqId);
        request.approve(adminUser, Instant.now());

        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, adminId))
                .thenReturn(Optional.of(memberRow(groupConversation, adminUser, ConversationMember.Role.ADMIN)));
        when(joinRequestRepository.findById(reqId)).thenReturn(Optional.of(request));

        JoinRequestResponse response = inviteService.approveJoinRequest(adminId, conversationId, reqId);

        assertThat(response.status()).isEqualTo("APPROVED");
        verify(groupService, never()).addMemberFromInvite(any(), any(), any());
    }

    @Test
    public void rejectJoinRequest_alreadyRejected_idempotent() {
        UUID reqId = UUID.randomUUID();
        GroupJoinRequest request = new GroupJoinRequest(groupConversation, null, strangerUser);
        ReflectionTestUtils.setField(request, "id", reqId);
        request.reject(adminUser, Instant.now());

        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, adminId))
                .thenReturn(Optional.of(memberRow(groupConversation, adminUser, ConversationMember.Role.ADMIN)));
        when(joinRequestRepository.findById(reqId)).thenReturn(Optional.of(request));

        JoinRequestResponse response = inviteService.rejectJoinRequest(adminId, conversationId, reqId);

        assertThat(response.status()).isEqualTo("REJECTED");
    }

    @Test
    public void approveJoinRequest_onRejectedRequest_failsValidation() {
        UUID reqId = UUID.randomUUID();
        GroupJoinRequest request = new GroupJoinRequest(groupConversation, null, strangerUser);
        ReflectionTestUtils.setField(request, "id", reqId);
        request.reject(adminUser, Instant.now());

        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, adminId))
                .thenReturn(Optional.of(memberRow(groupConversation, adminUser, ConversationMember.Role.ADMIN)));
        when(joinRequestRepository.findById(reqId)).thenReturn(Optional.of(request));

        ApiException ex = catchThrowableOfType(
                () -> inviteService.approveJoinRequest(adminId, conversationId, reqId),
                ApiException.class);
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    public void approveJoinRequest_bannedRequester_failsForbidden() {
        UUID reqId = UUID.randomUUID();
        GroupInviteLink link = new GroupInviteLink(
                groupConversation, adminUser, "hash", true, null, 10);
        UUID linkId = UUID.randomUUID();
        ReflectionTestUtils.setField(link, "id", linkId);

        GroupJoinRequest request = new GroupJoinRequest(groupConversation, link, strangerUser);
        ReflectionTestUtils.setField(request, "id", reqId);

        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, adminId))
                .thenReturn(Optional.of(memberRow(groupConversation, adminUser, ConversationMember.Role.ADMIN)));
        when(joinRequestRepository.findById(reqId)).thenReturn(Optional.of(request));
        when(banRepository.isBannedFromLink(conversationId, strangerId, linkId)).thenReturn(true);

        ApiException ex = catchThrowableOfType(
                () -> inviteService.approveJoinRequest(adminId, conversationId, reqId),
                ApiException.class);
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);
        verify(linkRepository, never()).tryConsumeUse(any());
        verify(groupService, never()).addMemberFromInvite(any(), any(), any());
    }

    @Test
    public void approveJoinRequest_requesterAlreadyMember_skipsLinkUseAndAdd() {
        UUID reqId = UUID.randomUUID();
        GroupInviteLink link = new GroupInviteLink(
                groupConversation, adminUser, "hash", true, null, 10);
        UUID linkId = UUID.randomUUID();
        ReflectionTestUtils.setField(link, "id", linkId);

        GroupJoinRequest request = new GroupJoinRequest(groupConversation, link, strangerUser);
        ReflectionTestUtils.setField(request, "id", reqId);

        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, adminId))
                .thenReturn(Optional.of(memberRow(groupConversation, adminUser, ConversationMember.Role.ADMIN)));
        when(joinRequestRepository.findById(reqId)).thenReturn(Optional.of(request));
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, strangerId))
                .thenReturn(true);
        when(joinRequestRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        JoinRequestResponse response = inviteService.approveJoinRequest(adminId, conversationId, reqId);

        assertThat(response.status()).isEqualTo("APPROVED");
        verify(linkRepository, never()).tryConsumeUse(any());
        verify(groupService, never()).addMemberFromInvite(any(), any(), any());
    }

    /**
     * Boundary of the approval cap (cap 5): approving while the group is at
     * cap-1 (resulting 4) or exactly cap-1's successor (resulting 5 = cap) is
     * accepted; approving a full group (5) is refused, and the refusal must
     * burn neither a link use nor the request's PENDING status.
     */
    @ParameterizedTest
    @CsvSource({"3,true", "4,true", "5,false"})
    public void approveJoinRequest_enforcesTheMemberCapAtTheBoundary(int membersBefore, boolean allowed) {
        UUID reqId = UUID.randomUUID();
        GroupInviteLink link = new GroupInviteLink(
                groupConversation, adminUser, "hash", true, null, 10);
        UUID linkId = UUID.randomUUID();
        ReflectionTestUtils.setField(link, "id", linkId);

        GroupJoinRequest request = new GroupJoinRequest(groupConversation, link, strangerUser);
        ReflectionTestUtils.setField(request, "id", reqId);

        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, adminId))
                .thenReturn(Optional.of(memberRow(groupConversation, adminUser, ConversationMember.Role.ADMIN)));
        when(joinRequestRepository.findById(reqId)).thenReturn(Optional.of(request));
        when(memberRepository.countByConversation_Id(conversationId))
                .thenReturn((long) membersBefore);
        lenient().when(linkRepository.findByIdForUpdate(linkId)).thenReturn(Optional.of(link));
        lenient().when(linkRepository.tryConsumeUse(linkId)).thenReturn(1);
        lenient().when(joinRequestRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        if (allowed) {
            JoinRequestResponse response = inviteService.approveJoinRequest(adminId, conversationId, reqId);

            assertThat(response.status()).isEqualTo("APPROVED");
            verify(groupService).addMemberFromInvite(strangerId, conversationId, adminId);
        } else {
            ApiException ex = catchThrowableOfType(ApiException.class,
                    () -> inviteService.approveJoinRequest(adminId, conversationId, reqId));

            assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
            assertThat(ex.getDetails()).containsEntry("limit", 5);
            verify(linkRepository, never()).tryConsumeUse(any());
            verify(groupService, never()).addMemberFromInvite(any(), any(), any());
            verify(joinRequestRepository, never()).save(any(GroupJoinRequest.class));
        }
    }

    /**
     * The approval path must own the conversation row before the cap count
     * and keep it through the member insert — the lockReview serialization
     * (users → conversation → request → link → insert) that makes concurrent
     * approvals safe the same way join()'s own conversation lock does.
     */
    @Test
    public void approveJoinRequest_capCheckRunsUnderTheConversationRowLock() {
        UUID reqId = UUID.randomUUID();
        GroupInviteLink link = new GroupInviteLink(
                groupConversation, adminUser, "hash", true, null, 10);
        UUID linkId = UUID.randomUUID();
        ReflectionTestUtils.setField(link, "id", linkId);

        GroupJoinRequest request = new GroupJoinRequest(groupConversation, link, strangerUser);
        ReflectionTestUtils.setField(request, "id", reqId);

        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, adminId))
                .thenReturn(Optional.of(memberRow(groupConversation, adminUser, ConversationMember.Role.ADMIN)));
        when(joinRequestRepository.findById(reqId)).thenReturn(Optional.of(request));
        when(memberRepository.countByConversation_Id(conversationId)).thenReturn(2L);
        when(linkRepository.findByIdForUpdate(linkId)).thenReturn(Optional.of(link));
        when(linkRepository.tryConsumeUse(linkId)).thenReturn(1);
        when(joinRequestRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        inviteService.approveJoinRequest(adminId, conversationId, reqId);

        InOrder order = inOrder(conversationRepository, joinRequestRepository,
                memberRepository, linkRepository, groupService);
        order.verify(conversationRepository).findByIdForUpdate(conversationId);
        order.verify(joinRequestRepository).findByIdForUpdate(reqId);
        order.verify(memberRepository).countByConversation_Id(conversationId);
        order.verify(linkRepository).findByIdForUpdate(linkId);
        order.verify(linkRepository).tryConsumeUse(linkId);
        order.verify(groupService).addMemberFromInvite(strangerId, conversationId, adminId);
    }

    // =========================================================================
    // B-04: pending approvals survive rotation / revocation / expiry / maxUses
    // =========================================================================

    @Test
    public void approveJoinRequest_afterLinkRevoked_stillApprovesAndCountsAgainstMaxUses() {
        UUID reqId = UUID.randomUUID();
        GroupInviteLink link = new GroupInviteLink(
                groupConversation, adminUser, "hash", true, null, 10);
        UUID linkId = UUID.randomUUID();
        ReflectionTestUtils.setField(link, "id", linkId);
        link.revoke(adminUser, Instant.now());
        GroupJoinRequest request = pendingApprovalFixture(link, reqId);
        when(linkRepository.findInactiveLinkForReview(conversationId, reqId)).thenReturn(Optional.of(linkId));
        when(linkRepository.findByIdForUpdate(linkId)).thenReturn(Optional.of(link));

        JoinRequestResponse response = inviteService.approveJoinRequest(adminId, conversationId, reqId);

        assertThat(response.status()).isEqualTo("APPROVED");
        // The approval is counted on the dead link, so maxUses still bounds how many
        // pending requests from that link can be admitted.
        assertThat(link.getUseCount()).isEqualTo(1);
        verify(linkRepository, never()).tryConsumeUse(any());
        verify(groupService).addMemberFromInvite(strangerId, conversationId, adminId);
    }

    @Test
    public void approveJoinRequest_afterLinkExpired_stillApprovesAndCountsAgainstMaxUses() {
        UUID reqId = UUID.randomUUID();
        GroupInviteLink link = new GroupInviteLink(
                groupConversation, adminUser, "hash", true,
                Instant.now().minus(Duration.ofMinutes(1)), 10);
        UUID linkId = UUID.randomUUID();
        ReflectionTestUtils.setField(link, "id", linkId);
        pendingApprovalFixture(link, reqId);
        when(linkRepository.findInactiveLinkForReview(conversationId, reqId)).thenReturn(Optional.of(linkId));
        when(linkRepository.findByIdForUpdate(linkId)).thenReturn(Optional.of(link));

        JoinRequestResponse response = inviteService.approveJoinRequest(adminId, conversationId, reqId);

        assertThat(response.status()).isEqualTo("APPROVED");
        assertThat(link.getUseCount()).isEqualTo(1);
        verify(linkRepository, never()).tryConsumeUse(any());
        verify(groupService).addMemberFromInvite(strangerId, conversationId, adminId);
    }

    @Test
    public void approveJoinRequest_exhaustedLinkUsesTheNewActiveLink() {
        UUID reqId = UUID.randomUUID();
        GroupInviteLink oldLink = new GroupInviteLink(
                groupConversation, adminUser, "old-hash", true, null, 1);
        UUID oldLinkId = UUID.randomUUID();
        ReflectionTestUtils.setField(oldLink, "id", oldLinkId);
        oldLink.incrementUseCount(); // maxUses=1 is already spent
        GroupInviteLink newLink = new GroupInviteLink(
                groupConversation, adminUser, "new-hash", true, null, 3);
        UUID newLinkId = UUID.randomUUID();
        ReflectionTestUtils.setField(newLink, "id", newLinkId);
        pendingApprovalFixture(oldLink, reqId);
        when(linkRepository.findByIdForUpdate(oldLinkId)).thenReturn(Optional.of(oldLink));
        when(linkRepository.findByConversation_IdAndRevokedAtIsNull(conversationId))
                .thenReturn(Optional.of(newLink));
        when(linkRepository.findByIdForUpdate(newLinkId)).thenReturn(Optional.of(newLink));
        when(linkRepository.tryConsumeUse(newLinkId)).thenReturn(1);

        JoinRequestResponse response = inviteService.approveJoinRequest(adminId, conversationId, reqId);

        assertThat(response.status()).isEqualTo("APPROVED");
        verify(linkRepository).tryConsumeUse(newLinkId);
        verify(linkRepository, never()).tryConsumeUse(oldLinkId);
        verify(groupService).addMemberFromInvite(strangerId, conversationId, adminId);
    }

    @Test
    public void approveJoinRequest_exhaustedLinkWithoutReplacement_returnsClearErrorAndLeavesPending() {
        UUID reqId = UUID.randomUUID();
        GroupInviteLink link = new GroupInviteLink(
                groupConversation, adminUser, "hash", true, null, 1);
        UUID linkId = UUID.randomUUID();
        ReflectionTestUtils.setField(link, "id", linkId);
        link.incrementUseCount();
        GroupJoinRequest request = pendingApprovalFixture(link, reqId);
        when(linkRepository.findByIdForUpdate(linkId)).thenReturn(Optional.of(link));
        when(linkRepository.findByConversation_IdAndRevokedAtIsNull(conversationId))
                .thenReturn(Optional.of(link));

        ApiException ex = catchThrowableOfType(
                ApiException.class, () -> inviteService.approveJoinRequest(adminId, conversationId, reqId));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_FOUND);
        assertThat(ex.getMessage()).contains("new invite link");
        assertThat(request.getStatus()).isEqualTo(GroupJoinRequest.Status.PENDING);
        verify(linkRepository, never()).tryConsumeUse(any());
        verify(groupService, never()).addMemberFromInvite(any(), any(), any());
    }

    private GroupJoinRequest pendingApprovalFixture(GroupInviteLink link, UUID reqId) {
        GroupJoinRequest request = new GroupJoinRequest(groupConversation, link, strangerUser);
        ReflectionTestUtils.setField(request, "id", reqId);
        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(groupConversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, adminId))
                .thenReturn(Optional.of(memberRow(groupConversation, adminUser, ConversationMember.Role.ADMIN)));
        when(joinRequestRepository.findById(reqId)).thenReturn(Optional.of(request));
        when(memberRepository.countByConversation_Id(conversationId)).thenReturn(2L);
        lenient().when(joinRequestRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        return request;
    }
}
