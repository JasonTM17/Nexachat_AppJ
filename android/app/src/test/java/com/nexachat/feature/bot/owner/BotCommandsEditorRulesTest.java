package com.nexachat.feature.bot.owner;


import com.nexachat.feature.bot.owner.model.BotCommandsEditorRules;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.nexachat.feature.bot.owner.model.BotCommandsEditorRules.FieldError;
import com.nexachat.feature.bot.owner.model.BotCommandsEditorRules.Result;
import com.nexachat.feature.bot.owner.model.BotCommandsEditorRules.Row;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandsRequest;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.Test;

public final class BotCommandsEditorRulesTest {
    @Test public void emptyListIsValidAndSerializesEmptyCommands() {
        Result result = BotCommandsEditorRules.validate(List.of());
        assertTrue(result.isValid());
        assertTrue(result.getErrors().isEmpty());
        assertNotNull(result.getRequest());
        assertTrue(result.getRequest().getCommands().isEmpty());
        String json = BotCommandsEditorRules.toJson(result.getRequest());
        assertNotNull(json);
        assertEquals("{\"commands\":[]}", json);
        assertEquals(json.getBytes(StandardCharsets.UTF_8).length, result.getSerializedBytes());
        assertTrue(BotCommandsEditorRules.validate(null).getErrors().stream()
                .anyMatch(e -> "commands".equals(e.field()) && "required".equals(e.code())));
    }

