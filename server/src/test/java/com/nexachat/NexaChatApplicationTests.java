package com.nexachat;

import com.nexachat.attachment.AvatarReferenceCoordinator;
import com.nexachat.archive.ArchiveRepository;
import com.nexachat.auth.JwtProperties;
import com.nexachat.auth.google.UserIdentityRepository;
import com.nexachat.auth.JwtService;
import com.nexachat.auth.RefreshTokenRepository;
import com.nexachat.call.CallRecordRepository;
import com.nexachat.contact.ContactRepository;
import com.nexachat.conversation.ConversationMemberRepository;
import com.nexachat.conversation.ConversationPinWriteRepository;
import com.nexachat.conversation.ConversationRepository;
import com.nexachat.invite.GroupInviteBanRepository;
import com.nexachat.invite.GroupInviteLinkRepository;
import com.nexachat.invite.GroupJoinRequestRepository;
import com.nexachat.message.MessageAttachmentRepository;
import com.nexachat.message.MessageReactionRepository;
import com.nexachat.message.MessageRepository;
import com.nexachat.message.MessageStarRepository;
import com.nexachat.message.PinnedMessageRepository;
import com.nexachat.message.ReactionEventRepository;
import com.nexachat.message.RequestIdempotencyRepository;
import com.nexachat.report.ReportRepository;
import com.nexachat.reminder.ConversationReminderRepository;
import com.nexachat.scheduled.ScheduledMessageRepository;
import com.nexachat.poll.PollOptionRepository;
import com.nexachat.poll.PollRepository;
import com.nexachat.poll.PollVoteRepository;
import com.nexachat.user.UserBlockRepository;
import com.nexachat.user.UserRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class NexaChatApplicationTests {

    // The "test" profile excludes JPA autoconfiguration (no live database), so the
    // repositories are not real beans — register mocks to satisfy service wiring.
    @MockitoBean
    private UserRepository userRepository;

    @MockitoBean
    private UserBlockRepository userBlockRepository;

    @MockitoBean
    private RefreshTokenRepository refreshTokenRepository;

    @MockitoBean
    private UserIdentityRepository userIdentityRepository;

    @MockitoBean
    private CallRecordRepository callRecordRepository;

    @MockitoBean
    private ContactRepository contactRepository;

    @MockitoBean
    private ConversationRepository conversationRepository;

    @MockitoBean
    private ConversationMemberRepository conversationMemberRepository;

    @MockitoBean
    private ConversationPinWriteRepository conversationPinWriteRepository;

    @MockitoBean
    private MessageRepository messageRepository;

    @MockitoBean
    private MessageAttachmentRepository messageAttachmentRepository;

    @MockitoBean
    private MessageReactionRepository messageReactionRepository;

    @MockitoBean
    private ReactionEventRepository reactionEventRepository;

    @MockitoBean
    private RequestIdempotencyRepository requestIdempotencyRepository;

    @MockitoBean
    private PinnedMessageRepository pinnedMessageRepository;

    @MockitoBean
    private MessageStarRepository messageStarRepository;

    @MockitoBean
    private ReportRepository reportRepository;

    @MockitoBean
    private com.nexachat.notification.UserDeviceTokenRepository userDeviceTokenRepository;

    @MockitoBean
    private ConversationReminderRepository conversationReminderRepository;

    @MockitoBean
    private ScheduledMessageRepository scheduledMessageRepository;

    @MockitoBean
    private ArchiveRepository archiveRepository;

    @MockitoBean
    private PollRepository pollRepository;

    @MockitoBean
    private PollOptionRepository pollOptionRepository;

    @MockitoBean
    private PollVoteRepository pollVoteRepository;

    @MockitoBean
    private GroupInviteLinkRepository groupInviteLinkRepository;

    @MockitoBean
    private GroupJoinRequestRepository groupJoinRequestRepository;

    @MockitoBean
    private GroupInviteBanRepository groupInviteBanRepository;

    @MockitoBean
    private EntityManager entityManager;

    @MockitoBean
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private AvatarReferenceCoordinator avatarReferenceCoordinator;

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private JwtProperties jwtProperties;

    @Test
    void contextLoads() {
        assertThat(applicationContext.getBean(JwtService.class)).isNotNull();
        assertThat(applicationContext.getBean(com.nexachat.admin.AdminProperties.class)
                .alerts().referenceOnly()).isTrue();
        assertThat(jwtProperties.secret()).isNotBlank();
    }
}
