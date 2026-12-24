package com.nexachat.translate.support;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.nexachat.translate.model.TranslationPrompt;
import com.nexachat.translate.repository.TranslationGlossaryRepository;
/**
 * Stable fingerprint of the caller's glossary — part of the cache key so an
 * edited glossary never replays a translation produced under different
 * terms. SHA-256 over the canonical {@code term\u0000replacement} rows joined
 * by {@code \u0001}; the empty glossary hashes to the empty-input digest, a
 * constant.
 */
public final class GlossaryHasher {

    /** SHA-256 of the empty input — the stable "no glossary" fingerprint. */
    public static final String EMPTY_HASH =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    private GlossaryHasher() {
    }

    /** The translation cache stores this scoped key in its existing glossary_hash column. */
    public static String scopedHash(UUID viewerId, Instant joinedAt, TranslationPrompt prompt) {
        return scopedHash(viewerId, joinedAt, 0L, prompt);
    }

    /** Consent-epoch-scoped variant so revoking and re-granting consent misses pre-revoke cache entries. */
    public static String scopedHash(UUID viewerId, Instant joinedAt, long consentEpoch, TranslationPrompt prompt) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            append(digest, "translate-viewer-prompt-v2");
            append(digest, viewerId.toString());
            append(digest, joinedAt.toString());
            append(digest, Long.toString(consentEpoch));
            append(digest, prompt.systemMessage());
            append(digest, prompt.userMessage());
            // The prompt uses anonymous speakers. A text-identical replacement for
            // a revoked source must still make entries from the older source miss.
            for (Map.Entry<UUID, Integer> source : prompt.contextIndexByMessageId().entrySet().stream()
                    .sorted(Map.Entry.comparingByValue()).toList()) {
                append(digest, source.getKey().toString());
                append(digest, source.getValue().toString());
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static void append(MessageDigest digest, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
        digest.update(bytes);
    }

    public static String hash(List<TranslationGlossaryRepository.GlossaryTerm> terms) {
        if (terms == null || terms.isEmpty()) {
            return EMPTY_HASH;
        }
        List<TranslationGlossaryRepository.GlossaryTerm> sorted = terms.stream()
                .sorted(java.util.Comparator.comparing(
                        (TranslationGlossaryRepository.GlossaryTerm t) -> t.term().toLowerCase(java.util.Locale.ROOT))
                        .thenComparing(TranslationGlossaryRepository.GlossaryTerm::term))
                .toList();
        StringBuilder canonical = new StringBuilder();
        for (TranslationGlossaryRepository.GlossaryTerm term : sorted) {
            canonical.append(term.term()).append('\u0000')
                    .append(term.replacement() == null ? "" : term.replacement())
                    .append('\u0001');
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16))
                        .append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