    @Test public void accepts100MaxSupplementaryCommandsMatchingSerializedUtf8() {
        String emoji256 = repeatCodePoint(0x1F600, 256);
        String emoji128 = repeatCodePoint(0x1F600, 128);
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            rows.add(new Row(String.format(Locale.ROOT, "c%02d", i), emoji256, emoji128));
        }
        Result result = BotCommandsEditorRules.validate(rows);
        assertTrue(result.getErrors().toString(), result.isValid());
        CommandsRequest request = result.getRequest();
        assertNotNull(request);
        assertEquals(100, request.getCommands().size());
        String json = BotCommandsEditorRules.toJson(request);
        assertNotNull(json);
        int utf8 = json.getBytes(StandardCharsets.UTF_8).length;
        assertEquals(utf8, result.getSerializedBytes());
        assertTrue("max 100 literal Unicode commands must fit 512 KiB",
                utf8 <= 512 * 1024);
        assertTrue("max 100 max-Unicode commands exceed 64 KiB", utf8 > 64 * 1024);
        assertTrue(json.contains(emoji256));
        assertEquals(100, countOccurrences(json, "\"command\":\"c"));
    }

    @Test public void accepts100FullyEscapedCommandsAndCountsEscapingBytes() {
        // Every codepoint is a JSON-escaped control/quote/backslash character so the
        // serialized body measures escaping rather than literal UTF-8 length.
        String escapedDescription = repeat("\"\\\n\t", 64);
        String escapedSuffix = repeat("\"\u0001", 64);
        assertEquals(256, escapedDescription.codePointCount(0, escapedDescription.length()));
        assertEquals(128, escapedSuffix.codePointCount(0, escapedSuffix.length()));
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            rows.add(new Row(String.format(Locale.ROOT, "e%02d", i),
                    escapedDescription, escapedSuffix));
        }
        Result result = BotCommandsEditorRules.validate(rows);
        assertTrue(result.getErrors().toString(), result.isValid());
        String json = BotCommandsEditorRules.toJson(result.getRequest());
        assertNotNull(json);
        int utf8 = json.getBytes(StandardCharsets.UTF_8).length;
        assertEquals(utf8, result.getSerializedBytes());
        assertTrue(json.contains("\\\""));
        assertTrue(json.contains("\\\\"));
        assertTrue(json.contains("\\n"));
        assertTrue(json.contains("\\t"));
        assertTrue(json.contains("\\u0001"));
        assertFalse("JSON body must not contain raw newlines", json.contains("\n"));
        assertTrue("escaped body exceeds 64 KiB", utf8 > 64 * 1024);
        assertTrue("escaped body fits 512 KiB", utf8 <= 512 * 1024);
    }

    @Test public void oversizedSerializedBodyIsDetectedAndInvalidFieldsRejectAtomically() {
        List<CommandRequest> oversized = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            oversized.add(new CommandRequest(String.format(Locale.ROOT, "o%02d", i),
                    "d".repeat(256), "b".repeat(6000)));
        }
        CommandsRequest request = new CommandsRequest(oversized);
        int bytes = BotCommandsEditorRules.serializedBytes(request);
        assertTrue("oversized request must exceed 512 KiB", bytes > 512 * 1024);
        assertTrue(BotCommandsEditorRules.exceedsBodyLimit(request));

        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            rows.add(new Row(String.format(Locale.ROOT, "o%02d", i),
                    "d".repeat(256), "b".repeat(6000)));
        }
        Result result = BotCommandsEditorRules.validate(rows);
        assertFalse(result.isValid());
        assertNull("invalid draft must never yield a partial request", result.getRequest());
        assertTrue(result.getErrors().stream().anyMatch(e ->
                "commands[0].usageSuffix".equals(e.field()) && "invalid".equals(e.code())));
        assertTrue(result.getErrors().size() == 100);
    }

    @Test public void rejectsMoreThan100AtomicallyWithCountField() {
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < 101; i++) {
            rows.add(new Row("c" + i, "Description", null));
        }
        Result result = BotCommandsEditorRules.validate(rows);
        assertFalse(result.isValid());
        assertNull(result.getRequest());
        assertTrue(result.getErrors().stream().anyMatch(e ->
                "commands".equals(e.field()) && "count".equals(e.code()) && e.index() == -1));
    }

    @Test public void reportsExactIndexedFieldPathsForNamesDuplicatesAndAtomicity() {
        List<Row> rows = List.of(
                new Row("help", "Help", null),
                new Row("help", "Duplicate", null),
                new Row("/bad", "Slash", null),
                new Row("Bad Name", "Upper Space", null),
                new Row("", "Empty name", null));
        Result result = BotCommandsEditorRules.validate(rows);
        assertFalse(result.isValid());
        assertNull(result.getRequest());
        List<FieldError> errors = result.getErrors();
        assertTrue(errors.contains(new FieldError("commands[0].command", "duplicate", 0))
                || errors.contains(new FieldError("commands[1].command", "duplicate", 1)));
        assertTrue(errors.stream().anyMatch(e ->
                "commands[1].command".equals(e.field()) && "duplicate".equals(e.code())));
        assertTrue(errors.stream().anyMatch(e ->
                "commands[2].command".equals(e.field()) && "invalid".equals(e.code())));
        assertTrue(errors.stream().anyMatch(e ->
                "commands[3].command".equals(e.field()) && "invalid".equals(e.code())));
        assertTrue(errors.stream().anyMatch(e ->
                "commands[4].command".equals(e.field()) && "required".equals(e.code())));
    }

    @Test public void enforcesNameDescriptionAndSuffixCodepointBounds() {
        assertEquals(32, "a".repeat(32).length());
        Result maxValid = BotCommandsEditorRules.validate(List.of(
                new Row("a".repeat(32), repeatCodePoint(0x1F600, 256),
                        repeatCodePoint(0x1F601, 128))));
        assertTrue(maxValid.isValid());

        Result tooLongName = BotCommandsEditorRules.validate(List.of(
                new Row("a".repeat(33), "Description", null)));
        assertFalse(tooLongName.isValid());
        assertTrue(tooLongName.getErrors().stream().anyMatch(e ->
                "commands[0].command".equals(e.field()) && "invalid".equals(e.code())));

        Result emptyDescription = BotCommandsEditorRules.validate(List.of(
                new Row("help", "", null)));
        assertTrue(emptyDescription.getErrors().stream().anyMatch(e ->
                "commands[0].description".equals(e.field()) && "required".equals(e.code())));

        Result tooLongDescription = BotCommandsEditorRules.validate(List.of(
                new Row("help", repeatCodePoint(0x1F600, 257), null)));
        assertTrue(tooLongDescription.getErrors().stream().anyMatch(e ->
                "commands[0].description".equals(e.field()) && "invalid".equals(e.code())));

        Result tooLongSuffix = BotCommandsEditorRules.validate(List.of(
                new Row("help", "Description", repeatCodePoint(0x1F600, 129))));
        assertTrue(tooLongSuffix.getErrors().stream().anyMatch(e ->
                "commands[0].usageSuffix".equals(e.field()) && "invalid".equals(e.code())));

        Result nul = BotCommandsEditorRules.validate(List.of(
                new Row("help", "Bad\u0000Description", "Bad\u0000Suffix")));
        assertTrue(nul.getErrors().stream().anyMatch(e ->
                "commands[0].description".equals(e.field())));
        assertTrue(nul.getErrors().stream().anyMatch(e ->
                "commands[0].usageSuffix".equals(e.field())));
    }

    @Test public void preservesOrderAndConvertsEmptySuffixToNull() {
        List<Row> rows = List.of(
                new Row("third", "Third", " arg"),
                new Row("first", "First", ""),
                new Row("second", "Second", null));
        Result result = BotCommandsEditorRules.validate(rows);
        assertTrue(result.isValid());
        List<CommandRequest> commands = result.getRequest().getCommands();
        assertEquals(List.of("third", "first", "second"),
                List.of(commands.get(0).getCommand(), commands.get(1).getCommand(),
                        commands.get(2).getCommand()));
        assertEquals(" arg", commands.get(0).getUsageSuffix());
        assertNull(commands.get(1).getUsageSuffix());
        assertNull(commands.get(2).getUsageSuffix());
    }

    @Test public void derivesOptionalSuffixFromAuthoritativeUsageString() {
        Row withSuffix = BotCommandsEditorRules.fromCommand("my_test_bot",
                new CommandDto("help", "Help", "/help@my_test_bot [topic]"));
        assertEquals("help", withSuffix.command());
        assertEquals("Help", withSuffix.description());
        assertEquals(" [topic]", withSuffix.usageSuffix());

        Row withoutSuffix = BotCommandsEditorRules.fromCommand("my_test_bot",
                new CommandDto("start", "Start", "/start@my_test_bot"));
        assertNull(withoutSuffix.usageSuffix());

        Row unmatched = BotCommandsEditorRules.fromCommand("my_test_bot",
                new CommandDto("start", "Start", "/other@x y"));
        assertNull(unmatched.usageSuffix());
    }

    private static String repeatCodePoint(int codePoint, int count) {
        String unit = new String(Character.toChars(codePoint));
        return unit.repeat(count);
    }

    private static String repeat(String unit, int count) {
        return unit.repeat(count);
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int at = 0;
        while ((at = text.indexOf(needle, at)) >= 0) {
            count++;
            at += needle.length();
        }
        return count;
    }
}
