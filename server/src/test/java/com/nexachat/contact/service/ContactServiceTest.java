package com.nexachat.contact.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.contact.dto.ContactResponse;
import com.nexachat.user.service.PhoneService;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.contact.entity.Contact;
import com.nexachat.contact.entity.ContactId;
import com.nexachat.contact.repository.ContactRepository;
@ExtendWith(MockitoExtension.class)
public class ContactServiceTest {

    @Mock
    private ContactRepository contactRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private PhoneService phoneService;
    @Mock
    private UserBlockRepository blockRepository;

    private ContactService contactService;

    private final UUID ownerId = UUID.randomUUID();

    @BeforeEach
    public void setUp() {
        // lenient: the pass-through save covers every happy-path insert.
        lenient().when(contactRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        contactService = new ContactService(contactRepository, userRepository, phoneService, blockRepository);
    }

    private User userWithId(String phone, String displayName) {
        User user = User.create(phone, "hash", displayName);
        ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
        return user;
    }

    private User owner() {
        User owner = userWithId("+84901112233", "Owner");
        ReflectionTestUtils.setField(owner, "id", ownerId);
        return owner;
    }

    // ------------------------------------------------------------------ add

    @Test
    public void add_success_normalizesFindsAndPersists() {
        User target = userWithId("+84987776655", "Lan");
        when(phoneService.toE164("0987776655")).thenReturn("+84987776655");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84987776655")).thenReturn(Optional.of(target));
        when(userRepository.findById(ownerId)).thenReturn(Optional.of(owner()));

        ContactResponse response = contactService.addByPhone(ownerId, "0987776655");

        assertThat(response.contactUserId()).isEqualTo(target.getId());
        assertThat(response.phone()).isEqualTo("+84987776655");
        assertThat(response.displayName()).isEqualTo("Lan");
        assertThat(response.aliasName()).isNull();

        // The E.164 result, not the raw input, is what hits the database.
        ArgumentCaptor<Contact> saved = ArgumentCaptor.forClass(Contact.class);
        verify(contactRepository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getOwner().getId()).isEqualTo(ownerId);
        assertThat(saved.getValue().getContactUser().getId()).isEqualTo(target.getId());
        verify(phoneService).toE164("0987776655");
    }

    @Test
    public void add_unknownPhone_throwsUserNotFound404() {
        when(phoneService.toE164(anyString())).thenReturn("+84900000001");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84900000001")).thenReturn(Optional.empty());

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> contactService.addByPhone(ownerId, "0900000001"));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        verify(contactRepository, never()).saveAndFlush(any());
    }

