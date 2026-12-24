package com.nexachat.admin.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.exception.WebAuthnException;
import com.nexachat.admin.repository.AdminPasskeyChallengeStore;
import com.nexachat.admin.support.AdminGuard;
import com.nexachat.admin.support.WebAuthnCrypto;
/**
 * Staff passkey (WebAuthn) enrollment, self-service management and passkey
 * step-up verification.
 *
 * <p><b>Ceremonies.</b> Registration ({@code /api/v1/admin/mfa/passkeys/registration/*})
 * issues a short-lived (5 minute) single-use challenge bound to the actor and
 * access-token session, then verifies the browser's {@code fmt="none"}
 * attestation, UP+UV flags, RP ID hash, origin, credential id and ES256/RS256
 * COSE key before storing the credential. Challenges are consumed atomically
 * in their own transaction before verification so failures burn them.
 *
 * <p><b>Step-up.</b> {@code POST /api/v1/admin/step-up/passkey/options|verify}
 * is an alternative fresh-authentication path to the password (+ TOTP) flow:
 * the caller already holds an authenticated short-lived staff JWT and proves
 * possession of an enrolled authenticator with user verification
 * (biometric/PIN). No password is required on this path; it issues the same
 * opaque single-use {@code X-Admin-Step-Up} token bound to actor, purpose and
 * session. The password path is unchanged: TOTP-confirmed staff still need a
 * TOTP/recovery code there, while passkey-only staff may use either path.
 *
 * <p><b>Revocation.</b> Credentials are soft-revoked ({@code revoked_at}) and
 * require the current account password so a stolen session alone cannot remove
 * a factor. A revoked credential owned by the same actor is re-activated by a
 * fresh registration ceremony. Audit rows record only safe metadata (row id,
 * transports, algorithm, AAGUID) — never public key bytes, signatures,
 * challenges or passwords.
 */
@Service
public class AdminPasskeyService {

    static final Duration CHALLENGE_TTL = Duration.ofMinutes(5);
    static final long PASSKEY_BUDGET_CAPACITY = 30;
    static final Duration PASSKEY_BUDGET_PERIOD = Duration.ofMinutes(5);
    static final int MAX_LABEL_LENGTH = 100;
    static final int MAX_LABEL_RAW_LENGTH = 200;

    private static final User.Role[] STAFF_ROLES = {
            User.Role.ADMIN, User.Role.MODERATOR, User.Role.AUDITOR, User.Role.SUPPORT
    };
    private static final Set<String> ALLOWED_TRANSPORTS =
            Set.of("usb", "nfc", "ble", "hybrid", "internal");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String PUBLIC_KEY_TYPE = "public-key";

    private final JdbcTemplate jdbcTemplate;
    private final AdminAuthorityService authority;
    private final AdminAuditService auditService;
    private final AdminStepUpService stepUpService;
    private final AdminPasskeyChallengeStore challengeStore;
    private final PasswordEncoder passwordEncoder;
    private final QuotaStore quotaStore;
    private final AdminProperties adminProperties;
    private final Clock clock;

    @Autowired
    public AdminPasskeyService(JdbcTemplate jdbcTemplate,
                               AdminAuthorityService authority,
                               AdminAuditService auditService,
                               AdminStepUpService stepUpService,
                               AdminPasskeyChallengeStore challengeStore,
                               PasswordEncoder passwordEncoder,
                               QuotaStore quotaStore,
                               AdminProperties adminProperties,
                               ObjectProvider<Clock> clockProvider) {
        this(jdbcTemplate, authority, auditService, stepUpService, challengeStore,
                passwordEncoder, quotaStore, adminProperties,
                clockProvider != null ? clockProvider.getIfAvailable(Clock::systemUTC) : Clock.systemUTC());
    }

