package com.nexachat.bot;


import com.nexachat.bot.support.BotCatalog;
import com.nexachat.bot.support.BotCommandRouter;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class BotCommandRouterTest {
    private static final UUID SOURCE_ID = UUID.fromString("f779c802-41a2-458b-9c41-1c07b4424a09");
    private static final UUID ACTOR_ID = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final Instant TIME = Instant.parse("2026-12-22T10:20:30Z");

    private final BotCommandRouter router = new BotCommandRouter();
    private final BotCatalog.Bot helper = BotCatalog.all().get(0);
    private final BotCatalog.Bot dice = BotCatalog.all().get(1);

    private BotCommandRouter.Source source(String text) {
        return new BotCommandRouter.Source(SOURCE_ID, ACTOR_ID, TIME, text, false);
    }

    private BotCommandRouter.Source botSource(String text) {
        return new BotCommandRouter.Source(SOURCE_ID, ACTOR_ID, TIME, text, true);
    }

    private static BotCommandRouter.InstalledBot builtin(BotCatalog.Bot bot) {
        return new BotCommandRouter.InstalledBot(bot.id(), bot.username(), bot.displayName(),
                bot.description(), BotCatalog.KIND_BUILTIN, true, BotCatalog.BUILTIN_METADATA_VERSION,
                bot.commands());
    }

    private static BotCommandRouter.InstalledBot customBuiltin(BotCatalog.Bot bot, String displayName,
                                                               String description,
                                                               BotCatalog.BotCommandDto... commands) {
        return new BotCommandRouter.InstalledBot(bot.id(), bot.username(), displayName, description,
                BotCatalog.KIND_BUILTIN, true, 2L, List.of(commands));
    }

    private static BotCommandRouter.InstalledBot external(String username, String... commands) {
        UUID id = UUID.nameUUIDFromBytes(("nexachat:test-bot:" + username)
                .getBytes(StandardCharsets.UTF_8));
        List<BotCatalog.BotCommandDto> definitions = Arrays.stream(commands)
                .map(command -> new BotCatalog.BotCommandDto(command, "Description " + command,
                        "/" + command + "@" + username))
                .toList();
        return new BotCommandRouter.InstalledBot(id, username, "Bot " + username,
                "External " + username, BotCatalog.KIND_EXTERNAL, true, 1L, definitions);
    }

    @Test
    void qualifiedExternalRoutesEvenWhenAdvertisedCommandsAreEmptyOrUnknown() {
        BotCommandRouter.InstalledBot empty = external("money_bot");
        var result = router.route(source("/PAY@Money_Bot  Xin chào  bạn\n🙂"), List.of(empty));
        assertThat(result).isInstanceOfSatisfying(BotCommandRouter.External.class, external -> {
            assertThat(external.botId()).isEqualTo(empty.id());
            assertThat(external.username()).isEqualTo("money_bot");
            assertThat(external.command()).isEqualTo("pay");
            assertThat(external.arguments()).isEqualTo(" Xin chào  bạn\n🙂");
            assertThat(external.text()).isEqualTo("/PAY@Money_Bot  Xin chào  bạn\n🙂");
        });

        BotCommandRouter.InstalledBot withStart = external("money_bot", "start");
        var unknown = router.route(source("/missing@money_bot"), List.of(withStart));
        assertThat(unknown).isInstanceOfSatisfying(BotCommandRouter.External.class, external -> {
            assertThat(external.command()).isEqualTo("missing");
            assertThat(external.arguments()).isEmpty();
        });

        var qualifiedHelp = router.route(source("/help@money_bot"), List.of(empty));
        assertThat(qualifiedHelp).isInstanceOf(BotCommandRouter.External.class);
        assertThat(router.route(source("/echo@money_bot text"), List.of(builtin(helper), empty)))
                .isInstanceOfSatisfying(BotCommandRouter.External.class,
                        external -> assertThat(external.username()).isEqualTo("money_bot"));
    }

    @Test
    void unqualifiedExternalRequiresSingleMatchAndAmbiguityIsDeterministicSystemNotice() {
        BotCommandRouter.InstalledBot alpha = external("alpha_bot", "pay");
        BotCommandRouter.InstalledBot beta = external("beta_bot", "ping");
        assertThat(router.route(source("/pay 20"), List.of(beta, alpha)))
                .isInstanceOfSatisfying(BotCommandRouter.External.class, external -> {
                    assertThat(external.username()).isEqualTo("alpha_bot");
                    assertThat(external.arguments()).isEqualTo("20");
                });
        assertThat(router.route(source("/ping"), List.of(alpha, beta)))
                .isInstanceOfSatisfying(BotCommandRouter.External.class,
                        external -> assertThat(external.username()).isEqualTo("beta_bot"));

        BotCommandRouter.InstalledBot gamma = external("gamma_bot", "pay");
        var first = router.route(source("/pay 20"), List.of(gamma, beta, alpha));
        var second = router.route(source("/pay 20"), List.of(alpha, beta, gamma));
        assertThat(first).isInstanceOf(BotCommandRouter.Notice.class);
        assertThat(first).isEqualTo(second);
        assertThat(first).isNotInstanceOf(BotCommandRouter.External.class)
                .isNotInstanceOf(BotCommandRouter.Builtin.class);
        BotCommandRouter.Notice notice = (BotCommandRouter.Notice) first;
        assertThat(notice.actorId()).isEqualTo(ACTOR_ID);
        assertThat(notice.sourceMessageId()).isEqualTo(SOURCE_ID);
        assertThat(notice.key()).isNotNull();
        assertThat(notice.content())
                .contains("/pay@alpha_bot", "/pay@gamma_bot")
                .doesNotContain("(@", "Rolled", "Helper Bot");
        assertThat(notice.content().indexOf("/pay@alpha_bot"))
                .isLessThan(notice.content().indexOf("/pay@gamma_bot"));

        UUID otherSource = UUID.randomUUID();
        var other = (BotCommandRouter.Notice) router.route(
                new BotCommandRouter.Source(otherSource, ACTOR_ID, TIME, "/pay 20", false),
                List.of(alpha, gamma));
        assertThat(other.key()).isNotEqualTo(notice.key());
        assertThat(other.actorId()).isEqualTo(ACTOR_ID);
        assertThat(other.sourceMessageId()).isEqualTo(otherSource);
        assertThat(other.content()).isEqualTo(notice.content());
    }

    @Test
    void mixedAmbiguityIsSystemNoticeWhileBuiltinOnlyAmbiguityStaysLegacyGuidance() {
        BotCommandRouter.InstalledBot payHelp = external("pay_bot", "help");
        var mixed = router.route(source("/help"), List.of(builtin(helper), payHelp));
        assertThat(mixed).isInstanceOf(BotCommandRouter.Notice.class);
        BotCommandRouter.Notice notice = (BotCommandRouter.Notice) mixed;
        assertThat(notice.content()).contains("/help@helper_bot", "/help@pay_bot");
        assertThat(notice.content().indexOf("/help@helper_bot"))
                .isLessThan(notice.content().indexOf("/help@pay_bot"));

        // External installed but not advertising the ambiguous command keeps built-in guidance.
        var builtinGuide = router.route(source("/help"),
                List.of(builtin(dice), builtin(helper), external("unrelated_bot", "pay")));
        assertThat(builtinGuide).isInstanceOfSatisfying(BotCommandRouter.Builtin.class, resolved -> {
            assertThat(resolved.reply().bot().username()).isEqualTo("helper_bot");
            assertThat(resolved.reply().content())
                    .contains("/help@helper_bot", "/help@dice_bot")
                    .doesNotContain("pay_bot");
        });

        var pureBuiltin = router.route(source("/help"), List.of(builtin(helper), builtin(dice)));
        assertThat(pureBuiltin).isInstanceOf(BotCommandRouter.Builtin.class);
        assertThat(((BotCommandRouter.Builtin) pureBuiltin).reply().content())
                .contains("/help@helper_bot", "/help@dice_bot");
    }

    @Test
    void builtinHandlersImportsAndCurrentMetadataRemainCompatible() {
        List<BotCommandRouter.InstalledBot> builtins = List.of(builtin(helper), builtin(dice));
        var echo = router.route(botSource("/echo ignored"), builtins);
        assertThat(echo).isInstanceOf(BotCommandRouter.None.class);

        var exactEcho = router.route(source("/ECHO@HELPER_BOT Xin chào  bạn\n🙂"), builtins);
        assertThat(exactEcho).isInstanceOfSatisfying(BotCommandRouter.Builtin.class, resolved -> {
            assertThat(resolved.reply().bot().id()).isEqualTo(helper.id());
            assertThat(resolved.reply().content())
                    .isEqualTo("Helper Bot (@helper_bot)\nXin chào  bạn\n🙂");
        });
        var time = router.route(source("/time"), builtins);
        assertThat(((BotCommandRouter.Builtin) time).reply().content())
                .contains("2026-12-22T10:20:30Z", "UTC");

        var roll = router.route(source("/roll 100"), builtins);
        assertThat(roll).isInstanceOfSatisfying(BotCommandRouter.Builtin.class, resolved -> {
            assertThat(resolved.reply().bot().username()).isEqualTo("dice_bot");
            assertThat(resolved.reply().content()).contains("d100");
        });
        assertThat(router.route(source("/roll 100"), builtins)).isEqualTo(roll);
        assertThat(((BotCommandRouter.Builtin) router.route(source("/roll 101"), builtins))
                .reply().content()).contains("2–100");
        assertThat(((BotCommandRouter.Builtin) router.route(source("/roll"), builtins))
                .reply().content()).contains("d6");
        assertThat(((BotCommandRouter.Builtin) router.route(source("/start"), builtins))
                .reply().content()).contains("/start@helper_bot", "/start@dice_bot");

        var diceHelp = router.route(source("/help@dice_bot"), builtins);
        assertThat(diceHelp).isInstanceOfSatisfying(BotCommandRouter.Builtin.class, resolved -> {
            assertThat(resolved.reply().bot().username()).isEqualTo("dice_bot");
            assertThat(resolved.reply().content()).contains("Dice Bot", "/roll@dice_bot");
        });

        // Current definitions, not the static catalog text, drive help and matching.
        BotCommandRouter.InstalledBot currentHelper = customBuiltin(helper, "Current Helper",
                "Current description",
                new BotCatalog.BotCommandDto("help", "Current help", "/help@helper_bot"));
        var current = router.route(source("/help"), List.of(currentHelper));
        assertThat(current).isInstanceOfSatisfying(BotCommandRouter.Builtin.class, resolved -> {
            assertThat(resolved.reply().content())
                    .contains("Current Helper (@helper_bot)", "Current description",
                            "/help@helper_bot — Current help")
                    .doesNotContain("Meet Helper Bot", "/echo@helper_bot");
        });
        var noEcho = router.route(source("/echo hi"), List.of(currentHelper));
        assertThat(((BotCommandRouter.Builtin) noEcho).reply().content())
                .contains("Unknown command", "/help@helper_bot");
    }

    @Test
    void qualifiedBuiltinGuidanceAndExternalOnlyNoticesStayDeterministic() {
        List<BotCommandRouter.InstalledBot> builtins = List.of(builtin(helper), builtin(dice));
        var unknownBuiltinCommand = router.route(source("/missing@helper_bot"), builtins);
        assertThat(unknownBuiltinCommand).isInstanceOfSatisfying(BotCommandRouter.Builtin.class,
                resolved -> assertThat(resolved.reply().content()).contains("Unknown command"));
        var unknownTarget = router.route(source("/help@unknown_bot"), builtins);
        assertThat(unknownTarget).isInstanceOfSatisfying(BotCommandRouter.Builtin.class,
                resolved -> assertThat(resolved.reply().content())
                        .contains("not installed", "/help@helper_bot"));

        BotCommandRouter.InstalledBot ext = external("ext_bot");
        var externalOnlyUnknownTarget = router.route(source("/help@ghost_bot"), List.of(ext));
        assertThat(externalOnlyUnknownTarget).isInstanceOfSatisfying(BotCommandRouter.Notice.class,
                notice -> {
                    assertThat(notice.actorId()).isEqualTo(ACTOR_ID);
                    assertThat(notice.sourceMessageId()).isEqualTo(SOURCE_ID);
                    assertThat(notice.key()).isNotNull();
                    assertThat(notice.content())
                            .contains("@ghost_bot is not installed", "@ext_bot")
                            .doesNotContain("(@");
                });
        var externalOnlyUnknownCommand = router.route(source("/foo"), List.of(ext));
        assertThat(externalOnlyUnknownCommand).isInstanceOfSatisfying(BotCommandRouter.Notice.class,
                notice -> assertThat(notice.content())
                        .contains("No installed bot supports /foo", "@ext_bot"));
        assertThat(router.route(source("/foo"), List.of(ext)))
                .isEqualTo(externalOnlyUnknownCommand);

        for (String ordinary : List.of("/help", "/help@helper_bot", "hello /help", " /help")) {
            assertThat(router.route(source(ordinary), List.of())).isInstanceOf(BotCommandRouter.None.class);
            assertThat(router.route(source(ordinary), null)).isInstanceOf(BotCommandRouter.None.class);
        }
    }

    @Test
    void parserBoundsUnicodeAndNoRecursionPreventDispatch() {
        BotCommandRouter.InstalledBot ext = external("ext_bot");
        assertThat(router.route(botSource("/pay@ext_bot"), List.of(ext)))
                .isInstanceOf(BotCommandRouter.None.class);

        List<String> ordinary = new ArrayList<>(List.of(
                "hello /pay@ext_bot", " /pay@ext_bot", "/", "/pay@", "/pay@ext_bot!",
                "/" + "a".repeat(33) + "@ext_bot", "/pay@ext-bot",
                "/pay " + "x".repeat(10000)));
        for (String text : ordinary) {
            assertThat(router.route(source(text), List.of(ext)))
                    .as("text length %d: %s", text.length(), text.substring(0, Math.min(20, text.length())))
                    .isInstanceOf(BotCommandRouter.None.class);
        }

        // Maximum command length remains valid and arguments keep exact Unicode/whitespace.
        String maxCommand = "a".repeat(32);
        var max = router.route(source("/" + maxCommand + "@ext_bot  🙂\tXin chào"), List.of(ext));
        assertThat(max).isInstanceOfSatisfying(BotCommandRouter.External.class, external -> {
            assertThat(external.command()).isEqualTo(maxCommand);
            assertThat(external.arguments()).isEqualTo(" 🙂\tXin chào");
        });
    }
}