    @Test
    public void add_duplicatePk_throwsAlreadyContact409() {
        User target = userWithId("+84987776655", "Lan");
        when(phoneService.toE164(anyString())).thenReturn("+84987776655");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84987776655")).thenReturn(Optional.of(target));
        when(userRepository.findById(ownerId)).thenReturn(Optional.of(owner()));
        when(contactRepository.saveAndFlush(any()))
                .thenThrow(new DataIntegrityViolationException("contacts_pkey"));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> contactService.addByPhone(ownerId, "+84987776655"));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.ALREADY_CONTACT);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.CONFLICT.value());
    }

    @Test
    public void add_self_throwsValidationFailedBeforeInsert() {
        User self = owner();
        when(phoneService.toE164(anyString())).thenReturn("+84901112233");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84901112233")).thenReturn(Optional.of(self));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> contactService.addByPhone(ownerId, "+84901112233"));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        // Service guard fires first — the DB CHECK is only a backstop.
        verify(contactRepository, never()).saveAndFlush(any());
    }

    @Test
    public void add_invalidPhone_throwsValidationFailed() {
        when(phoneService.toE164(anyString())).thenThrow(new IllegalArgumentException("not a phone"));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> contactService.addByPhone(ownerId, "abc"));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(userRepository, never()).findByPhoneAndDeletedAtIsNull(anyString());
        verify(contactRepository, never()).saveAndFlush(any());
    }

    // -------------------------------------------------------- add by userId

    @Test
    public void addByUserId_success_persistsWithoutPhoneLookup() {
        User target = userWithId("+84987776655", "Lan");
        when(userRepository.findByIdAndDeletedAtIsNull(target.getId())).thenReturn(Optional.of(target));
        when(userRepository.findById(ownerId)).thenReturn(Optional.of(owner()));

        ContactResponse response = contactService.addByUserId(ownerId, target.getId());

        assertThat(response.contactUserId()).isEqualTo(target.getId());
        assertThat(response.displayName()).isEqualTo("Lan");
        ArgumentCaptor<Contact> saved = ArgumentCaptor.forClass(Contact.class);
        verify(contactRepository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getOwner().getId()).isEqualTo(ownerId);
        assertThat(saved.getValue().getContactUser().getId()).isEqualTo(target.getId());
        // The userId route never normalizes a phone: redacted targets are the point.
        verify(phoneService, never()).toE164(anyString());
    }

    @Test
    public void addByUserId_unknown_throwsUserNotFound() {
        UUID stranger = UUID.randomUUID();
        when(userRepository.findByIdAndDeletedAtIsNull(stranger)).thenReturn(Optional.empty());

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> contactService.addByUserId(ownerId, stranger));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        verify(contactRepository, never()).saveAndFlush(any());
    }

    @Test
    public void addByUserId_self_throwsValidationFailedBeforeInsert() {
        when(userRepository.findByIdAndDeletedAtIsNull(ownerId)).thenReturn(Optional.of(owner()));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> contactService.addByUserId(ownerId, ownerId));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(contactRepository, never()).saveAndFlush(any());
    }

    @Test
    public void addByUserId_duplicatePk_throwsAlreadyContact409() {
        User target = userWithId("+84987776655", "Lan");
        when(userRepository.findByIdAndDeletedAtIsNull(target.getId())).thenReturn(Optional.of(target));
        when(userRepository.findById(ownerId)).thenReturn(Optional.of(owner()));
        when(contactRepository.saveAndFlush(any()))
                .thenThrow(new DataIntegrityViolationException("contacts_pkey"));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> contactService.addByUserId(ownerId, target.getId()));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.ALREADY_CONTACT);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.CONFLICT.value());
    }

    @Test
    public void addByEmail_success_normalizesAndPersists() {
        User target = userWithId("+84987776655", "Lan");
        target.changeEmail("friend@example.com");
        when(userRepository.findActiveByVerifiedEmail("friend@example.com")).thenReturn(Optional.of(target));
        when(userRepository.findById(ownerId)).thenReturn(Optional.of(owner()));

        ContactResponse response = contactService.addByEmail(ownerId, "  Friend@Example.com  ");

        assertThat(response.contactUserId()).isEqualTo(target.getId());
        verify(userRepository).findActiveByVerifiedEmail("friend@example.com");
        verify(contactRepository).saveAndFlush(any());
    }

    @Test
    public void addByEmail_unknownOrUnverified_throwsUserNotFound404() {
        when(userRepository.findActiveByVerifiedEmail("missing@example.com")).thenReturn(Optional.empty());

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> contactService.addByEmail(ownerId, "missing@example.com"));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        verify(contactRepository, never()).saveAndFlush(any());
    }

    @Test
    public void addByEmail_invalidAddress_throwsValidationFailed() {
        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> contactService.addByEmail(ownerId, "not-an-email"));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(userRepository, never()).findActiveByVerifiedEmail(anyString());
    }

    // ------------------------------------------------------------- blocked add

    @Test
    public void addByUserId_targetBlockedOwner_isUniformUserNotFound() {
        User target = userWithId("+84987776655", "Lan");
        when(userRepository.findByIdAndDeletedAtIsNull(target.getId())).thenReturn(Optional.of(target));
        when(blockRepository.existsByBlocker_IdAndBlocked_Id(ownerId, target.getId())).thenReturn(false);
        when(blockRepository.existsByBlocker_IdAndBlocked_Id(target.getId(), ownerId)).thenReturn(true);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> contactService.addByUserId(ownerId, target.getId()));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(ex.getMessage()).isEqualTo("User not found");
        verify(contactRepository, never()).saveAndFlush(any());
    }

    @Test
    public void addByUserId_ownerBlockedTarget_isBlocked() {
        User target = userWithId("+84987776655", "Lan");
        when(userRepository.findByIdAndDeletedAtIsNull(target.getId())).thenReturn(Optional.of(target));
        when(blockRepository.existsByBlocker_IdAndBlocked_Id(ownerId, target.getId())).thenReturn(true);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> contactService.addByUserId(ownerId, target.getId()));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.BLOCKED);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
        verify(contactRepository, never()).saveAndFlush(any());
    }

    @Test
    public void addByPhone_targetBlockedOwner_looksLikeUnknownPhone() {
        User target = userWithId("+84987776655", "Lan");
        when(phoneService.toE164("0987776655")).thenReturn("+84987776655");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84987776655")).thenReturn(Optional.of(target));
        when(blockRepository.existsByBlocker_IdAndBlocked_Id(ownerId, target.getId())).thenReturn(false);
        when(blockRepository.existsByBlocker_IdAndBlocked_Id(target.getId(), ownerId)).thenReturn(true);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> contactService.addByPhone(ownerId, "0987776655"));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(ex.getMessage()).isEqualTo("No user registered with that phone number");
        verify(contactRepository, never()).saveAndFlush(any());
    }

    @Test
    public void addByPhone_ownerBlockedTarget_isBlocked() {
        User target = userWithId("+84987776655", "Lan");
        when(phoneService.toE164("0987776655")).thenReturn("+84987776655");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84987776655")).thenReturn(Optional.of(target));
        when(blockRepository.existsByBlocker_IdAndBlocked_Id(ownerId, target.getId())).thenReturn(true);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> contactService.addByPhone(ownerId, "0987776655"));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.BLOCKED);
        verify(contactRepository, never()).saveAndFlush(any());
    }

    @Test
    public void addByEmail_targetBlockedOwner_looksLikeUnknownEmail() {
        User target = userWithId("+84987776655", "Lan");
        target.changeEmail("friend@example.com");
        when(userRepository.findActiveByVerifiedEmail("friend@example.com")).thenReturn(Optional.of(target));
        when(blockRepository.existsByBlocker_IdAndBlocked_Id(ownerId, target.getId())).thenReturn(false);
        when(blockRepository.existsByBlocker_IdAndBlocked_Id(target.getId(), ownerId)).thenReturn(true);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> contactService.addByEmail(ownerId, "friend@example.com"));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(ex.getMessage()).isEqualTo("No user registered with that email address");
        verify(contactRepository, never()).saveAndFlush(any());
    }

    @Test
    public void addByEmail_ownerBlockedTarget_isBlocked() {
        User target = userWithId("+84987776655", "Lan");
        target.changeEmail("friend@example.com");
        when(userRepository.findActiveByVerifiedEmail("friend@example.com")).thenReturn(Optional.of(target));
        when(blockRepository.existsByBlocker_IdAndBlocked_Id(ownerId, target.getId())).thenReturn(true);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> contactService.addByEmail(ownerId, "friend@example.com"));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.BLOCKED);
        verify(contactRepository, never()).saveAndFlush(any());
    }

    // ----------------------------------------------------------------- list

    @Test
    public void list_delegatesToProjectionQuery() {
        ContactResponse row = new ContactResponse(UUID.randomUUID(), "+8498", "Lan", "L", null, null);
        when(contactRepository.findAllByOwnerId(eq(ownerId), any())).thenReturn(List.of(row));

        assertThat(contactService.list(ownerId)).containsExactly(row);
    }

    @Test
    public void list_usesBoundedPageSize() {
        ArgumentCaptor<org.springframework.data.domain.Pageable> pageable =
                ArgumentCaptor.forClass(org.springframework.data.domain.Pageable.class);
        when(contactRepository.findAllByOwnerId(eq(ownerId), pageable.capture())).thenReturn(List.of());

        contactService.list(ownerId);

        assertThat(pageable.getValue().getPageSize()).isEqualTo(ContactService.LIST_LIMIT);
    }

    @Test
    public void list_blockEdge_hidesPhoneAndAvatarInBothDirections() {
        UUID hiddenId = UUID.randomUUID();
        UUID visibleId = UUID.randomUUID();
        Instant createdAt = Instant.parse("2026-11-15T10:00:00Z");
        ContactResponse hidden = new ContactResponse(
                hiddenId, "+84987776655", "Lan", "Lan alias", "/api/v1/files/avatars/lan.png", createdAt);
        ContactResponse visible = new ContactResponse(
                visibleId, "+84982223333", "Minh", null, "/api/v1/files/avatars/minh.png", createdAt);
        when(contactRepository.findAllByOwnerId(eq(ownerId), any())).thenReturn(List.of(hidden, visible));
        when(blockRepository.findRelatedIdsEitherDirection(ownerId, List.of(hiddenId, visibleId)))
                .thenReturn(List.of(hiddenId));

        List<ContactResponse> contacts = contactService.list(ownerId);

        assertThat(contacts).hasSize(2);
        assertThat(contacts.get(0).contactUserId()).isEqualTo(hiddenId);
        assertThat(contacts.get(0).phone()).isNull();
        assertThat(contacts.get(0).avatarUrl()).isNull();
        assertThat(contacts.get(0).displayName()).isEqualTo("Lan");
        assertThat(contacts.get(1)).isSameAs(visible);
    }

    // ------------------------------------------------------------ updateAlias

    @Test
    public void updateAlias_setValue_persistsAndReturnsView() {
        User target = userWithId("+84987776655", "Lan");
        Contact contact = Contact.add(owner(), target);
        ContactId id = new ContactId(ownerId, target.getId());
        when(contactRepository.findById(id)).thenReturn(Optional.of(contact));

        ContactResponse response = contactService.updateAlias(ownerId, target.getId(), "  Bạn Lan  ");

        assertThat(response.aliasName()).isEqualTo("Bạn Lan");
        assertThat(response.displayName()).isEqualTo("Lan");
        verify(contactRepository).save(contact);
    }

    @Test
    public void updateAlias_null_clearsAlias() {
        User target = userWithId("+84987776655", "Lan");
        Contact contact = Contact.add(owner(), target);
        contact.changeAlias("old");
        when(contactRepository.findById(new ContactId(ownerId, target.getId())))
                .thenReturn(Optional.of(contact));

        ContactResponse response = contactService.updateAlias(ownerId, target.getId(), null);

        assertThat(response.aliasName()).isNull();
        verify(contactRepository).save(contact);
    }

    @Test
    public void updateAlias_blank_throwsValidationFailed() {
        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> contactService.updateAlias(ownerId, UUID.randomUUID(), "   "));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(contactRepository, never()).findById(any());
    }

    @Test
    public void updateAlias_missingContact_throwsUserNotFound404() {
        UUID targetId = UUID.randomUUID();
        when(contactRepository.findById(new ContactId(ownerId, targetId))).thenReturn(Optional.empty());

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> contactService.updateAlias(ownerId, targetId, "x"));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
    }

    @Test
    public void updateAlias_blockEdge_hidesPhoneAndAvatar() {
        User target = userWithId("+84987776655", "Lan");
        target.changeAvatarUrl("/api/v1/files/avatars/lan.png");
        Contact contact = Contact.add(owner(), target);
        ContactId id = new ContactId(ownerId, target.getId());
        when(contactRepository.findById(id)).thenReturn(Optional.of(contact));
        when(blockRepository.existsBetweenEitherDirection(ownerId, target.getId())).thenReturn(true);

        ContactResponse response = contactService.updateAlias(ownerId, target.getId(), "  Bạn Lan  ");

        assertThat(response.aliasName()).isEqualTo("Bạn Lan");
        assertThat(response.phone()).isNull();
        assertThat(response.avatarUrl()).isNull();
        verify(contactRepository).save(contact);
    }

    // --------------------------------------------------------------- delete

    @Test
    public void delete_existing_removesRow() {
        Contact contact = Contact.add(owner(), userWithId("+84987776655", "Lan"));
        ContactId id = new ContactId(ownerId, contact.getContactUser().getId());
        when(contactRepository.findById(id)).thenReturn(Optional.of(contact));

        contactService.delete(ownerId, contact.getContactUser().getId());

        verify(contactRepository).delete(contact);
    }

    @Test
    public void delete_missing_isSilentNoOp() {
        UUID targetId = UUID.randomUUID();
        when(contactRepository.findById(new ContactId(ownerId, targetId))).thenReturn(Optional.empty());

        // Idempotent contract: no exception, no delete.
        contactService.delete(ownerId, targetId);

        verify(contactRepository, never()).delete((Contact) any());
    }
}
