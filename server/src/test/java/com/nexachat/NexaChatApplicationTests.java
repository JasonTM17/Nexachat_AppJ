package com.nexachat;

import com.nexachat.attachment.service.AvatarReferenceCoordinator;
import com.nexachat.archive.repository.ArchiveRepository;
import com.nexachat.auth.config.JwtProperties;
import com.nexachat.auth.google.repository.UserIdentityRepository;
import com.nexachat.auth.service.JwtService;
import com.nexachat.auth.repository.RefreshTokenRepository;
import com.nexachat.call.repository.CallRecordRepository;
import com.nexachat.contact.repository.ContactRepository;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationPinWriteRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.invite.repository.GroupInviteBanRepository;
import com.nexachat.invite.repository.GroupInviteLinkRepository;
import com.nexachat.invite.repository.GroupJoinRequestRepository;
import com.nexachat.message.repository.MessageAttachmentRepository;
import com.nexachat.message.repository.MessageReactionRepository;
import com.nexachat.message.repository.MessageRepository;
import com.nexachat.message.repository.MessageStarRepository;
import com.nexachat.message.repository.PinnedMessageRepository;
import com.nexachat.message.repository.ReactionEventRepository;
import com.nexachat.message.repository.RequestIdempotencyRepository;
import com.nexachat.report.repository.ReportRepository;
import com.nexachat.reminder.repository.ConversationReminderRepository;
import com.nexachat.scheduled.repository.ScheduledMessageRepository;
import com.nexachat.poll.repository.PollOptionRepository;
import com.nexachat.poll.repository.PollRepository;
import com.nexachat.poll.repository.PollVoteRepository;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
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
    private com.nexachat.notification.repository.UserDeviceTokenRepository userDeviceTokenRepository;

    @MockitoBean
    private com.nexachat.notification.webpush.WebPushSubscriptionRepository webPushSubscriptionRepository;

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
        assertThat(applicationContext.getBean(com.nexachat.admin.config.AdminProperties.class)
                .alerts().referenceOnly()).isTrue();
        assertThat(jwtProperties.secret()).isNotBlank();
    }
}
