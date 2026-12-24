package com.nexachat.contact.service;


import com.nexachat.contact.entity.Contact;
import com.nexachat.contact.entity.ContactId;
import com.nexachat.contact.repository.ContactRepository;
import com.nexachat.activity.dto.ActivityModels;
import com.nexachat.activity.service.ActivityService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.common.error.ConstraintNames;
import com.nexachat.contact.dto.ContactResponse;
import com.nexachat.recovery.service.EmailOtpService;
import com.nexachat.user.support.ActiveUserSupport;
import com.nexachat.user.service.PhoneService;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Contacts CRUD (plan §10.2).
 *
 * <p>Add-by-phone always normalizes first — the stored identity is E.164, so
 * {@code 0987…} and {@code +84987…} resolve to the same user. Add-by-email uses
 * the same normalization and validation as recovery email verification and only
 * matches active users with a verified address ({@code users_verified_email_active_key}).
 * The {@code (owner, contact)} PK is the final arbiter of duplicates (check-then-
 * insert can race), mapped to {@code ALREADY_CONTACT} via
 * {@code saveAndFlush} + {@link DataIntegrityViolationException}, exactly like
 * {@code AuthService.register}'s phone-UNIQUE handling.
 *
 * <p>DELETE is deliberately idempotent and silent: removing a non-contact
 * returns 204 either way — no information about the address book leaks.
 */
@Service
public class ContactService {

    /** Hard cap on GET /contacts rows returned per caller (defense in depth). */
    public static final int LIST_LIMIT = 500;

    private static final String LOOKUP_NOT_FOUND = "No user registered with that phone number";
    private static final String EMAIL_LOOKUP_NOT_FOUND = "No user registered with that email address";
    private static final String USER_ID_LOOKUP_NOT_FOUND = "User not found";

    private static final Logger log = LoggerFactory.getLogger(ContactService.class);

    private final ContactRepository contactRepository;
    private final UserRepository userRepository;
    private final UserBlockRepository blockRepository;
    private final PhoneService phoneService;
    private final ObjectProvider<ActivityService> activityService;

    public ContactService(ContactRepository contactRepository,
                          UserRepository userRepository,
                          PhoneService phoneService,
                          UserBlockRepository blockRepository) {
        this(contactRepository, userRepository, phoneService, blockRepository, null);
    }

    @Autowired
    public ContactService(ContactRepository contactRepository,
                          UserRepository userRepository,
                          PhoneService phoneService,
                          UserBlockRepository blockRepository,
                          ObjectProvider<ActivityService> activityService) {
        this.contactRepository = contactRepository;
        this.userRepository = userRepository;
        this.phoneService = phoneService;
        this.blockRepository = blockRepository;
        this.activityService = activityService;
    }

    @Transactional
    public ContactResponse addByPhone(UUID ownerId, String rawPhone) {
        ActiveUserSupport.requireHumanAccount(userRepository, ownerId);
        final String phone = normalizePhone(rawPhone);
        User target = userRepository.findByPhoneAndDeletedAtIsNull(phone)
                .orElseThrow(ContactService::lookupNotFound);
        return persistNewContact(ownerId, target, phone, ContactService::lookupNotFound);
    }

    @Transactional
    public ContactResponse addByEmail(UUID ownerId, String rawEmail) {
        ActiveUserSupport.requireHumanAccount(userRepository, ownerId);
        final String email = EmailOtpService.normalizeEmail(rawEmail);
        User target = userRepository.findActiveByVerifiedEmail(email)
                .orElseThrow(ContactService::emailLookupNotFound);
        return persistNewContact(ownerId, target, null, ContactService::emailLookupNotFound);
    }

    /**
     * Adds a contact discovered by {@code userId} (search result, QR scan,
     * profile tap). The id must name an active account. Knowing the id does
     * not grant access to the phone. A block in either direction rejects the add (see
     * {@link #persistNewContact}).
     */
    @Transactional
    public ContactResponse addByUserId(UUID ownerId, UUID targetUserId) {
        User target = userRepository.findByIdAndDeletedAtIsNull(targetUserId)
                .orElseThrow(ContactService::userIdLookupNotFound);
        return persistNewContact(ownerId, target, null, ContactService::userIdLookupNotFound);
    }

    @Transactional(readOnly = true)
    public List<ContactResponse> list(UUID ownerId) {
        List<ContactResponse> contacts =
                contactRepository.findAllByOwnerId(ownerId, PageRequest.of(0, LIST_LIMIT));
        // V38/M-01: a block edge hides the phone and avatar in both directions.
        java.util.Set<UUID> hidden = blockRepository == null ? java.util.Set.of()
                : new java.util.HashSet<>(blockRepository.findRelatedIdsEitherDirection(
                        ownerId, contacts.stream().map(ContactResponse::contactUserId).toList()));
        if (hidden.isEmpty()) {
            return contacts;
        }
        return contacts.stream()
                .map(c -> hidden.contains(c.contactUserId())
                        ? new ContactResponse(c.contactUserId(), null, c.displayName(),
                                c.aliasName(), null, c.createdAt())
                        : c)
                .toList();
    }

