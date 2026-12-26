package com.nexachat.user.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.presence.support.PresenceSessionState;
import com.nexachat.presence.event.UserPresenceChangedEvent;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;
import com.nexachat.user.entity.User;
import com.nexachat.user.event.UserPresenceVisibilityChangedEvent;
import com.nexachat.user.repository.UserRepository;
public class UserSettingsServiceTest {

    @Test
    public void settingsReadAndUpdatePersistOnlyTheCallerPreference() {
        UserRepository repository = mock(UserRepository.class);
        UserSettingsService service = service(repository, mock(ConversationMemberRepository.class),
                mock(PresenceSessionState.class), mock(ApplicationEventPublisher.class));
        UUID userId = UUID.randomUUID();
        User user = User.create("+84901112233", "hash", "User");
        when(repository.findById(userId)).thenReturn(Optional.of(user));
        when(repository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));

        assertThat(service.get(userId).showPresence()).isTrue();
        assertThat(service.get(userId).showSeen()).isTrue();
        assertThat(service.get(userId).aiSummaryConsent()).isFalse();
        assertThat(service.get(userId).emailNotifications()).isFalse();
        assertThat(service.setShowPresence(userId, false).showPresence()).isFalse();
        assertThat(service.get(userId).aiSummaryConsent()).isFalse();
        assertThat(service.updateSettings(userId, null, false, null).showSeen()).isFalse();
        assertThat(service.updateSettings(userId, null, null, null, null, null, null, true)
                .emailNotifications()).isTrue();
        assertThat(service.get(userId).showPresence()).isFalse();
        assertThat(service.get(userId).showSeen()).isFalse();
        assertThat(service.updateSettings(userId, null, null, null, null, null, null, false)
                .emailNotifications()).isFalse();
        verify(repository, org.mockito.Mockito.times(7)).findById(userId);
        verify(repository, org.mockito.Mockito.times(4)).findByIdForUpdate(userId);
    }

    @Test
    public void partialUpdatesLeaveTheOmittedSettingUnchanged() {
        UserRepository repository = mock(UserRepository.class);
        UserSettingsService service = service(repository, mock(ConversationMemberRepository.class),
                mock(PresenceSessionState.class), mock(ApplicationEventPublisher.class));
        UUID userId = UUID.randomUUID();
        User user = User.create("+84901112234", "hash", "User");
        when(repository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));

        assertThat(service.updateSettings(userId, null, null, true))
                .satisfies(settings -> {
                    assertThat(settings.showPresence()).isTrue();
                    assertThat(settings.aiSummaryConsent()).isTrue();
                });
        assertThat(service.updateSettings(userId, false, null, null))
                .satisfies(settings -> {
                    assertThat(settings.showPresence()).isFalse();
                    assertThat(settings.aiSummaryConsent()).isTrue();
                });
        assertThat(service.updateSettings(userId, null, null, false))
                .satisfies(settings -> {
                    assertThat(settings.showPresence()).isFalse();
                    assertThat(settings.showSeen()).isTrue();
                    assertThat(settings.aiSummaryConsent()).isFalse();
                });
        assertThat(service.updateSettings(userId, null, false, null))
                .satisfies(settings -> {
                    assertThat(settings.showPresence()).isFalse();
                    assertThat(settings.showSeen()).isFalse();
                    assertThat(settings.aiSummaryConsent()).isFalse();
                });
    }

    @Test
    public void settingsForMissingAccountReturnsUserNotFound() {
        UserRepository repository = mock(UserRepository.class);
        UserSettingsService service = service(repository, mock(ConversationMemberRepository.class),
                mock(PresenceSessionState.class), mock(ApplicationEventPublisher.class));
        UUID userId = UUID.randomUUID();
        when(repository.findById(userId)).thenReturn(Optional.empty());

        ApiException error = catchThrowableOfType(ApiException.class, () -> service.get(userId));

        assertThat(error.getCode()).isEqualTo(ApiErrorCode.USER_NOT_FOUND);
    }

    @Test
    public void hidingPresenceWhileOnlinePublishesOfflineWithoutLastSeen() {
        UserRepository repository = mock(UserRepository.class);
        ConversationMemberRepository memberRepository = mock(ConversationMemberRepository.class);
        PresenceSessionState sessionState = mock(PresenceSessionState.class);
        ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
        UserSettingsService service = service(repository, memberRepository, sessionState, eventPublisher);
        UUID userId = UUID.randomUUID();
        UUID peerId = UUID.randomUUID();
        User user = User.create("+84901112235", "hash", "User");
        when(repository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));
        when(sessionState.isOnline(userId)).thenReturn(true);
        when(memberRepository.findDirectPeerUserIds(userId)).thenReturn(List.of(peerId));

        service.updateSettings(userId, false, null, null);

        verify(eventPublisher).publishEvent(
                new UserPresenceChangedEvent(userId, false, null, List.of(peerId)));
    }

    @Test
    public void showingPresenceWhileOnlinePublishesOnline() {
        UserRepository repository = mock(UserRepository.class);
        ConversationMemberRepository memberRepository = mock(ConversationMemberRepository.class);
        PresenceSessionState sessionState = mock(PresenceSessionState.class);
        ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
        UserSettingsService service = service(repository, memberRepository, sessionState, eventPublisher);
        UUID userId = UUID.randomUUID();
        UUID peerId = UUID.randomUUID();
        User user = User.create("+84901112236", "hash", "User");
        user.changeShowPresence(false);
        when(repository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));
        when(sessionState.isOnline(userId)).thenReturn(true);
        when(memberRepository.findDirectPeerUserIds(userId)).thenReturn(List.of(peerId));

        service.updateSettings(userId, true, null, null);

        verify(eventPublisher).publishEvent(
                new UserPresenceChangedEvent(userId, true, null, List.of(peerId)));
    }

    @Test
    public void offlineVisibilityChangePublishesMirrorUpdateButNoStompPresenceUpdate() {
        UserRepository repository = mock(UserRepository.class);
        ConversationMemberRepository memberRepository = mock(ConversationMemberRepository.class);
        PresenceSessionState sessionState = mock(PresenceSessionState.class);
        ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
        UserSettingsService service = service(repository, memberRepository, sessionState, eventPublisher);
        UUID userId = UUID.randomUUID();
        User user = User.create("+84901112237", "hash", "User");
        when(repository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));
        when(sessionState.isOnline(userId)).thenReturn(true);

        service.updateSettings(userId, true, null, null);

        when(sessionState.isOnline(userId)).thenReturn(false);
        service.updateSettings(userId, false, null, null);

        verify(eventPublisher).publishEvent(new UserPresenceVisibilityChangedEvent(userId, false));
        verify(eventPublisher, never()).publishEvent(org.mockito.ArgumentMatchers.isA(UserPresenceChangedEvent.class));
        verifyNoInteractions(memberRepository);
    }

    @Test
    public void repeatedPresenceHideRetriesAfterTheCommittedProjectionFailed() {
        UserRepository repository = mock(UserRepository.class);
        ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
        UserSettingsService service = service(repository, mock(ConversationMemberRepository.class),
                mock(PresenceSessionState.class), eventPublisher);
        UUID userId = UUID.randomUUID();
        User user = User.create("+84901112238", "hash", "User");
        when(repository.findById(userId)).thenReturn(Optional.of(user));
        when(repository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));
        doThrow(new IllegalStateException("provider failure")).doNothing()
                .when(eventPublisher).publishEvent(any(UserPresenceVisibilityChangedEvent.class));

        assertThatThrownBy(() -> service.updateSettings(userId, false, null, null))
                .isInstanceOf(IllegalStateException.class);
        assertThat(service.updateSettings(userId, false, null, null).showPresence()).isFalse();

        verify(eventPublisher, times(2)).publishEvent(new UserPresenceVisibilityChangedEvent(userId, false));
    }

    @Test
    public void quietHoursPushMuteAndPreferredLanguageValidateAndPersist() {
        UserRepository repository = mock(UserRepository.class);
        UserSettingsService service = service(repository, mock(ConversationMemberRepository.class),
                mock(PresenceSessionState.class), mock(ApplicationEventPublisher.class));
        UUID userId = UUID.randomUUID();
        User user = User.create("+84901112299", "hash", "User");
        when(repository.findById(userId)).thenReturn(Optional.of(user));
        when(repository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));

        var req = new com.nexachat.user.dto.UpdateUserSettingsRequest(
                null, null, null, null, null, null, null,
                true, 22 * 60 + 30, 6 * 60 + 45, "Asia/Ho_Chi_Minh",
                java.time.Instant.now().plus(java.time.Duration.ofHours(2)), null, "zh-CN");
        var updated = service.updateSettings(userId, req);
        assertThat(updated.quietHoursEnabled()).isTrue();
        assertThat(updated.quietHoursStartMinute()).isEqualTo(22 * 60 + 30);
        assertThat(updated.quietHoursEndMinute()).isEqualTo(6 * 60 + 45);
        assertThat(updated.quietHoursTimezone()).isEqualTo("Asia/Ho_Chi_Minh");
        assertThat(updated.pushMutedUntil()).isNotNull();
        assertThat(updated.preferredLanguage()).isEqualTo("zh");

        var cleared = service.updateSettings(userId, new com.nexachat.user.dto.UpdateUserSettingsRequest(
                null, null, null, null, null, null, null,
                null, null, null, null, null, true, "  "));
        assertThat(cleared.pushMutedUntil()).isNull();
        assertThat(cleared.preferredLanguage()).isNull();

        assertThatThrownBy(() -> service.updateSettings(userId, new com.nexachat.user.dto.UpdateUserSettingsRequest(
                null, null, null, null, null, null, null,
                null, 1440, null, null, null, null, null)))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> service.updateSettings(userId, new com.nexachat.user.dto.UpdateUserSettingsRequest(
                null, null, null, null, null, null, null,
                null, null, null, "Not/AZone", null, null, null)))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> service.updateSettings(userId, new com.nexachat.user.dto.UpdateUserSettingsRequest(
                null, null, null, null, null, null, null,
                null, null, null, null, null, null, "fr")))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> service.updateSettings(userId, new com.nexachat.user.dto.UpdateUserSettingsRequest(
                null, null, null, null, null, null, null,
                null, null, null, null,
                java.time.Instant.now().plus(java.time.Duration.ofDays(31)), null, null)))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    private static UserSettingsService service(UserRepository repository,
                                               ConversationMemberRepository memberRepository,
                                               PresenceSessionState sessionState,
                                               ApplicationEventPublisher eventPublisher) {
        return new UserSettingsService(repository, memberRepository,
                mock(com.nexachat.user.repository.UserBlockRepository.class), sessionState, eventPublisher);
    }
}
