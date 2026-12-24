package com.nexachat.bot;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.config.properties.SecurityProperties;
import com.nexachat.contact.entity.Contact;
import com.nexachat.contact.entity.ContactId;
import com.nexachat.contact.repository.ContactRepository;
import com.nexachat.contact.service.ContactService;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.contact.dto.ContactResponse;
import com.nexachat.presence.support.PresenceSessionState;
import com.nexachat.user.support.ActiveUserSupport;
import com.nexachat.user.service.PhoneService;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.service.UserBlockService;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.user.service.UserService;
import com.nexachat.user.service.UserSettingsService;
import com.nexachat.user.dto.UserResponse;
import com.nexachat.user.dto.UserSettingsResponse;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Pageable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit guards for the HUMAN profile, contact, block and settings boundary:
 * BOT identities are rejected before mutations while suspended-HUMAN
 * relationship policy and HUMAN searches stay intact.
 */
class BotHumanRelationshipGuardTest {

    private static ApiException apiFailure(Runnable action) {
        ApiException failure = catchThrowableOfType(ApiException.class, action::run);
        assertThat(failure).isNotNull();
        return failure;
    }

    private static User human(UUID id, String displayName) {
        User user = User.create("+8490000" + String.format("%04d", Math.abs(id.hashCode() % 10000)),
                "hash", displayName);
        ReflectionTestUtils.setField(user, "id", id);
        return user;
    }

    private static User suspendedHuman(UUID id, String displayName) {
        User user = human(id, displayName);
        user.suspend(Instant.parse("2026-12-22T10:00:00Z"), "Policy check", null);
        return user;
    }

    private static User bot(UUID id, String displayName) {
        User user = User.createBot(displayName);
        ReflectionTestUtils.setField(user, "id", id);
        return user;
    }

    // -------------------------------------------------------- ActiveUserSupport

    @Test
    void activeUserSupportRejectsBotButPreservesSuspendedHumanProfilePolicy() {
        UUID botId = UUID.randomUUID();
        UUID suspendedId = UUID.randomUUID();
        User bot = bot(botId, "Bot Profile");
        User suspended = suspendedHuman(suspendedId, "Suspended Human");
        UserRepository users = mock(UserRepository.class);
        when(users.findByIdForUpdate(botId)).thenReturn(Optional.of(bot));
        when(users.findByIdForUpdate(suspendedId)).thenReturn(Optional.of(suspended));

        assertThat(apiFailure(() -> ActiveUserSupport.requireActiveForUpdate(users, botId)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> ActiveUserSupport.requireActiveForUpdate(users, UUID.randomUUID())).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);

        User loaded = ActiveUserSupport.requireActiveForUpdate(users, suspendedId);
        assertThat(loaded.getId()).isEqualTo(suspendedId);
        assertThat(loaded.isSuspended()).isTrue();
        assertThatCode(() -> ActiveUserSupport.assertActiveHuman(suspended)).doesNotThrowAnyException();
    }

    // --------------------------------------------------------------- UserService

