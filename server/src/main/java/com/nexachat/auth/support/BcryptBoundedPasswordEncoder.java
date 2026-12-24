package com.nexachat.auth.support;

import org.springframework.security.crypto.password.PasswordEncoder;
/**
 * Guards every {@link PasswordEncoder#matches} call against bcrypt's 72-byte limit.
 * Spring Security 6.5 throws on {@link #encode} for secrets over 72 bytes but still
 * performs a truncating {@code matches} for backward compatibility; this wrapper
 * makes {@code matches} fail closed for this application. Over-long or NUL-containing
 * raw secrets return {@code false} instead of throwing, so authenticated flows
 * (password change, future account deletion) behave like a wrong password.
 * {@link #encode} is delegated unchanged so registration and password policy still
 * reject secrets bcrypt cannot hash.
 *
 * <p>{@link #upgradeEncoding} is delegated to the wrapped encoder as well, because
 * {@link PasswordEncoder}'s default returns {@code false} and would hide weaker
 * hashes from the login rehash check.
 */
public final class BcryptBoundedPasswordEncoder implements PasswordEncoder {

    /** Length of a standard {@code $2a$10$...} bcrypt digest. */
    private static final int BCRYPT_HASH_LENGTH = 60;

    /** Offset of the first payload character after the {@code $2a$NN$} prefix. */
    private static final int BCRYPT_PAYLOAD_OFFSET = 7;

    private final PasswordEncoder delegate;

    public BcryptBoundedPasswordEncoder(PasswordEncoder delegate) {
        this.delegate = delegate;
    }

    @Override
    public String encode(CharSequence rawPassword) {
        return delegate.encode(rawPassword);
    }

    @Override
    public boolean matches(CharSequence rawPassword, String encodedPassword) {
        if (rawPassword == null) {
            return false;
        }
        String raw = rawPassword.toString();
        if (!PasswordPolicy.fitsBcrypt(raw)) {
            return false;
        }
        return delegate.matches(raw, encodedPassword);
    }

    @Override
    public boolean upgradeEncoding(String encodedPassword) {
        return delegate.upgradeEncoding(encodedPassword);
    }

    /**
     * Returns the work factor embedded in a standard 60-character bcrypt digest
     * ({@code $2a$12$...} → 12), or {@code -1} when the value is null, blank, or
     * not bcrypt-shaped. Used by login rehashing to spot hashes whose cost differs
     * from the current setting: Spring's {@code upgradeEncoding} only reports
     * hashes weaker than the configured strength, not legacy stronger ones.
     */
    public static int bcryptCost(String encodedPassword) {
        if (encodedPassword == null || encodedPassword.length() != BCRYPT_HASH_LENGTH) {
            return -1;
        }
        if (!(encodedPassword.startsWith("$2a$")
                || encodedPassword.startsWith("$2b$")
                || encodedPassword.startsWith("$2y$"))) {
            return -1;
        }
        char tens = encodedPassword.charAt(4);
        char ones = encodedPassword.charAt(5);
        if (tens < '0' || tens > '9' || ones < '0' || ones > '9' || encodedPassword.charAt(6) != '$') {
            return -1;
        }
        for (int i = BCRYPT_PAYLOAD_OFFSET; i < BCRYPT_HASH_LENGTH; i++) {
            char c = encodedPassword.charAt(i);
            boolean base64 = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '/';
            if (!base64) {
                return -1;
            }
        }
        return (tens - '0') * 10 + (ones - '0');
    }
}