    public AdminPasskeyService(JdbcTemplate jdbcTemplate,
                               AdminAuthorityService authority,
                               AdminAuditService auditService,
                               AdminStepUpService stepUpService,
                               AdminPasskeyChallengeStore challengeStore,
                               PasswordEncoder passwordEncoder,
                               QuotaStore quotaStore,
                               AdminProperties adminProperties,
                               Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.authority = authority;
        this.auditService = auditService;
        this.stepUpService = stepUpService;
        this.challengeStore = challengeStore;
        this.passwordEncoder = passwordEncoder;
        this.quotaStore = quotaStore;
        this.adminProperties = adminProperties;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    // ------------------------------------------------------------------ API DTOs

    /** WebAuthn {@code PublicKeyCredentialCreationOptions} for browser {@code navigator.credentials.create}. */
    public record RegistrationOptions(String challenge, RelyingParty rp, UserDescriptor user,
                                      List<PubKeyCredParam> pubKeyCredParams, long timeout,
                                      String attestation,
                                      AuthenticatorSelection authenticatorSelection,
                                      List<CredentialDescriptor> excludeCredentials) {
    }

    public record RelyingParty(String id, String name) {
    }

    public record UserDescriptor(String id, String name, String displayName) {
    }

    public record PubKeyCredParam(String type, int alg) {
    }

    public record AuthenticatorSelection(String residentKey, String userVerification) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CredentialDescriptor(String type, String id, List<String> transports) {
    }

    /** Safe metadata for a staff passkey (never includes the COSE public key). */
    public record PasskeySummary(UUID id, String credentialId, String label, List<String> transports,
                                 Instant createdAt, Instant lastUsedAt, long signCount, UUID aaguid) {
    }

    public record PasskeyList(List<PasskeySummary> items) {
    }

    public record RegistrationVerifyRequest(String label,
                                            @NotNull @Valid RegistrationCredential credential) {
    }

    public record RegistrationCredential(@NotBlank @Size(max = 2048) String id,
                                         @NotBlank @Size(max = 2048) String rawId,
                                         @NotBlank @Size(max = 64) String type,
                                         @NotNull @Valid RegistrationResponse response) {
    }

    public record RegistrationResponse(@NotBlank @Size(max = 12000) String clientDataJSON,
                                       @NotBlank @Size(max = 90000) String attestationObject,
                                       @Size(max = 8) List<@Size(max = 32) String> transports) {
    }

    public record RevokeRequest(@NotBlank @Size(max = 200) String password) {
    }

    public record StepUpOptionsRequest(@NotBlank @Size(max = 40) String purpose) {
    }

    /** WebAuthn {@code PublicKeyCredentialRequestOptions} for step-up assertions. */
    public record StepUpOptions(String challenge, String rpId, long timeout, String userVerification,
                                List<CredentialDescriptor> allowCredentials) {
    }

    public record StepUpVerifyRequest(@NotBlank @Size(max = 40) String purpose,
                                      @NotNull @Valid AssertionCredential credential) {
    }

    public record AssertionCredential(@NotBlank @Size(max = 2048) String id,
                                      @NotBlank @Size(max = 2048) String rawId,
                                      @NotBlank @Size(max = 64) String type,
                                      @NotNull @Valid AssertionResponse response) {
    }

    public record AssertionResponse(@NotBlank @Size(max = 12000) String clientDataJSON,
                                    @NotBlank @Size(max = 12000) String authenticatorData,
                                    @NotBlank @Size(max = 2048) String signature,
                                    @Size(max = 1024) String userHandle) {
    }

    private record ExistingCredential(UUID id, UUID userId, boolean revoked) {
    }

    private record PasskeyRow(UUID id, String credentialId, byte[] publicKeyCose, long signCount) {
    }

    // ---------------------------------------------------------- Registration API

    /**
     * Issues registration options for the current staff actor and stores a
     * single-use REGISTER challenge bound to actor + access-token session.
     */
    @Transactional
    public RegistrationOptions registrationOptions(JwtPrincipal principal, String ip,
                                                   HttpServletRequest request) {
        UUID actorId = requireActor(principal);
        String action = "MFA_PASSKEY_REGISTER";
        User.Role role = lockStaff(actorId, action, ip);
        consumePasskeyBudget(actorId, role, action, ip);
        Instant now = clock.instant();
        String binding = AdminStepUpService.sessionBinding(request, principal);
        String challenge = newChallenge();
        storeChallenge(actorId, AdminPasskeyChallengeStore.PURPOSE_REGISTER, challenge,
                null, binding, now);

        List<UserDescriptor> users = jdbcTemplate.query("""
                SELECT COALESCE(email, phone, CAST(id AS text)) AS account_name,
                       COALESCE(NULLIF(btrim(display_name), ''), email, phone, CAST(id AS text)) AS display_name
                FROM users WHERE id = ?
                """, (rs, rowNum) -> new UserDescriptor(
                WebAuthnCrypto.encodeBase64Url(WebAuthnCrypto.uuidBytes(actorId)),
                rs.getString("account_name"),
                rs.getString("display_name")), actorId);
        if (users.isEmpty()) {
            auditFailure(actorId, role, action, "inactive-actor", ip);
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Actor account is not active");
        }
        AdminProperties.Passkey passkey = adminProperties.passkey();
        return new RegistrationOptions(
                challenge,
                new RelyingParty(adminProperties.effectivePasskeyRpId(), passkey.rpName()),
                users.getFirst(),
                List.of(new PubKeyCredParam(PUBLIC_KEY_TYPE, WebAuthnCrypto.ALG_ES256),
                        new PubKeyCredParam(PUBLIC_KEY_TYPE, WebAuthnCrypto.ALG_RS256)),
                passkey.timeoutMs(),
                "none",
                new AuthenticatorSelection("preferred", "required"),
                loadActiveDescriptors(actorId));
    }

    /**
     * Verifies a registration ceremony, consumes its challenge atomically and
     * stores (or re-activates) the credential with an audit row in the same
     * transaction.
     */
    @Transactional
    public PasskeySummary verifyRegistration(JwtPrincipal principal, RegistrationVerifyRequest body,
                                             String ip, HttpServletRequest request) {
        UUID actorId = requireActor(principal);
        String action = "MFA_PASSKEY_REGISTER";
        User.Role role = lockStaff(actorId, action, ip);
        consumePasskeyBudget(actorId, role, action, ip);
        if (body == null || body.credential() == null || body.credential().response() == null) {
            throw registrationFailure(actorId, role, action, "malformed-request", ip);
        }
        String label;
        try {
            label = normalizeLabel(body.label());
        } catch (IllegalArgumentException invalidLabel) {
            throw registrationFailure(actorId, role, action, invalidLabel.getMessage(), ip);
        }
        RegistrationCredential credential = body.credential();
        RegistrationResponse response = credential.response();
        if (!PUBLIC_KEY_TYPE.equals(credential.type())) {
            throw registrationFailure(actorId, role, action, "invalid-type", ip);
        }
        byte[] credentialId;
        byte[] rawId;
        byte[] clientDataJson;
        byte[] attestationObject;
        try {
            credentialId = WebAuthnCrypto.decodeBase64Url(credential.id(),
                    WebAuthnCrypto.MAX_CREDENTIAL_ID_BYTES);
            rawId = WebAuthnCrypto.decodeBase64Url(credential.rawId(),
                    WebAuthnCrypto.MAX_CREDENTIAL_ID_BYTES);
            if (!MessageDigest.isEqual(credentialId, rawId)) {
                throw new WebAuthnException("credential-id-mismatch");
            }
            clientDataJson = WebAuthnCrypto.decodeBase64Url(response.clientDataJSON(),
                    WebAuthnCrypto.MAX_CLIENT_DATA_BYTES);
            attestationObject = WebAuthnCrypto.decodeBase64Url(response.attestationObject(),
                    WebAuthnCrypto.MAX_ATTESTATION_BYTES);
        } catch (WebAuthnException invalid) {
            throw registrationFailure(actorId, role, action, invalid.reason(), ip);
        }
        List<String> transports = normalizeTransports(response.transports());
        WebAuthnCrypto.ClientData clientData;
        try {
            clientData = WebAuthnCrypto.parseClientData(clientDataJson);
        } catch (WebAuthnException invalid) {
            throw registrationFailure(actorId, role, action, invalid.reason(), ip);
        }
        Instant now = clock.instant();
        String binding = AdminStepUpService.sessionBinding(request, principal);
        Optional<String> storedChallenge = challengeStore.consumeRegistration(
                actorId, clientData.challenge(), binding, now);
        if (storedChallenge.isEmpty()) {
            throw registrationFailure(actorId, role, action, "invalid-challenge", ip);
        }
        WebAuthnCrypto.RegistrationData registration;
        try {
            registration = WebAuthnCrypto.verifyRegistration(clientData, attestationObject,
                    storedChallenge.get(), adminProperties.allowedOrigins(),
                    adminProperties.effectivePasskeyRpId(), credentialId);
        } catch (WebAuthnException invalid) {
            throw registrationFailure(actorId, role, action, invalid.reason(), ip);
        }

        OffsetDateTime stamp = utc(now);
        List<ExistingCredential> existing = jdbcTemplate.query("""
                SELECT id, user_id, revoked_at
                FROM admin_webauthn_credentials
                WHERE credential_id = ?
                FOR UPDATE
                """, (rs, rowNum) -> new ExistingCredential(
                rs.getObject("id", UUID.class),
                rs.getObject("user_id", UUID.class),
                rs.getTimestamp("revoked_at") != null), registration.credentialIdBase64Url());
        UUID rowId;
        boolean reactivated = false;
        if (!existing.isEmpty()) {
            ExistingCredential row = existing.getFirst();
            if (!row.revoked() || !row.userId().equals(actorId)) {
                throw registrationFailure(actorId, role, action, "already-registered", ip,
                        ApiErrorCode.CONFLICT, "This passkey is already registered");
            }
            int updated = jdbcTemplate.update("""
                    UPDATE admin_webauthn_credentials
                    SET public_key_cose = ?, sign_count = ?, transports = ?, aaguid = ?, label = ?,
                        created_at = ?, last_used_at = NULL, revoked_at = NULL, revoked_by = NULL
                    WHERE id = ? AND user_id = ? AND revoked_at IS NOT NULL
                    """, registration.publicKeyCose(), registration.signCount(),
                    joinTransports(transports), registration.aaguid(), label, stamp,
                    row.id(), actorId);
            if (updated != 1) {
                throw registrationFailure(actorId, role, action, "already-registered", ip,
                        ApiErrorCode.CONFLICT, "This passkey is already registered");
            }
            rowId = row.id();
            reactivated = true;
        } else {
            rowId = UUID.randomUUID();
            try {
                jdbcTemplate.update("""
                        INSERT INTO admin_webauthn_credentials
                            (id, user_id, credential_id, public_key_cose, sign_count, transports,
                             aaguid, label, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, rowId, actorId, registration.credentialIdBase64Url(),
                        registration.publicKeyCose(), registration.signCount(),
                        joinTransports(transports), registration.aaguid(), label, stamp);
            } catch (DuplicateKeyException race) {
                throw registrationFailure(actorId, role, action, "already-registered", ip,
                        ApiErrorCode.CONFLICT, "This passkey is already registered");
            }
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("passkeyId", rowId.toString());
        detail.put("transports", transports);
        detail.put("algorithm", registration.algorithm() == WebAuthnCrypto.ALG_ES256 ? "ES256" : "RS256");
        detail.put("reactivated", reactivated);
        if (registration.aaguid() != null) {
            detail.put("aaguid", registration.aaguid().toString());
        }
        auditService.record(actorId, role, "MFA_PASSKEY_REGISTERED", "staff", actorId.toString(),
                null, detail, ip);
        return new PasskeySummary(rowId, registration.credentialIdBase64Url(), label, transports,
                now, null, registration.signCount(), registration.aaguid());
    }

    /** Lists the actor's active passkeys with safe metadata only. */
    @Transactional
    public PasskeyList listPasskeys(JwtPrincipal principal, String ip) {
        UUID actorId = requireActor(principal);
        lockStaff(actorId, "MFA_PASSKEY_LIST", ip);
        List<PasskeySummary> items = jdbcTemplate.query("""
                SELECT id, credential_id, label, transports, created_at, last_used_at,
                       sign_count, aaguid
                FROM admin_webauthn_credentials
                WHERE user_id = ? AND revoked_at IS NULL
                ORDER BY created_at ASC, id ASC
                """, (rs, rowNum) -> new PasskeySummary(
                rs.getObject("id", UUID.class),
                rs.getString("credential_id"),
                rs.getString("label"),
                parseTransports(rs.getString("transports")),
                instant(rs.getTimestamp("created_at")),
                instant(rs.getTimestamp("last_used_at")),
                rs.getLong("sign_count"),
                rs.getObject("aaguid", UUID.class)), actorId);
        return new PasskeyList(items);
    }

    /**
     * Soft-revokes one of the actor's active passkeys. Requires the current
     * password so a stolen session alone cannot strip a factor; unknown or
     * foreign credential ids answer 404.
     */
    @Transactional
    public void revoke(JwtPrincipal principal, UUID passkeyId, String password, String ip) {
        UUID actorId = requireActor(principal);
        String action = "MFA_PASSKEY_REVOKE";
        User.Role role = lockStaff(actorId, action, ip);
        consumePasskeyBudget(actorId, role, action, ip);
        verifyCurrentPassword(actorId, role, action, password, ip);
        Instant now = clock.instant();
        int updated = passkeyId == null ? 0 : jdbcTemplate.update("""
                UPDATE admin_webauthn_credentials
                SET revoked_at = ?, revoked_by = ?
                WHERE id = ? AND user_id = ? AND revoked_at IS NULL
                """, utc(now), actorId, passkeyId, actorId);
        if (updated != 1) {
            throw registrationFailure(actorId, role, action, "not-found", ip,
                    ApiErrorCode.NOT_FOUND, "Passkey not found");
        }
        auditService.record(actorId, role, "MFA_PASSKEY_REVOKED", "staff", actorId.toString(),
                null, Map.of("passkeyId", passkeyId.toString()), ip);
    }

    // ------------------------------------------------------------- Step-up API

    /**
     * Issues passkey assertion options for a step-up purpose. The challenge is
     * bound to actor + purpose + access-token session and expires after five
     * minutes. Staff without an active passkey receive {@code MFA_NOT_ENROLLED}.
     */
    @Transactional
    public StepUpOptions stepUpOptions(JwtPrincipal principal, String purpose, String ip,
                                       HttpServletRequest request) {
        UUID actorId = requireActor(principal);
        String cleanPurpose = AdminStepUpService.normalizePurpose(purpose);
        AdminStepUpService.PreparedStepUp actor = stepUpService.prepareStepUp(principal, cleanPurpose, ip);
        stepUpService.consumeIssueBudget(actor.actorId(), actor.role(), cleanPurpose, ip);
        List<CredentialDescriptor> allowCredentials = loadActiveDescriptors(actorId);
        if (allowCredentials.isEmpty()) {
            stepUpService.auditFailure(actorId, actor.role(), cleanPurpose, "passkey-not-enrolled", ip);
            throw ApiException.of(ApiErrorCode.MFA_NOT_ENROLLED,
                    "No passkey is enrolled for step-up");
        }
        Instant now = clock.instant();
        String binding = AdminStepUpService.sessionBinding(request, principal);
        String challenge = newChallenge();
        storeChallenge(actorId, AdminPasskeyChallengeStore.PURPOSE_STEP_UP, challenge,
                cleanPurpose, binding, now);
        AdminProperties.Passkey passkey = adminProperties.passkey();
        return new StepUpOptions(challenge, adminProperties.effectivePasskeyRpId(),
                passkey.timeoutMs(), "required", allowCredentials);
    }

    /**
     * Verifies a passkey assertion and issues the same single-use step-up token
     * as the password path ({@code method="passkey"}, {@code mfaRequired=true}).
     * The challenge is burned before assertion verification; signature-counter
     * and last-used updates, token insertion and the success audit share one
     * transaction.
     */
    @Transactional
    public AdminStepUpService.StepUpResponse verifyStepUp(JwtPrincipal principal, String purpose,
                                                          AssertionCredential credential, String ip,
                                                          HttpServletRequest request) {
        UUID actorId = requireActor(principal);
        String cleanPurpose = AdminStepUpService.normalizePurpose(purpose);
        AdminStepUpService.PreparedStepUp actor = stepUpService.prepareStepUp(principal, cleanPurpose, ip);
        stepUpService.consumeIssueBudget(actor.actorId(), actor.role(), cleanPurpose, ip);
        if (credential == null || credential.response() == null) {
            throw stepUpFailure(actorId, actor.role(), cleanPurpose, "malformed-request", ip);
        }
        if (!PUBLIC_KEY_TYPE.equals(credential.type())) {
            throw stepUpFailure(actorId, actor.role(), cleanPurpose, "invalid-type", ip);
        }
        byte[] credentialId;
        byte[] rawId;
        byte[] clientDataJson;
        byte[] authenticatorData;
        byte[] signature;
        try {
            credentialId = WebAuthnCrypto.decodeBase64Url(credential.id(),
                    WebAuthnCrypto.MAX_CREDENTIAL_ID_BYTES);
            rawId = WebAuthnCrypto.decodeBase64Url(credential.rawId(),
                    WebAuthnCrypto.MAX_CREDENTIAL_ID_BYTES);
            if (!MessageDigest.isEqual(credentialId, rawId)) {
                throw new WebAuthnException("credential-id-mismatch");
            }
            clientDataJson = WebAuthnCrypto.decodeBase64Url(credential.response().clientDataJSON(),
                    WebAuthnCrypto.MAX_CLIENT_DATA_BYTES);
            authenticatorData = WebAuthnCrypto.decodeBase64Url(credential.response().authenticatorData(),
                    WebAuthnCrypto.MAX_AUTHENTICATOR_DATA_BYTES);
            signature = WebAuthnCrypto.decodeBase64Url(credential.response().signature(),
                    WebAuthnCrypto.MAX_SIGNATURE_BYTES);
        } catch (WebAuthnException invalid) {
            throw stepUpFailure(actorId, actor.role(), cleanPurpose, invalid.reason(), ip);
        }
        String userHandle = credential.response().userHandle();
        if (userHandle != null && !userHandle.isBlank()) {
            try {
                byte[] decodedHandle = WebAuthnCrypto.decodeBase64Url(userHandle, 128);
                if (!MessageDigest.isEqual(decodedHandle, WebAuthnCrypto.uuidBytes(actorId))) {
                    throw new WebAuthnException("invalid-user-handle");
                }
            } catch (WebAuthnException invalid) {
                throw stepUpFailure(actorId, actor.role(), cleanPurpose, invalid.reason(), ip);
            }
        }
        WebAuthnCrypto.ClientData clientData;
        try {
            clientData = WebAuthnCrypto.parseClientData(clientDataJson);
        } catch (WebAuthnException invalid) {
            throw stepUpFailure(actorId, actor.role(), cleanPurpose, invalid.reason(), ip);
        }
        Instant now = clock.instant();
        String binding = AdminStepUpService.sessionBinding(request, principal);
        Optional<String> storedChallenge = challengeStore.consumeStepUp(
                actorId, clientData.challenge(), cleanPurpose, binding, now);
        if (storedChallenge.isEmpty()) {
            throw stepUpFailure(actorId, actor.role(), cleanPurpose, "invalid-challenge", ip);
        }
        PasskeyRow row = loadActiveCredentialForUpdate(actorId,
                WebAuthnCrypto.encodeBase64Url(credentialId));
        if (row == null) {
            throw stepUpFailure(actorId, actor.role(), cleanPurpose, "unknown-credential", ip);
        }
        WebAuthnCrypto.AssertionData assertion;
        try {
            assertion = WebAuthnCrypto.verifyAssertion(clientDataJson, clientData, authenticatorData,
                    signature, credentialId, storedChallenge.get(), adminProperties.allowedOrigins(),
                    adminProperties.effectivePasskeyRpId(), row.publicKeyCose(), row.signCount());
        } catch (WebAuthnException invalid) {
            throw stepUpFailure(actorId, actor.role(), cleanPurpose, invalid.reason(), ip);
        }
        int updated = jdbcTemplate.update("""
                UPDATE admin_webauthn_credentials
                SET sign_count = ?, last_used_at = ?
                WHERE id = ? AND user_id = ? AND revoked_at IS NULL
                """, assertion.signCount(), utc(now), row.id(), actorId);
        if (updated != 1) {
            throw stepUpFailure(actorId, actor.role(), cleanPurpose, "unknown-credential", ip);
        }
        return stepUpService.issueTokenLocked(actor, principal, true,
                AdminStepUpService.METHOD_PASSKEY, ip, request);
    }

    // ----------------------------------------------------------------- Helpers

    static String normalizeLabel(String raw) {
        if (raw == null) {
            return null;
        }
        if (raw.length() > MAX_LABEL_RAW_LENGTH) {
            throw new IllegalArgumentException("label-too-long");
        }
        if (raw.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("label-invalid");
        }
        String stripped = raw.strip();
        if (stripped.isEmpty()) {
            return null;
        }
        if (stripped.length() > MAX_LABEL_LENGTH) {
            throw new IllegalArgumentException("label-too-long");
        }
        return stripped;
    }

    static List<String> normalizeTransports(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String transport : raw) {
            if (transport == null) {
                continue;
            }
            String clean = transport.strip().toLowerCase(Locale.ROOT);
            if (ALLOWED_TRANSPORTS.contains(clean)) {
                normalized.add(clean);
            }
        }
        return List.copyOf(normalized);
    }

    private static List<String> parseTransports(String stored) {
        if (stored == null || stored.isBlank()) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        for (String piece : stored.split(",")) {
            String clean = piece.strip().toLowerCase(Locale.ROOT);
            if (ALLOWED_TRANSPORTS.contains(clean) && !values.contains(clean)) {
                values.add(clean);
            }
        }
        return List.copyOf(values);
    }

    private static String joinTransports(List<String> transports) {
        return transports == null || transports.isEmpty() ? null : String.join(",", transports);
    }

    private UUID requireActor(JwtPrincipal principal) {
        if (principal == null || principal.userId() == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        return principal.userId();
    }

    private User.Role lockStaff(UUID actorId, String failureAction, String ip) {
        try {
            return authority.lockActiveStaff(actorId, STAFF_ROLES);
        } catch (ApiException denied) {
            String outcome = denied.getCode() == ApiErrorCode.NOT_ADMIN ? "not-staff" : "inactive-actor";
            auditFailure(actorId, AdminGuard.role(), failureAction, outcome, ip);
            throw denied;
        }
    }

    private void consumePasskeyBudget(UUID actorId, User.Role role, String action, String ip) {
        RateLimitService.Consumption consumption = quotaStore.tryConsume(
                "admin:passkey:" + actorId, PASSKEY_BUDGET_CAPACITY, PASSKEY_BUDGET_PERIOD);
        if (!consumption.allowed()) {
            auditFailure(actorId, role, action, "rate-limited", ip);
            throw ApiException.of(ApiErrorCode.RATE_LIMITED,
                    "Too many passkey operations — try again later",
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
    }

    private void verifyCurrentPassword(UUID actorId, User.Role role, String action,
                                       String password, String ip) {
        List<String> hashes = jdbcTemplate.query(
                "SELECT password_hash FROM users WHERE id = ?",
                (rs, rowNum) -> rs.getString(1), actorId);
        String hash = hashes.isEmpty() ? null : hashes.getFirst();
        if (hash == null || hash.isBlank()) {
            auditFailure(actorId, role, action, "password-missing", ip);
            throw ApiException.of(ApiErrorCode.PASSWORD_REQUIRED, "This account does not have a password");
        }
        if (password == null || password.isBlank() || !passwordEncoder.matches(password, hash)) {
            auditFailure(actorId, role, action, "invalid-password", ip);
            throw ApiException.of(ApiErrorCode.WRONG_PASSWORD, "Current password is incorrect");
        }
    }

    private ApiException registrationFailure(UUID actorId, User.Role role, String action,
                                             String outcome, String ip) {
        return registrationFailure(actorId, role, action, outcome, ip,
                ApiErrorCode.VALIDATION_FAILED, "Passkey registration could not be verified");
    }

    private ApiException registrationFailure(UUID actorId, User.Role role, String action,
                                             String outcome, String ip, ApiErrorCode code, String message) {
        auditFailure(actorId, role, action, outcome, ip);
        return ApiException.of(code, message);
    }

    private ApiException stepUpFailure(UUID actorId, User.Role role, String purpose,
                                       String reason, String ip) {
        stepUpService.auditFailure(actorId, role, purpose, reason, ip);
        return ApiException.of(ApiErrorCode.MFA_CODE_INVALID, "Passkey verification failed");
    }

    private void auditFailure(UUID actorId, User.Role role, String action, String outcome, String ip) {
        auditService.recordAttempt(actorId, role, action, "staff", actorId.toString(),
                null, Map.of("outcome", outcome), ip);
    }

    private void storeChallenge(UUID actorId, String purpose, String challenge, String stepUpPurpose,
                                String sessionBinding, Instant now) {
        OffsetDateTime stamp = utc(now);
        // Opportunistic per-actor cleanup keeps the table bounded.
        jdbcTemplate.update("""
                DELETE FROM admin_webauthn_challenges
                WHERE user_id = ? AND (expires_at <= ? OR consumed_at IS NOT NULL)
                """, actorId, stamp);
        jdbcTemplate.update("""
                INSERT INTO admin_webauthn_challenges
                    (id, user_id, purpose, challenge, step_up_purpose, session_binding,
                     expires_at, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), actorId, purpose, challenge, stepUpPurpose,
                sessionBinding, utc(now.plus(CHALLENGE_TTL)), stamp);
    }

    private List<CredentialDescriptor> loadActiveDescriptors(UUID actorId) {
        return jdbcTemplate.query("""
                SELECT credential_id, transports
                FROM admin_webauthn_credentials
                WHERE user_id = ? AND revoked_at IS NULL
                ORDER BY created_at ASC, id ASC
                """, (rs, rowNum) -> new CredentialDescriptor(
                PUBLIC_KEY_TYPE,
                rs.getString("credential_id"),
                emptyToNull(parseTransports(rs.getString("transports")))), actorId);
    }

    private PasskeyRow loadActiveCredentialForUpdate(UUID actorId, String credentialId) {
        List<PasskeyRow> rows = jdbcTemplate.query("""
                SELECT id, credential_id, public_key_cose, sign_count
                FROM admin_webauthn_credentials
                WHERE credential_id = ? AND user_id = ? AND revoked_at IS NULL
                FOR UPDATE
                """, (rs, rowNum) -> new PasskeyRow(
                rs.getObject("id", UUID.class),
                rs.getString("credential_id"),
                rs.getBytes("public_key_cose"),
                rs.getLong("sign_count")), credentialId, actorId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private static List<String> emptyToNull(List<String> values) {
        return values == null || values.isEmpty() ? null : values;
    }

    private static String newChallenge() {
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        return WebAuthnCrypto.encodeBase64Url(raw);
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
