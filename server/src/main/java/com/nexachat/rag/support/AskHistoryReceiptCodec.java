package com.nexachat.rag.support;

import com.nexachat.auth.config.JwtProperties;
import com.nexachat.summary.repository.SummaryConsentRepository;
import org.springframework.stereotype.Component;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import com.nexachat.rag.model.AskSpeakerLookup;
import com.nexachat.rag.repository.RagQuestionCache;
/** Signs a history claim. The service rechecks live permissions and expiry before using it. */
@Component
public final class AskHistoryReceiptCodec {
    public static final int MAX_TOKEN_LENGTH = 2048;
    public static final int MAX_SPEAKERS = 3;

    private static final int VERSION = 2;
    private static final int LEGACY_VERSION = 1;
    private static final int MAC_BYTES = 32;
    private static final int MAX_SPEAKER_NAME_LENGTH = 120;
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();
    private static final HexFormat HEX = HexFormat.of();

    private final SecretKeySpec signatureKey;
    private final SecretKeySpec turnKey;

    public AskHistoryReceiptCodec(JwtProperties properties) {
        String configuredSecret = properties.secret();
        if (configuredSecret == null || configuredSecret.isBlank()) {
            throw new IllegalStateException("nexachat.jwt.secret is required for Ask history receipts");
        }
        var rootKey = new SecretKeySpec(configuredSecret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM);
        signatureKey = deriveKey(rootKey, "nexachat.ask.history.signature.v1");
        turnKey = deriveKey(rootKey, "nexachat.ask.history.turn.v1");
    }