    @Test
    void userServiceRejectsBotProfileMutationsAndKeepsSuspendedHumanUpdate() {
        UUID botId = UUID.randomUUID();
        UUID humanId = UUID.randomUUID();
        UserRepository users = mock(UserRepository.class);
        PhoneService phones = mock(PhoneService.class);
        ContactRepository contacts = mock(ContactRepository.class);
        UserBlockRepository blocks = mock(UserBlockRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        User bot = bot(botId, "Bot Profile");
        when(users.findByIdForUpdate(botId)).thenReturn(Optional.of(bot));
        when(users.findById(botId)).thenReturn(Optional.of(bot));
        when(phones.toE164(anyString())).thenReturn("+84912345678");
        UserService service = new UserService(users, phones, contacts, blocks,
                new SecurityProperties(List.of(), List.of(), List.of(), "X-Forwarded-For"), encoder);

        assertThat(apiFailure(() -> service.getById(botId)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> service.updateDisplayName(botId, "Hijacked")).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> service.removePhone(botId, "pw")).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> service.linkPhone(botId, "+84912345678", null)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        verify(users, never()).save(any());
        verify(users, never()).saveAndFlush(any());

        User suspended = suspendedHuman(humanId, "Suspended Human");
        when(users.findByIdForUpdate(humanId)).thenReturn(Optional.of(suspended));
        User updated = service.updateDisplayName(humanId, "  Still Human  ");
        assertThat(updated.getDisplayName()).isEqualTo("Still Human");
        verify(users).save(suspended);
    }

    @Test
    void userServiceSearchRejectsBotCallerAndExcludesBotMatches() {
        UUID botCaller = UUID.randomUUID();
        UUID humanCaller = UUID.randomUUID();
        UUID humanId = UUID.randomUUID();
        UUID botId = UUID.randomUUID();
        UserRepository users = mock(UserRepository.class);
        PhoneService phones = mock(PhoneService.class);
        ContactRepository contacts = mock(ContactRepository.class);
        UserBlockRepository blocks = mock(UserBlockRepository.class);
        UserService service = new UserService(users, phones, contacts, blocks,
                new SecurityProperties(List.of(), List.of(), List.of(), "X-Forwarded-For"),
                mock(PasswordEncoder.class));

        when(users.findAccountKindById(botCaller)).thenReturn(Optional.of(User.AccountKind.BOT));
        assertThat(apiFailure(() -> service.search(botCaller, null, null, "Lan")).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        verify(users, never()).searchByDisplayNamePrefix(anyString(), any(), any(Pageable.class));
        verify(users, never()).findByPhoneAndDeletedAtIsNull(anyString());
        verify(users, never()).findActiveByVerifiedEmail(anyString());

        when(users.findAccountKindById(humanCaller)).thenReturn(Optional.of(User.AccountKind.HUMAN));
        User human = human(humanId, "Lan Human");
        User bot = bot(botId, "Lan Bot");
        when(users.searchByDisplayNamePrefix(eq("Lan"), eq(humanCaller), any(Pageable.class)))
                .thenReturn(List.of(bot, human));
        when(contacts.findMutualContactUserIdsAmong(eq(humanCaller), any())).thenReturn(List.of());
        when(blocks.findRelatedIdsEitherDirection(eq(humanCaller), any())).thenReturn(List.of());

        List<UserResponse> matches = service.search(humanCaller, null, null, "Lan");
        assertThat(matches).extracting(UserResponse::id).containsExactly(humanId);

        when(users.findByPhoneAndDeletedAtIsNull("+84912345678"))
                .thenReturn(Optional.of(bot));
        when(phones.toE164("+84912345678")).thenReturn("+84912345678");
        assertThat(service.search(humanCaller, "+84912345678", null, null)).isEmpty();
    }

    // ------------------------------------------------------------- ContactService

    @Test
    void contactServiceRejectsBotOwnerAndTargetBeforePersistence() {
        UUID botId = UUID.randomUUID();
        UUID humanId = UUID.randomUUID();
        ContactRepository contacts = mock(ContactRepository.class);
        UserRepository users = mock(UserRepository.class);
        PhoneService phones = mock(PhoneService.class);
        ContactService service = new ContactService(contacts, users, phones,
                mock(UserBlockRepository.class));

        when(users.findAccountKindById(botId)).thenReturn(Optional.of(User.AccountKind.BOT));
        assertThat(apiFailure(() -> service.addByPhone(botId, "+84912345678")).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> service.addByEmail(botId, "bot@example.com")).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> service.updateAlias(botId, humanId, "Alias")).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> service.delete(botId, humanId)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        verifyNoInteractions(contacts, phones);

        when(users.findAccountKindById(humanId)).thenReturn(Optional.of(User.AccountKind.HUMAN));
        when(phones.toE164("+84912345678")).thenReturn("+84912345678");
        User botTarget = bot(botId, "Bot Target");
        when(users.findByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(Optional.of(botTarget));
        assertThat(apiFailure(() -> service.addByPhone(humanId, "+84912345678")).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> service.updateAlias(humanId, botId, "Alias")).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> service.delete(humanId, botId)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        verify(contacts, never()).saveAndFlush(any());
        verify(contacts, never()).save(any());
        verify(contacts, never()).delete(any());
    }

    @Test
    void contactServicePreservesSuspendedHumanRelationships() {
        UUID ownerId = UUID.randomUUID();
        UUID suspendedId = UUID.randomUUID();
        ContactRepository contacts = mock(ContactRepository.class);
        UserRepository users = mock(UserRepository.class);
        PhoneService phones = mock(PhoneService.class);
        ContactService service = new ContactService(contacts, users, phones,
                mock(UserBlockRepository.class));
        User owner = human(ownerId, "Owner");
        User suspended = suspendedHuman(suspendedId, "Suspended Target");
        when(users.findAccountKindById(ownerId)).thenReturn(Optional.of(User.AccountKind.HUMAN));
        when(users.findAccountKindById(suspendedId)).thenReturn(Optional.of(User.AccountKind.HUMAN));
        when(phones.toE164("+84912345678")).thenReturn("+84912345678");
        when(users.findByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(Optional.of(suspended));
        when(users.findById(ownerId)).thenReturn(Optional.of(owner));
        when(contacts.saveAndFlush(any(Contact.class))).thenAnswer(invocation -> invocation.getArgument(0));

        ContactResponse added = service.addByPhone(ownerId, "+84912345678");
        assertThat(added.contactUserId()).isEqualTo(suspendedId);
        verify(contacts).saveAndFlush(any(Contact.class));

        Contact contact = Contact.add(owner, suspended);
        when(contacts.findById(new ContactId(ownerId, suspendedId))).thenReturn(Optional.of(contact));
        ContactResponse aliased = service.updateAlias(ownerId, suspendedId, "  Friend  ");
        assertThat(aliased.aliasName()).isEqualTo("Friend");
        service.delete(ownerId, suspendedId);
        verify(contacts).delete(contact);
    }

    // ------------------------------------------------------------ UserBlockService

    @Test
    void userBlockServiceRejectsBotCallerAndTargetForBlockAndUnblock() {
        UUID botId = UUID.randomUUID();
        UUID humanId = UUID.randomUUID();
        UserBlockRepository blocks = mock(UserBlockRepository.class);
        UserRepository users = mock(UserRepository.class);
        UserBlockService service = new UserBlockService(blocks, users, org.mockito.Mockito.mock(org.springframework.context.ApplicationEventPublisher.class));

        when(users.findAccountKindById(botId)).thenReturn(Optional.of(User.AccountKind.BOT));
        when(users.findAccountKindById(humanId)).thenReturn(Optional.of(User.AccountKind.HUMAN));
        User botTarget = bot(botId, "Bot Target");
        when(users.findById(botId)).thenReturn(Optional.of(botTarget));

        assertThat(apiFailure(() -> service.block(botId, humanId)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> service.block(humanId, botId)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> service.unblock(botId, humanId)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> service.unblock(humanId, botId)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        verify(blocks, never()).insertIgnoringConflict(any(), any());
        verify(blocks, never()).deleteOne(any(), any());
        verify(users, never()).lockForKeyShareSorted(anyList());
    }

    @Test
    void userBlockServiceKeepsSuspendedHumanPolicy() {
        UUID callerId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        UserBlockRepository blocks = mock(UserBlockRepository.class);
        UserRepository users = mock(UserRepository.class);
        UserBlockService service = new UserBlockService(blocks, users, org.mockito.Mockito.mock(org.springframework.context.ApplicationEventPublisher.class));
        User suspended = suspendedHuman(targetId, "Suspended Target");
        when(users.findAccountKindById(callerId)).thenReturn(Optional.of(User.AccountKind.HUMAN));
        when(users.findAccountKindById(targetId)).thenReturn(Optional.of(User.AccountKind.HUMAN));
        when(users.findById(targetId)).thenReturn(Optional.of(suspended));
        when(blocks.insertIgnoringConflict(callerId, targetId)).thenReturn(1);
        when(blocks.deleteOne(callerId, targetId)).thenReturn(1);

        service.block(callerId, targetId);
        service.unblock(callerId, targetId);

        verify(users, org.mockito.Mockito.times(2))
                .lockForNoKeyUpdateSorted(List.of(callerId, targetId));
        verify(blocks).insertIgnoringConflict(callerId, targetId);
        verify(blocks).deleteOne(callerId, targetId);
    }

    // --------------------------------------------------------- UserSettingsService

    @Test
    void userSettingsMutationsRejectBotAndKeepSuspendedHumanPreferences() {
        UUID botId = UUID.randomUUID();
        UUID humanId = UUID.randomUUID();
        UserRepository users = mock(UserRepository.class);
        ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
        ConversationMemberRepository members = mock(ConversationMemberRepository.class);
        UserSettingsService service = new UserSettingsService(users, members,
                mock(UserBlockRepository.class), mock(PresenceSessionState.class), events);
        User bot = bot(botId, "Bot Settings");
        when(users.findByIdForUpdate(botId)).thenReturn(Optional.of(bot));

        assertThat(apiFailure(() -> service.setShowPresence(botId, false)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> service.updateSettings(botId, false, false, true)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(bot.isShowPresence()).isFalse();
        assertThat(bot.isShowSeen()).isFalse();
        assertThat(bot.isAiSummaryConsent()).isFalse();
        verifyNoInteractions(events, members);

        User suspended = suspendedHuman(humanId, "Suspended Human");
        when(users.findByIdForUpdate(humanId)).thenReturn(Optional.of(suspended));
        UserSettingsResponse response = service.updateSettings(humanId, null, false, true);
        assertThat(response.showSeen()).isFalse();
        assertThat(response.aiSummaryConsent()).isTrue();
    }
}
