package com.nexachat.attachment;

import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.message.entity.MessageAttachment;
import com.nexachat.message.repository.MessageAttachmentRepository;
import com.nexachat.notification.service.DefaultFcmPushService;
import com.nexachat.notification.service.FcmGateway;
import com.nexachat.notification.model.PushResult;
import com.nexachat.notification.entity.UserDeviceToken;
import com.nexachat.notification.repository.UserDeviceTokenRepository;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.io.ByteArrayInputStream;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.attachment.service.AttachmentService;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.attachment.support.UploadAdmission;
/** B4-T4: Zero open DB transaction during S3 storage open() or FCM push gateway calls. */
public class TransactionScopeTest {

    @Test
    public void attachmentLoadContentReleasesReadOnlyTransactionBeforeOpeningStorageStream() throws Exception {
        UUID ownerId = UUID.randomUUID();
        UUID attachmentId = UUID.randomUUID();
        MessageAttachmentRepository repo = mock(MessageAttachmentRepository.class);
        StorageService storage = mock(StorageService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<PlatformTransactionManager> txProvider = mock(ObjectProvider.class);
        when(txProvider.getObject()).thenReturn(new StubTxManager());

        AttachmentService service = new AttachmentService(
                repo, mock(ConversationMemberRepository.class), storage, mock(UserRepository.class),
                new UploadAdmission(UploadAdmission.DEFAULT_MAX_CONCURRENT, UploadAdmission.DEFAULT_ACQUIRE_TIMEOUT_MILLIS),
                txProvider);

        User owner = User.create("+84901112233", "hash", "Owner");
        org.springframework.test.util.ReflectionTestUtils.setField(owner, "id", ownerId);
        MessageAttachment attachment = MessageAttachment.upload(
                owner, "attachments/x.png", "x.png", "image/png", 4L, null, null, null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(attachment, "id", attachmentId);

        AtomicBoolean lookupTxActive = new AtomicBoolean(false);
        AtomicBoolean lookupTxReadOnly = new AtomicBoolean(false);
        AtomicBoolean storageOpenTxActive = new AtomicBoolean(true);

        when(repo.findById(attachmentId)).thenAnswer(inv -> {
            lookupTxActive.set(TransactionSynchronizationManager.isActualTransactionActive());
            lookupTxReadOnly.set(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
            return Optional.of(attachment);
        });
        when(storage.open("attachments/x.png")).thenAnswer(inv -> {
            storageOpenTxActive.set(TransactionSynchronizationManager.isActualTransactionActive());
            return new StorageService.StreamHandle(new ByteArrayInputStream(new byte[] { 1, 2, 3, 4 }), 4L);
        });

        try (AttachmentService.AttachmentContent loaded = service.loadContent(attachmentId, ownerId)) {
            assertThat(loaded.attachment().getId()).isEqualTo(attachmentId);
        }
        assertThat(lookupTxActive.get()).isTrue();
        assertThat(lookupTxReadOnly.get()).isTrue();
        assertThat(storageOpenTxActive.get()).isFalse();
    }

    @Test
    public void defaultFcmPushServiceCarriesNoTransactionalBoundaryDuringGatewayCalls() {
        for (Method m : DefaultFcmPushService.class.getDeclaredMethods()) {
            assertThat(m.isAnnotationPresent(Transactional.class))
                    .as("DefaultFcmPushService.%s must not hold @Transactional across FCM HTTP", m.getName())
                    .isFalse();
        }
        UserDeviceTokenRepository tokens = mock(UserDeviceTokenRepository.class);
        FcmGateway gateway = mock(FcmGateway.class);
        DefaultFcmPushService service = new DefaultFcmPushService(tokens, gateway);

        UUID userId = UUID.randomUUID();
        User user = mock(User.class);
        when(tokens.findByUserId(userId)).thenReturn(List.of(
                UserDeviceToken.create(user, "tok-1", UserDeviceToken.Platform.ANDROID, "Pixel")));
        AtomicBoolean txActiveDuringFcm = new AtomicBoolean(true);
        when(gateway.sendDataPush(anyString(), anyMap(), anyString(), anyLong())).thenAnswer(inv -> {
            txActiveDuringFcm.set(TransactionSynchronizationManager.isActualTransactionActive());
            return CompletableFuture.completedFuture(PushResult.success("msg-1"));
        });

        service.sendNewMessageNotification(userId, UUID.randomUUID(), UUID.randomUUID(), 1L, "Alice", false);
        assertThat(txActiveDuringFcm.get()).isFalse();
    }

    private static final class StubTxManager extends AbstractPlatformTransactionManager {
        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
    }
}