    public String encode(Scope scope, List<AskSpeakerLookup.Binding> speakers, Instant expiresAt, String question, String answer) {
        byte[] proof = turnProof(question, answer);
        Receipt receipt = new Receipt(scope, speakers, expiresAt, HEX.formatHex(proof));
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeByte(VERSION);
            writeUuid(out, scope.userId());
            writeUuid(out, scope.conversationId());
            writeInstant(out, scope.admittedFrom());
            out.writeLong(scope.context().revision());
            out.writeLong(scope.context().epoch());
            Instant contextExpiry = scope.context().expiresAt();
            out.writeBoolean(contextExpiry != null);
            if (contextExpiry != null) {
                writeInstant(out, contextExpiry);
            }
            out.writeBoolean(scope.consent().consented());
            out.writeLong(scope.consent().epoch());
            writeInstant(out, receipt.expiresAt());
            out.writeByte(receipt.speakers().size());
            for (AskSpeakerLookup.Binding speaker : receipt.speakers()) {
                out.writeUTF(speaker.name());
                writeUuid(out, speaker.senderId());
            }
            out.write(proof);
        } catch (IOException e) {
            throw new IllegalStateException("Could not encode Ask history receipt", e);
        }
        byte[] payload = bytes.toByteArray();
        return ENCODER.encodeToString(payload) + "." + ENCODER.encodeToString(mac(signatureKey, payload));
    }

    public Optional<Receipt> decode(String token) {
        if (token == null || token.length() > MAX_TOKEN_LENGTH) {
            return Optional.empty();
        }
        int separator = token.indexOf('.');
        if (separator <= 0 || separator != token.lastIndexOf('.') || separator == token.length() - 1) {
            return Optional.empty();
        }
        try {
            byte[] payload = decodeSegment(token.substring(0, separator));
            byte[] signature = decodeSegment(token.substring(separator + 1));
            if (signature.length != MAC_BYTES || !MessageDigest.isEqual(signature, mac(signatureKey, payload))) {
                return Optional.empty();
            }
            return Optional.of(readReceipt(payload));
        } catch (IOException | IllegalArgumentException | DateTimeException e) {
            return Optional.empty();
        }
    }

    public boolean matches(Receipt receipt, String question, String answer) {
        return receipt != null && question != null && answer != null
                && MessageDigest.isEqual(HEX.parseHex(receipt.turnProof()), turnProof(question, answer));
    }

    private static Receipt readReceipt(byte[] payload) throws IOException {
        try (var in = new DataInputStream(new ByteArrayInputStream(payload))) {
            int version = in.readUnsignedByte();
            if (version != VERSION && version != LEGACY_VERSION) {
                throw new IllegalArgumentException("Unsupported Ask history receipt version");
            }
            UUID userId = readUuid(in);
            UUID conversationId = readUuid(in);
            Instant admittedFrom = readInstant(in);
            long revision = in.readLong();
            long epoch = version == VERSION ? in.readLong() : revision;
            Instant contextExpiry = readBoolean(in) ? readInstant(in) : null;
            var consent = new SummaryConsentRepository.ConsentSnapshot(readBoolean(in), in.readLong());
            var scope = new Scope(userId, conversationId, admittedFrom,
                    new RagQuestionCache.ContextSnapshot(revision, contextExpiry, epoch), consent);
            Instant expiresAt = readInstant(in);
            int speakerCount = in.readUnsignedByte();
            if (speakerCount > MAX_SPEAKERS) {
                throw new IllegalArgumentException("Too many speakers in Ask history receipt");
            }
            var speakers = new ArrayList<AskSpeakerLookup.Binding>(speakerCount);
            for (int i = 0; i < speakerCount; i++) {
                speakers.add(new AskSpeakerLookup.Binding(in.readUTF(), readUuid(in), admittedFrom));
            }
            byte[] proof = in.readNBytes(MAC_BYTES);
            if (proof.length != MAC_BYTES || in.read() != -1) {
                throw new IllegalArgumentException("Invalid Ask history receipt size");
            }
            return new Receipt(scope, speakers, expiresAt, HEX.formatHex(proof));
        }
    }

    private byte[] turnProof(String question, String answer) {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            // Length-framed UTF-16 code units preserve exact Java strings without normalization.
            out.writeInt(question.length());
            out.writeChars(question);
            out.writeInt(answer.length());
            out.writeChars(answer);
        } catch (IOException e) {
            throw new IllegalStateException("Could not encode Ask history turn", e);
        }
        return mac(turnKey, bytes.toByteArray());
    }

    private static byte[] decodeSegment(String value) {
        byte[] bytes = DECODER.decode(value);
        if (!value.equals(ENCODER.encodeToString(bytes))) {
            throw new IllegalArgumentException("Invalid Ask history receipt encoding");
        }
        return bytes;
    }

    private static SecretKeySpec deriveKey(SecretKeySpec rootKey, String label) {
        return new SecretKeySpec(mac(rootKey, label.getBytes(StandardCharsets.UTF_8)), HMAC_ALGORITHM);
    }

    private static byte[] mac(SecretKeySpec key, byte[] value) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(key);
            return mac.doFinal(value);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 is unavailable", e);
        }
    }

    private static void writeUuid(DataOutputStream out, UUID id) throws IOException {
        out.writeLong(id.getMostSignificantBits());
        out.writeLong(id.getLeastSignificantBits());
    }

    private static UUID readUuid(DataInputStream in) throws IOException {
        return new UUID(in.readLong(), in.readLong());
    }

    private static void writeInstant(DataOutputStream out, Instant time) throws IOException {
        out.writeLong(time.getEpochSecond());
        out.writeInt(time.getNano());
    }

    private static Instant readInstant(DataInputStream in) throws IOException {
        long seconds = in.readLong();
        int nanos = in.readInt();
        if (nanos < 0 || nanos > 999_999_999) {
            throw new IllegalArgumentException("Invalid timestamp in Ask history receipt");
        }
        return Instant.ofEpochSecond(seconds, nanos);
    }

    private static boolean readBoolean(DataInputStream in) throws IOException {
        return switch (in.readUnsignedByte()) {
            case 0 -> false;
            case 1 -> true;
            default -> throw new IllegalArgumentException("Invalid flag in Ask history receipt");
        };
    }

    public record Scope(UUID userId, UUID conversationId, Instant admittedFrom, RagQuestionCache.ContextSnapshot context,
                 SummaryConsentRepository.ConsentSnapshot consent) {
        public Scope {
            Objects.requireNonNull(userId);
            Objects.requireNonNull(conversationId);
            Objects.requireNonNull(admittedFrom);
            if (context.revision() < 0 || consent.epoch() < 0) {
                throw new IllegalArgumentException("Invalid Ask history scope");
            }
        }
    }

    public record Receipt(Scope scope, List<AskSpeakerLookup.Binding> speakers, Instant expiresAt, String turnProof) {
        public Receipt {
            speakers = List.copyOf(speakers);
            if (speakers.size() > MAX_SPEAKERS || speakers.stream().distinct().count() != speakers.size()) {
                throw new IllegalArgumentException("Invalid Ask history speakers");
            }
            for (AskSpeakerLookup.Binding speaker : speakers) {
                if (speaker.name() == null || speaker.name().isBlank() || speaker.name().length() > MAX_SPEAKER_NAME_LENGTH
                        || speaker.senderId() == null || !scope.admittedFrom().equals(speaker.admittedFrom())) {
                    throw new IllegalArgumentException("Invalid Ask history speaker");
                }
            }
            Instant contextExpiry = scope.context().expiresAt();
            if (expiresAt.isBefore(scope.admittedFrom())
                    || (contextExpiry != null && expiresAt.isAfter(contextExpiry))) {
                throw new IllegalArgumentException("Invalid Ask history receipt expiry");
            }
        }
    }
}
