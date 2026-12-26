package com.nexachat.observability;

import com.nexachat.attachment.service.AvatarReferenceCoordinator;
import com.nexachat.archive.repository.ArchiveRepository;
import com.nexachat.auth.service.JwtService;
import com.nexachat.auth.google.repository.UserIdentityRepository;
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
import com.nexachat.notification.repository.UserDeviceTokenRepository;
import com.nexachat.reminder.repository.ConversationReminderRepository;
import com.nexachat.scheduled.repository.ScheduledMessageRepository;
import com.nexachat.poll.repository.PollOptionRepository;
import com.nexachat.poll.repository.PollRepository;
import com.nexachat.poll.repository.PollVoteRepository;
import com.nexachat.user.entity.User;
import com.nexachat.user.model.UserAuthValidity;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.TestPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
/**
 * Shared wiring for the observability web tests. The {@code test} profile
 * excludes JPA and Flyway, so the repositories are mocked exactly as in
 * {@code NexaChatApplicationTests}.
 */
@SpringBootTest
@TestPropertySource(properties = "nexachat.security.admin-phones=+84900000001")
public abstract class ObservabilityHealthTestBase {

    private static final String ADMIN_PHONE = "+84900000001";

    @MockitoBean
    protected UserRepository userRepository;
    @MockitoBean
    protected UserBlockRepository userBlockRepository;
    @MockitoBean
    protected com.nexachat.auth.repository.RefreshTokenRepository refreshTokenRepository;
    @MockitoBean
    protected UserIdentityRepository userIdentityRepository;
    @MockitoBean
    protected CallRecordRepository callRecordRepository;

    @MockitoBean
    protected ContactRepository contactRepository;
    @MockitoBean
    protected ConversationRepository conversationRepository;
    @MockitoBean
    protected ConversationMemberRepository conversationMemberRepository;

    @MockitoBean
    protected ConversationPinWriteRepository conversationPinWriteRepository;
    @MockitoBean
    protected MessageRepository messageRepository;
    @MockitoBean
    protected MessageAttachmentRepository messageAttachmentRepository;
    @MockitoBean
    protected MessageReactionRepository messageReactionRepository;
    @MockitoBean
    protected ReactionEventRepository reactionEventRepository;
    @MockitoBean
    protected RequestIdempotencyRepository requestIdempotencyRepository;
    @MockitoBean
    protected PinnedMessageRepository pinnedMessageRepository;
    @MockitoBean
    protected MessageStarRepository messageStarRepository;
    @MockitoBean
    protected ReportRepository reportRepository;
    @MockitoBean
    protected UserDeviceTokenRepository userDeviceTokenRepository;
    @MockitoBean
    protected com.nexachat.notification.webpush.WebPushSubscriptionRepository webPushSubscriptionRepository;
    @MockitoBean
    protected ConversationReminderRepository conversationReminderRepository;
    @MockitoBean
    protected ScheduledMessageRepository scheduledMessageRepository;

    @MockitoBean
    protected ArchiveRepository archiveRepository;

    @MockitoBean
    protected PollRepository pollRepository;

    @MockitoBean
    protected PollOptionRepository pollOptionRepository;

    @MockitoBean
    protected PollVoteRepository pollVoteRepository;

    @MockitoBean
    protected GroupInviteLinkRepository groupInviteLinkRepository;

    @MockitoBean
    protected GroupJoinRequestRepository groupJoinRequestRepository;

    @MockitoBean
    protected GroupInviteBanRepository groupInviteBanRepository;

    @MockitoBean
    protected EntityManager entityManager;

    @MockitoBean
    protected JdbcTemplate jdbcTemplate;

    @MockitoBean
    protected AvatarReferenceCoordinator avatarReferenceCoordinator;

    protected static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException exception) {
            throw new IllegalStateException("Could not allocate a management port", exception);
        }
    }

    protected static Path tempStorageRoot() {
        try {
            return Files.createTempDirectory("nexachat-obs-health-");
        } catch (IOException exception) {
            throw new IllegalStateException("Could not create a storage root", exception);
        }
    }

    protected static String url(int port, String path) {
        return "http://127.0.0.1:" + port + path;
    }

    /** A valid admin access token for {@code userId}; the mocked repository accepts it. */
    protected String accessToken(JwtService jwtService, UUID userId) {
        when(userRepository.existsById(userId)).thenReturn(true);
        when(userRepository.findAuthValidityById(userId))
                .thenReturn(Optional.of(new UserAuthValidity(userId, null)));
        User user = mock(User.class);
        when(user.getId()).thenReturn(userId);
        when(user.getRole()).thenReturn(User.Role.ADMIN);
        when(user.getPhone()).thenReturn(ADMIN_PHONE);
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        return jwtService.generateAccessToken(user);
    }
}
