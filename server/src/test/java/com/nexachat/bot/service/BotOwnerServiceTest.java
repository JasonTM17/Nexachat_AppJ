package com.nexachat.bot.service;


import com.nexachat.bot.support.BotCatalog;
import com.nexachat.bot.service.BotOwnerService;
import com.nexachat.bot.service.BotTokenService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.bot.dto.BotOwnerDtos;
import com.nexachat.bot.dto.BotOwnerDtos.CommandsRequest;
import com.nexachat.bot.dto.BotOwnerDtos.CreateBotRequest;
import com.nexachat.bot.dto.BotOwnerDtos.DeliveryDto;
import com.nexachat.bot.dto.BotOwnerDtos.FreshBotCredential;
import com.nexachat.bot.dto.BotOwnerDtos.OwnerBotDto;
import com.nexachat.bot.dto.BotOwnerDtos.OwnerCommandRequest;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;

/**
 * Bounded owner/command/token protocol evidence that does not need a Spring
 * context: validation edges, maximum Unicode command rows, one-time operation
 * replay decisions, opaque token digest formatting and secret-free stable DTOs.
 */
class BotOwnerServiceTest {

    private final BotTokenService tokens = new BotTokenService(mock(JdbcTemplate.class));
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    private static OwnerCommandRequest cmd(String name, String description, String suffix) {
        return new OwnerCommandRequest(name, description, suffix);
    }

    private static ApiException apiFailure(Runnable action) {
        ApiException failure = catchThrowableOfType(ApiException.class, action::run);
        assertThat(failure).isNotNull();
        return failure;
    }

    // ------------------------------------------------------- token/fingerprint

    @Test
    void opaqueTokenHasSelectorFixedDigestAndConstantTimeMatch() {
        UUID botId = UUID.randomUUID();
        BotTokenService.IssuedToken first = tokens.generate(botId);
        BotTokenService.IssuedToken second = tokens.generate(botId);

        assertThat(first.rawToken()).startsWith("nxb_" + botId + ".");
        assertThat(first.rawToken().substring(("nxb_" + botId + ".").length())).hasSize(43);
        assertThat(first.rawToken()).isNotEqualTo(second.rawToken());
        assertThat(first.digest()).hasSize(32);
        assertThat(first.digest()).isNotEqualTo(second.digest());
        assertThat(first.toString()).doesNotContain(first.rawToken());
        assertThat(tokens.digest(first.rawToken())).isEqualTo(first.digest());
        assertThat(tokens.matches(first.digest(), first.rawToken())).isTrue();
        assertThat(tokens.matches(first.digest(), second.rawToken())).isFalse();
        assertThat(tokens.matches(first.digest(), first.rawToken() + "x")).isFalse();
        assertThat(tokens.matches(new byte[31], first.rawToken())).isFalse();
        assertThat(tokens.matches(null, first.rawToken())).isFalse();
        assertThat(tokens.matches(first.digest(), null)).isFalse();
    }

    @Test
    void operationFingerprintIsDeterministicAndSeparatesNullEmptyAndParts() {
        byte[] baseline = tokens.fingerprint("CREATE", "alice_bot", "Alice Bot", null);
        assertThat(baseline).hasSize(32);
        assertThat(tokens.fingerprint("CREATE", "alice_bot", "Alice Bot", null)).isEqualTo(baseline);
        assertThat(tokens.fingerprint("CREATE", "alice_bot", "Alice Bot", "")).isNotEqualTo(baseline);
        assertThat(tokens.fingerprint("ROTATE", "alice_bot", "Alice Bot", null)).isNotEqualTo(baseline);
        assertThat(tokens.fingerprint("CREATE", "alice_bot", "Alice Bot")).isNotEqualTo(baseline);
        assertThat(tokens.fingerprint("CREATE", "a", "bc", null))
                .isNotEqualTo(tokens.fingerprint("CREATE", "ab", "c", null));
    }

    @Test
    void oneTimeReplayReturnsSafeBotIdAndMismatchConflicts() {
        UUID botId = UUID.randomUUID();
        byte[] fingerprint = tokens.fingerprint("CREATE", "alice_bot", "Alice", null);
        var stored = new BotOwnerService.StoredOperation("CREATE", fingerprint, botId, 1);

        assertThatCode(() -> BotOwnerService.checkOperationReplay(null, "CREATE", fingerprint))
                .doesNotThrowAnyException();

        ApiException replay = apiFailure(() ->
                BotOwnerService.checkOperationReplay(stored, "CREATE", fingerprint));
        assertThat(replay.getCode()).isEqualTo(ApiErrorCode.TOKEN_ALREADY_ISSUED);
        assertThat(replay.getDetails()).containsEntry("botId", botId.toString());
        assertThat(replay.getMessage()).doesNotContain("nxb_");

        ApiException changedBody = apiFailure(() -> BotOwnerService.checkOperationReplay(
                stored, "CREATE", tokens.fingerprint("CREATE", "alice_bot", "Other", null)));
        assertThat(changedBody.getCode()).isEqualTo(ApiErrorCode.BOT_IDEMPOTENCY_CONFLICT);

        ApiException changedOperation = apiFailure(() ->
                BotOwnerService.checkOperationReplay(stored, "ROTATE", fingerprint));
        assertThat(changedOperation.getCode()).isEqualTo(ApiErrorCode.BOT_IDEMPOTENCY_CONFLICT);
    }