    /**
     * Sets or clears the alias. {@code null} clears; a present-but-blank value
     * is rejected (same convention as PATCH /users/me).
     */
    @Transactional
    public ContactResponse updateAlias(UUID ownerId, UUID contactUserId, String aliasName) {
        String normalized = null;
        if (aliasName != null) {
            normalized = aliasName.trim();
            if (normalized.isEmpty()) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "aliasName must not be blank");
            }
        }
        ActiveUserSupport.requireHumanAccount(userRepository, ownerId);
        ActiveUserSupport.requireHumanAccount(userRepository, contactUserId);
        Contact contact = contactRepository.findById(new ContactId(ownerId, contactUserId))
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "Contact not found"));
        ActiveUserSupport.assertActiveHuman(contact.getOwner());
        ActiveUserSupport.assertActiveHuman(contact.getContactUser());
        contact.changeAlias(normalized);
        contactRepository.save(contact);
        return contactResponse(ownerId, contact, null);
    }

    /** Idempotent by contract: deleting a non-contact is still 204. */
    @Transactional
    public void delete(UUID ownerId, UUID contactUserId) {
        ActiveUserSupport.requireHumanAccount(userRepository, ownerId);
        ActiveUserSupport.requireHumanAccount(userRepository, contactUserId);
        contactRepository.findById(new ContactId(ownerId, contactUserId))
                .ifPresent(contact -> {
                    ActiveUserSupport.assertActiveHuman(contact.getOwner());
                    ActiveUserSupport.assertActiveHuman(contact.getContactUser());
                    contactRepository.delete(contact);
                });
    }

    /**
     * @param suppliedPhone normalized number from an exact phone lookup, otherwise null
     * @param notFound the path-specific 404 (phone, email or userId wording) used
     *                 when the TARGET has blocked the caller, so the block stays
     *                 indistinguishable from an unknown account on that lookup
     */
    private ContactResponse persistNewContact(UUID ownerId, User target, String suppliedPhone,
                                              Supplier<ApiException> notFound) {
        if (target.getId().equals(ownerId)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Cannot add yourself as a contact");
        }
        ActiveUserSupport.assertActiveHuman(target);

        // V38/M-01: a block edge in either direction closes the add-contact path.
        // A caller-side block mirrors ConversationService.openDirect's typed
        // BLOCKED (it only repeats what the caller already knows); a target-side
        // block answers exactly like an unknown target so blocking stays private.
        if (blockRepository != null) {
            if (blockRepository.existsByBlocker_IdAndBlocked_Id(ownerId, target.getId())) {
                throw ApiException.of(ApiErrorCode.BLOCKED, "You blocked this user");
            }
            if (blockRepository.existsByBlocker_IdAndBlocked_Id(target.getId(), ownerId)) {
                throw notFound.get();
            }
        }

        User owner = userRepository.findById(ownerId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        ActiveUserSupport.assertActiveHuman(owner);
        Contact contact = Contact.add(owner, target);
        try {
            contact = contactRepository.saveAndFlush(contact);
        } catch (DataIntegrityViolationException e) {
            // Only the constraint name is logged; the violation message can
            // embed the offending column values.
            log.info("Contact insert hit unique constraint {}", ConstraintNames.of(e));
            throw ApiException.of(ApiErrorCode.ALREADY_CONTACT, "User is already in contacts");
        }
        log.info("Contact added owner={} contact={}", ownerId, target.getId());
        if (activityService != null) {
            ActivityService activity = activityService.getIfAvailable();
            if (activity != null) {
                activity.record(target.getId(), ownerId,
                        ActivityModels.ActivityKind.CONTACT_ADDED, ownerId, null, null);
            }
        }
        return contactResponse(ownerId, contact, suppliedPhone);
    }

    private ContactResponse contactResponse(UUID ownerId, Contact contact, String suppliedPhone) {
        User target = contact.getContactUser();
        boolean hidden = hiddenByBlock(ownerId, target.getId());
        // The caller already supplied the exact phone on add-by-phone. All
        // other writes must observe the reverse edge, just like list reads.
        String phone = suppliedPhone;
        if (!hidden && phone == null && contactRepository.existsById(new ContactId(target.getId(), ownerId))) {
            phone = target.getPhone();
        }
        return new ContactResponse(
                target.getId(), hidden ? null : phone, target.getDisplayName(),
                contact.getAliasName(), hidden ? null : target.getAvatarUrl(), contact.getCreatedAt());
    }

    /** V38/M-01: a block edge hides both phone and avatar in either direction. */
    private boolean hiddenByBlock(UUID viewerId, UUID targetId) {
        return blockRepository != null
                && blockRepository.existsBetweenEitherDirection(viewerId, targetId);
    }

    private static ApiException lookupNotFound() {
        return ApiException.of(ApiErrorCode.USER_NOT_FOUND, LOOKUP_NOT_FOUND);
    }

    private static ApiException emailLookupNotFound() {
        return ApiException.of(ApiErrorCode.USER_NOT_FOUND, EMAIL_LOOKUP_NOT_FOUND);
    }

    private static ApiException userIdLookupNotFound() {
        return ApiException.of(ApiErrorCode.USER_NOT_FOUND, USER_ID_LOOKUP_NOT_FOUND);
    }

    private String normalizePhone(String rawPhone) {
        try {
            return phoneService.toE164(rawPhone);
        } catch (IllegalArgumentException e) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Phone number is not valid");
        }
    }
}
