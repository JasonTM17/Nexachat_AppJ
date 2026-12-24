package com.nexachat.bot;


import com.nexachat.bot.support.BotCatalog;
import com.nexachat.bot.support.BotCommands;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;

class BotCommandsTest {
    private final BotCommands commands = new BotCommands();
    private final UUID source = UUID.fromString("f779c802-41a2-458b-9c41-1c07b4424a09");
    private final Instant time = Instant.parse("2026-12-22T10:20:30Z");

    @Test void anchoredAndBoundedTokensLeaveOrdinaryMessagesAlone() {
        for (String text : List.of("hello /help", " /help", "/", "/help!", "/" + "a".repeat(33), "/help@")) {
            assertThat(commands.respond(source, time, text, BotCatalog.all())).isEmpty();
        }
        assertThat(commands.respond(source, time, "/help", List.of())).isEmpty();
    }
    @Test void qualifiedEchoPreservesUnicodeAndArgumentWhitespace() {
        var reply = commands.respond(source, time, "/ECHO@HELPER_BOT Xin chào  bạn\n🙂", BotCatalog.all()).orElseThrow();
        assertThat(reply.bot().username()).isEqualTo("helper_bot");
        assertThat(reply.content()).isEqualTo("Helper Bot (@helper_bot)\nXin chào  bạn\n🙂");
    }
    @Test void ambiguityAndUnknownTargetGiveInstalledQualifiedGuidance() {
        assertThat(commands.respond(source, time, "/help", BotCatalog.all()).orElseThrow().content())
                .contains("/help@helper_bot", "/help@dice_bot");
        assertThat(commands.respond(source, time, "/help@unknown_bot", BotCatalog.all()).orElseThrow().content())
                .contains("not installed", "/help@helper_bot");
        assertThat(commands.respond(source, time, "/roll@dice_bot", List.of(BotCatalog.all().getFirst())).orElseThrow().content())
                .contains("not installed").doesNotContain("Rolled");
    }
    @Test void missingEchoAndUnknownCommandsGiveUsage() {
        assertThat(commands.respond(source, time, "/echo", BotCatalog.all()).orElseThrow().content()).contains("/echo@helper_bot <text>");
        assertThat(commands.respond(source, time, "/missing", BotCatalog.all()).orElseThrow().content()).contains("Unknown command", "/help@helper_bot");
    }
    @Test void timeUsesImmutableSourceTime() {
        assertThat(commands.respond(source, time, "/time", BotCatalog.all()).orElseThrow().content()).contains("2026-12-22T10:20:30Z", "UTC");
    }
    @Test void rollIsRepeatableAndSidesAreBounded() {
        var first = commands.respond(source, time, "/roll 100", BotCatalog.all()).orElseThrow();
        assertThat(commands.respond(source, time.plusSeconds(3), "/roll 100", BotCatalog.all()).orElseThrow()).isEqualTo(first);
        assertThat(first.content()).contains("d100");
        assertThat(commands.respond(source, time, "/roll", BotCatalog.all()).orElseThrow().content()).contains("d6");
        for (String arg : List.of("1", "101", "-2", "abc", "9999999999999", "6 6")) {
            assertThat(commands.respond(source, time, "/roll " + arg, BotCatalog.all()).orElseThrow().content()).contains("2–100");
        }
    }
    @Test void replyIsBoundedIncludingBotAttribution() {
        var reply = commands.respond(source, time, "/echo " + "🙂".repeat(4996), BotCatalog.all()).orElseThrow();
        assertThat(reply.content().length()).isLessThanOrEqualTo(10000);
        assertThat(Character.isHighSurrogate(reply.content().charAt(reply.content().length() - 1))).isFalse();
    }
}