    // ------------------------------------------------------------ validation

    @Test
    void usernameValidationNormalizesAndEnforcesPrefixLengthAndSuffix() {
        assertThat(BotOwnerService.normalizeUsername("Alice_Bot")).isEqualTo("alice_bot");
        assertThat(BotOwnerService.normalizeUsername("a".repeat(28) + "bot")).hasSize(31);
        assertThat(BotOwnerService.normalizeUsername("a".repeat(29) + "bot")).hasSize(32);
        for (String invalid : new String[]{
                null, "", "abot", "abcde", "a".repeat(30) + "bot", "1alicebot", "_alicebot",
                "alice-bot", "alicebot!", "alice bot", "alice_bot_x", "alice\u0000bot"}) {
            ApiException failure = apiFailure(() -> BotOwnerService.normalizeUsername(invalid));
            assertThat(failure.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
            assertThat(failure.getDetails()).containsEntry("field", "username");
        }
    }

    @Test
    void displayNameAndDescriptionAreBoundedInUnicodeCodepoints() {
        assertThat(BotOwnerService.validateDisplayName("A")).isEqualTo("A");
        assertThat(BotOwnerService.validateDisplayName("😀".repeat(60))).hasSize(120);
        assertThat(apiFailure(() -> BotOwnerService.validateDisplayName(null)).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(apiFailure(() -> BotOwnerService.validateDisplayName("")).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(apiFailure(() -> BotOwnerService.validateDisplayName("😀".repeat(61))).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);

        assertThat(BotOwnerService.validateDescription(null)).isNull();
        assertThat(BotOwnerService.validateDescription("")).isEmpty();
        assertThat(apiFailure(() -> BotOwnerService.validateDisplayName("   ")).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(BotOwnerService.validateDescription("😀".repeat(512))).hasSize(1024);
        assertThat(apiFailure(() -> BotOwnerService.validateDescription("😀".repeat(513))).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(apiFailure(() -> BotOwnerService.validateDescription("bad\u0000value")).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    void commandValidationAcceptsExactlyMax100UnicodeRowsAndRejectsEveryBound() {
        List<OwnerCommandRequest> max = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            max.add(cmd("cmd_" + i, "😀".repeat(256), "🚀".repeat(128)));
        }
        List<BotOwnerService.ValidCommand> validated = BotOwnerService.validateCommands(max);
        assertThat(validated).hasSize(100);
        assertThat(validated.getFirst().description().codePointCount(0, validated.getFirst().description().length()))
                .isEqualTo(256);
        assertThat(validated.getFirst().usageSuffix().codePointCount(0, validated.getFirst().usageSuffix().length()))
                .isEqualTo(128);

        assertThat(BotOwnerService.validateCommands(List.of()).size()).isZero();

        List<OwnerCommandRequest> tooMany = new ArrayList<>(max);
        tooMany.add(cmd("overflow", "desc", null));
        List<OwnerCommandRequest> duplicate = List.of(cmd("dup", "one", null), cmd("dup", "two", null));
        List<OwnerCommandRequest> badName = List.of(cmd("Upper", "desc", null));
        List<OwnerCommandRequest> longName = List.of(cmd("a".repeat(33), "desc", null));
        List<OwnerCommandRequest> longDesc = List.of(cmd("cmd", "😀".repeat(257), null));
        List<OwnerCommandRequest> longSuffix = List.of(cmd("cmd", "desc", "🚀".repeat(129)));
        List<OwnerCommandRequest> blankDesc = List.of(cmd("cmd", "", null));
        List<OwnerCommandRequest> whitespaceDesc = List.of(cmd("cmd", "   \t ", null));

        for (List<OwnerCommandRequest> invalid : List.of(
                tooMany, duplicate, badName, longName, longDesc, longSuffix, blankDesc, whitespaceDesc)) {
            ApiException failure = apiFailure(() -> BotOwnerService.validateCommands(invalid));
            assertThat(failure.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
            assertThat(failure.getDetails()).containsEntry("field", "commands");
        }
        assertThat(apiFailure(() -> BotOwnerService.validateCommands(null)).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(BotOwnerService.validateCommands(List.of(cmd("echo", "desc", null)))
                .getFirst().usageSuffix()).isEmpty();
    }

    // ------------------------------------------------------- strict JSON/bounds

    @Test
    void strictJsonRejectsUnknownDuplicateTrailingAndDeepPayloads() throws Exception {
        byte[] valid = "{\"commands\":[]}".getBytes(StandardCharsets.UTF_8);
        assertThat(BotOwnerDtos.parseStrict(valid, CommandsRequest.class).commands()).isEmpty();

        assertThat(apiFailure(() -> BotOwnerDtos.parseStrict(
                "{\"commands\":[],\"extra\":1}".getBytes(StandardCharsets.UTF_8), CommandsRequest.class))
                .getCode()).isEqualTo(ApiErrorCode.UNSUPPORTED_FIELD);
        assertThat(apiFailure(() -> BotOwnerDtos.parseStrict(
                "{\"commands\":[],\"commands\":[]}".getBytes(StandardCharsets.UTF_8), CommandsRequest.class))
                .getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(apiFailure(() -> BotOwnerDtos.parseStrict(
                "{\"commands\":[]}{}".getBytes(StandardCharsets.UTF_8), CommandsRequest.class))
                .getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        String deep = "[".repeat(20) + "]".repeat(20);
        assertThat(apiFailure(() -> BotOwnerDtos.parseStrict(
                deep.getBytes(StandardCharsets.UTF_8), JsonNode.class)).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(apiFailure(() -> BotOwnerDtos.parseStrict(
                ("{\"commands\":[{\"description\":\"" + "x".repeat(20_000) + "\"}]}")
                        .getBytes(StandardCharsets.UTF_8), CommandsRequest.class)).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    void rawBodyBudgetCountsEveryByteAndRejectsDeclaredOrActualOverflow() throws Exception {
        byte[] exact = new byte[64 * 1024];
        java.util.Arrays.fill(exact, (byte) ' ');
        MockHttpServletRequest accepted = new MockHttpServletRequest();
        accepted.setContent(exact);
        assertThat(BotOwnerDtos.readBoundedBody(accepted, exact.length)).hasSize(exact.length);

        MockHttpServletRequest over = new MockHttpServletRequest();
        over.setContent(new byte[exact.length + 1]);
        assertThatThrownBy(() -> BotOwnerDtos.readBoundedBody(over, exact.length))
                .isInstanceOf(BotOwnerDtos.BodyTooLargeException.class);

        MockHttpServletRequest declared = new MockHttpServletRequest() {
            @Override
            public long getContentLengthLong() {
                return exact.length + 1L;
            }
        };
        assertThatThrownBy(() -> BotOwnerDtos.readBoundedBody(declared, exact.length))
                .isInstanceOf(BotOwnerDtos.BodyTooLargeException.class);
    }

    // -------------------------------------------------------------- DTO shape

    @Test
    void stableOwnerDtoExposesNoTokenHashOrCiphertext() throws Exception {
        UUID botId = UUID.randomUUID();
        DeliveryDto delivery = new DeliveryDto("POLLING", null, false, 2, 1,
                null, null, null, null, 0);
        OwnerBotDto dto = new OwnerBotDto(botId, "alice_bot", "Alice", null, true,
                List.of(new BotCatalog.BotCommandDto("help", "Help", "/help@alice_bot")),
                2, true, 1, null, delivery);

        JsonNode tree = json.readTree(json.writeValueAsBytes(dto));
        assertThat(tree.has("token")).isFalse();
        assertThat(tree.has("tokenHash")).isFalse();
        assertThat(tree.has("hash")).isFalse();
        assertThat(tree.has("ciphertext")).isFalse();
        assertThat(tree.get("delivery").has("secretToken")).isFalse();
        assertThat(tree.get("delivery").get("secretConfigured").asBoolean()).isFalse();
        assertThat(tree.get("delivery").get("pendingUpdateCount").asLong()).isEqualTo(2);
        assertThat(tree.get("adminDisabled").asBoolean()).isFalse();
        assertThat(tree.get("adminDisabledReason").isNull()).isTrue();

        OwnerBotDto quarantined = new OwnerBotDto(botId, "alice_bot", "Alice", null, false,
                List.of(), 3, true, 1, null, delivery, true, "spam");
        JsonNode quarantinedTree = json.readTree(json.writeValueAsBytes(quarantined));
        assertThat(quarantinedTree.get("adminDisabled").asBoolean()).isTrue();
        assertThat(quarantinedTree.get("adminDisabledReason").asText()).isEqualTo("spam");

        FreshBotCredential fresh = new FreshBotCredential(dto, "nxb_secret", 1);
        assertThat(fresh.toString()).doesNotContain("nxb_secret");
        assertThat(json.readTree(json.writeValueAsBytes(fresh)).get("token").asText())
                .isEqualTo("nxb_secret");
    }

    @Test
    void createRequestRecordsUseExpectedJsonNames() throws Exception {
        CreateBotRequest parsed = BotOwnerDtos.parseStrict(
                "{\"username\":\"alice_bot\",\"displayName\":\"Alice\",\"description\":\"Desc\"}"
                        .getBytes(StandardCharsets.UTF_8), CreateBotRequest.class);
        assertThat(parsed).isEqualTo(new CreateBotRequest("alice_bot", "Alice", "Desc"));
    }
}
