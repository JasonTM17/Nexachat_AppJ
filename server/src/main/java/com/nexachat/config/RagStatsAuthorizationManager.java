package com.nexachat.config;

import com.nexachat.common.util.PhoneNormalizer;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.stereotype.Component;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import com.nexachat.config.properties.SecurityProperties;
/**
 * Authorizes operator-telemetry endpoints to the phones listed in
 * {@code nexachat.security.admin-phones}.
 *
 * <p>The system has no role column or role claim yet; introducing full RBAC is
 * outside this hardening pass. A configured allow-list of normalized E.164
 * numbers gives operator endpoints a real admin boundary without changing the
 * token contract or the Android client. It is resolved per request from the
 * user row, so removing a phone from the configuration takes effect on the
 * next request rather than at the next login.
 */
@Component
public class RagStatsAuthorizationManager implements AuthorizationManager<RequestAuthorizationContext> {

    private static final Logger log = LoggerFactory.getLogger(RagStatsAuthorizationManager.class);

    private final UserRepository userRepository;
    private final Set<String> adminPhones;
    private final Set<String> adminEmails;

    public RagStatsAuthorizationManager(UserRepository userRepository, SecurityProperties properties) {
        this.userRepository = userRepository;
        this.adminPhones = properties.adminPhones().stream()
                .map(phone -> {
                    try {
                        return PhoneNormalizer.toE164(phone);
                    } catch (IllegalArgumentException e) {
                        throw new IllegalStateException(
                                "nexachat.security.admin-phones must contain valid E.164 numbers", e);
                    }
                })
                .collect(Collectors.toUnmodifiableSet());
        this.adminEmails = properties.adminEmails().stream()
                .map(email -> {
                    try {
                        return com.nexachat.recovery.service.EmailOtpService.normalizeEmail(email);
                    } catch (RuntimeException e) {
                        throw new IllegalStateException(
                                "nexachat.security.admin-emails must contain valid email addresses", e);
                    }
                })
                .collect(Collectors.toUnmodifiableSet());
        if (adminPhones.isEmpty() && adminEmails.isEmpty()) {
            log.warn("No admin phones or emails configured: operator endpoints are denied to every caller");
        }
    }

    @Override
    public AuthorizationDecision authorize(Supplier<? extends Authentication> authentication,
                                       RequestAuthorizationContext context) {
        Authentication auth = authentication.get();
        if (auth == null || !(auth.getPrincipal() instanceof JwtPrincipal principal)) {
            return new AuthorizationDecision(false);
        }
        boolean admin = userRepository.findById(principal.userId())
                .map(user -> {
                    // A configured phone is never OTP-verified at registration. Require
                    // an actual staff role (promoted by AdminRoleBootstrap at startup
                    // for operator-seeded phones, or by verified-email sign-in) so a
                    // newly self-registered account cannot read operator telemetry
                    // merely by claiming a configured number.
                    if (user.getRole() == null || user.getRole() == User.Role.USER) {
                        return false;
                    }
                    return (user.getPhone() != null && adminPhones.contains(user.getPhone()))
                            || (user.hasVerifiedEmail() && adminEmails.contains(user.getEmail()));
                })
                .orElse(false);
        if (!admin) {
            log.warn("Denied an operator endpoint to a non-admin caller");
        }
        return new AuthorizationDecision(admin);
    }
}
