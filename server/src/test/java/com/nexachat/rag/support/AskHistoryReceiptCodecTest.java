package com.nexachat.rag.support;

import com.nexachat.auth.config.JwtProperties;
import com.nexachat.summary.repository.SummaryConsentRepository.ConsentSnapshot;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import com.nexachat.rag.model.AskSpeakerLookup;
import com.nexachat.rag.repository.RagQuestionCache;
public class AskHistoryReceiptCodecTest {
    private static final String FIXTURE_SECRET = "receipt-test-key-material-only-0001";
    private static final UUID USER_ID = new UUID(0, 1);
    private static final UUID CONVERSATION_ID = new UUID(0, 2);
    private static final Instant ADMITTED_FROM = Instant.parse("2025-03-03T07:00:01.123456789Z");
    private static final Instant EXPIRES_AT = Instant.parse("2025-03-03T07:01:01.234567891Z");
    private static final Instant SOURCE_EXPIRES_AT = Instant.parse("2025-03-03T07:02:01.987654321Z");

    private final AskHistoryReceiptCodec codec = codec(FIXTURE_SECRET);

    @Test
    public void roundTripsScopeSpeakersAndNanosecondExpiryWithoutEmbeddingTurnText() {
        var scope = scope(SOURCE_EXPIRES_AT, true);
        var speakers = List.of(speaker(3, "Khánh"), speaker(4, "Linh"));
        String question = "Which unusual code phrase was discussed?";
        String answer = "The example code phrase is morning rain.";

        String token = codec.encode(scope, speakers, EXPIRES_AT, question, answer);

        assertThat(token).matches("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");
        String payload = new String(Base64.getUrlDecoder().decode(token.split("\\.")[0]), StandardCharsets.UTF_8);
        assertThat(payload).doesNotContain(question, answer);
        assertThat(codec.decode(token)).hasValueSatisfying(receipt -> {
            assertThat(receipt.scope()).isEqualTo(scope);
            assertThat(receipt.speakers()).containsExactlyElementsOf(speakers);
            assertThat(receipt.expiresAt()).isEqualTo(EXPIRES_AT);
            assertThat(codec.matches(receipt, question, answer)).isTrue();
        });
    }

    @Test
    public void preservesNullableSourceExpiryEmptySpeakersAndNonConsentingScope() {
        var scope = scope(null, false);
        String token = codec.encode(scope, List.of(), EXPIRES_AT, "Khi nào?", "Ngày mai.");

        assertThat(codec.decode(token)).hasValueSatisfying(receipt -> {
            assertThat(receipt.scope()).isEqualTo(scope);
            assertThat(receipt.scope().context().expiresAt()).isNull();
            assertThat(receipt.speakers()).isEmpty();
            assertThat(receipt.expiresAt()).isEqualTo(EXPIRES_AT);
        });
    }

    @Test
    public void bindsEachStringExactlyAndDoesNotMergeQuestionAndAnswerBoundaries() {
        var scope = scope(null, true);
        String token = codec.encode(scope, List.of(), EXPIRES_AT, "café:", " 🌱");
        var receipt = codec.decode(token).orElseThrow();

        assertThat(codec.matches(receipt, "café:", " 🌱")).isTrue();
        assertThat(codec.matches(receipt, "cafe\u0301:", " 🌱")).isFalse();
        assertThat(codec.matches(receipt, "café", ": 🌱")).isFalse();
        assertThat(codec.matches(receipt, "café:", "🌱")).isFalse();
        assertThat(codec.matches(receipt, "café:", null)).isFalse();
    }

    @Test
    public void rejectsAlteredMalformedAndOversizedEnvelopes() {
        String token = codec.encode(scope(null, true), List.of(), EXPIRES_AT, "When?", "Tomorrow.");
        char changedFirst = token.charAt(0) == 'A' ? 'B' : 'A';
        String[] segments = token.split("\\.");

        assertThat(codec.decode(changedFirst + token.substring(1))).isEmpty();
        assertThat(codec.decode(segments[0] + "." + segments[1].substring(1))).isEmpty();
        assertThat(codec.decode(token + "=")).isEmpty();
        assertThat(codec.decode(token + ".extra")).isEmpty();
        assertThat(codec.decode(" " + token)).isEmpty();
        assertThat(codec.decode("A".repeat(AskHistoryReceiptCodec.MAX_TOKEN_LENGTH + 1))).isEmpty();
        assertThat(codec.decode(null)).isEmpty();
        assertThat(codec("different-receipt-test-key-0002").decode(token)).isEmpty();
    }

    @Test
    public void rejectsOutOfScopeSpeakersAndExpiry() {
        var scope = scope(SOURCE_EXPIRES_AT, true);
        var speaker = speaker(3, "Linh");
        var wrongAdmission = new AskSpeakerLookup.Binding("Nhã", new UUID(0, 4), ADMITTED_FROM.minusNanos(1));

        assertThatIllegalArgumentException().isThrownBy(() -> codec.encode(
                scope, List.of(speaker, speaker), EXPIRES_AT, "Where?", "At the park."));
        assertThatIllegalArgumentException().isThrownBy(() -> codec.encode(
                scope, List.of(wrongAdmission), EXPIRES_AT, "Where?", "At the park."));
        assertThatIllegalArgumentException().isThrownBy(() -> codec.encode(
                scope, List.of(speaker, speaker(4, "Nhã"), speaker(5, "Chi"), speaker(6, "An")),
                EXPIRES_AT, "Where?", "At the park."));
        assertThatIllegalArgumentException().isThrownBy(() -> codec.encode(
                scope, List.of(), SOURCE_EXPIRES_AT.plusNanos(1), "Where?", "At the park."));
        assertThatIllegalArgumentException().isThrownBy(() -> codec.encode(
                scope, List.of(), ADMITTED_FROM.minusNanos(1), "Where?", "At the park."));
    }

    private static AskHistoryReceiptCodec codec(String secret) {
        return new AskHistoryReceiptCodec(new JwtProperties(secret, 900, 14));
    }

    private static AskHistoryReceiptCodec.Scope scope(Instant sourceExpiry, boolean consented) {
        return new AskHistoryReceiptCodec.Scope(USER_ID, CONVERSATION_ID, ADMITTED_FROM,
                new RagQuestionCache.ContextSnapshot(5, sourceExpiry), new ConsentSnapshot(consented, 6));
    }

    private static AskSpeakerLookup.Binding speaker(long id, String name) {
        return new AskSpeakerLookup.Binding(name, new UUID(0, id), ADMITTED_FROM);
    }
}
