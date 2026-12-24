package com.nexachat.feature.bot.model;


import com.nexachat.feature.bot.dto.BotDto;
import com.nexachat.feature.bot.dto.ConversationBotsDto;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Pure composer rules; metadata is server-owned and submission/insertion never sends or enables. */
public final class SlashCommandRules {
    public static final int MAX_SUGGESTIONS = 12;
    public static final int MAX_TEXT_LENGTH = 10_000;
    private static final Pattern NAME = Pattern.compile("[a-zA-Z0-9_]{1,32}");
    private static final Pattern PREFIX = Pattern.compile("[a-zA-Z0-9_]{0,32}");

    private SlashCommandRules() { }

    public record Eligibility(boolean editing, boolean recording, boolean attachment,
                              boolean blocked, boolean encrypted) {
        public boolean isEligible() { return !editing && !recording && !attachment && !blocked && !encrypted; }
    }

    public record Candidate(String command, String username, String description,
                            String botName, String usage, String botId) {
        public String getQualifiedCommand() { return "/" + command + "@" + username; }
        public String getCommand() { return command; }
        public String getUsername() { return username; }
        public String getDescription() { return description; }
        public String getBotName() { return botName; }
        public String getUsage() { return usage; }
        public String getBotId() { return botId; }
    }

    public record Insertion(String text, int caretPosition, int replacementStart,
                            int replacementEnd, int replacementLength) {
        public String getText() { return text; }
        public int getCaretPosition() { return caretPosition; }
        public int getReplacementStart() { return replacementStart; }
        public int getReplacementEnd() { return replacementEnd; }
        public int getReplacementLength() { return replacementLength; }
    }

    /** Query detection is separate from matches so empty results can offer Open Bots. */
    public static boolean isSlashQuery(String text, int caret, Eligibility eligibility) {
        return query(text, caret, eligibility) != null;
    }

    /** Pure local suggestions from complete confirmed installed metadata; never touches network. */
    public static List<Candidate> suggestions(String text, int caret,
                                              ConversationBotsDto state, Eligibility eligibility) {
        Query query = query(text, caret, eligibility);
        if (query == null || state == null || !state.isAvailable()) return List.of();
        List<Candidate> result = new ArrayList<>();
        for (BotDto bot : state.getBots()) {
            if (bot == null || !bot.isInstalled() || !bot.isEnabled()) continue;
            for (BotDto.Command command : bot.getCommands()) {
                Candidate candidate = candidate(bot, command);
                if (candidate != null && candidate.command().startsWith(query.commandPrefix)
                        && (query.targetPrefix == null || candidate.username().startsWith(query.targetPrefix))) {
                    result.add(candidate);
                    if (result.size() == MAX_SUGGESTIONS) return List.copyOf(result);
                }
            }
        }
        return List.copyOf(result);
    }

    /** Also used by command help; the UI separately checks installation and availability. */
    @Nullable
    public static Candidate candidate(BotDto bot, BotDto.Command command) {
        if (bot == null || command == null || !name(bot.getUsername()) || !name(command.getCommand())
                || bot.getId() == null || bot.getDisplayName() == null || command.getDescription() == null
                || command.getUsage() == null) return null;
        return new Candidate(command.getCommand().toLowerCase(Locale.ROOT),
                bot.getUsername().toLowerCase(Locale.ROOT), command.getDescription(),
                bot.getDisplayName(), command.getUsage(), bot.getId());
    }

    /**
     * Revalidates selection against the latest confirmed metadata: same UUID, installed,
     * enabled, available conversation and the command still exists on the current profile.
     */
    @Nullable
    public static Candidate currentCandidate(ConversationBotsDto state, @Nullable String botId,
                                             @Nullable String username, @Nullable String command) {
        if (state == null || !state.isAvailable() || botId == null || username == null || command == null) {
            return null;
        }
        BotDto bot = state.findBotById(botId);
        if (bot == null || !bot.isInstalled() || !bot.isEnabled()
                || bot.getUsername() == null || !bot.getUsername().equalsIgnoreCase(username)) return null;
        String wanted = command.toLowerCase(Locale.ROOT);
        for (BotDto.Command definition : bot.getCommands()) {
            if (definition != null && definition.getCommand() != null
                    && definition.getCommand().equalsIgnoreCase(wanted)) {
                return candidate(bot, definition);
            }
        }
        return null;
    }

    @Nullable
    public static Candidate revalidate(ConversationBotsDto state, @Nullable Candidate selected) {
        if (selected == null) return null;
        return currentCandidate(state, selected.getBotId(), selected.getUsername(), selected.getCommand());
    }

    /** Revalidates selection and inserts latest metadata while preserving arguments/mentions. */
    @Nullable
    public static Insertion insertIfCurrent(String text, @Nullable Candidate selected,
                                             @Nullable ConversationBotsDto state,
                                             @Nullable Eligibility eligibility) {
        if (selected == null || eligibility == null || !eligibility.isEligible()) return null;
        Candidate current = revalidate(state, selected);
        return current == null ? null : insert(text, current);
    }

    @Nullable
    public static Insertion insertIfCurrent(String text, @Nullable Candidate selected,
                                             @Nullable ConversationBotsDto state) {
        return insertIfCurrent(text, selected, state,
                new Eligibility(false, false, false, false, false));
    }

    /** Replaces a leading command token or prefixes ordinary help text, preserving arguments. */
    @Nullable
    public static Insertion insert(String text, Candidate candidate) {
        if (candidate == null || !name(candidate.command()) || !name(candidate.username())) return null;
        String before = text == null ? "" : text;
        if (before.length() > MAX_TEXT_LENGTH) return null;
        int end = 0;
        if (before.startsWith("/")) {
            end = tokenEnd(before);
            // Replace one existing separator with the command's single trailing space.
            // Any additional whitespace and all argument/mention text remain untouched.
            if (end < before.length()) end++;
        }
        String replacement = candidate.getQualifiedCommand() + " ";
        String after = replacement + before.substring(end);
        if (after.length() > MAX_TEXT_LENGTH) return null;
        return new Insertion(after, replacement.length(), 0, end, replacement.length());
    }

    @Nullable
    private static Query query(String text, int caret, Eligibility eligibility) {
        if (eligibility == null || !eligibility.isEligible() || text == null || !text.startsWith("/")
                || text.length() > MAX_TEXT_LENGTH || caret < 1 || caret > text.length()) return null;
        int end = tokenEnd(text);
        if (caret > end) return null;
        String token = text.substring(1, end);
        int at = token.indexOf('@');
        if (at >= 0) {
            if (at == 0 || token.indexOf('@', at + 1) >= 0 || !name(token.substring(0, at))
                    || !PREFIX.matcher(token.substring(at + 1)).matches()) return null;
        } else if (!PREFIX.matcher(token).matches()) return null;
        String typed = text.substring(1, caret).toLowerCase(Locale.ROOT);
        int typedAt = typed.indexOf('@');
        return typedAt < 0 ? new Query(typed, null)
                : new Query(typed.substring(0, typedAt), typed.substring(typedAt + 1));
    }

    private static int tokenEnd(String text) {
        int end = 0;
        while (end < text.length() && !Character.isWhitespace(text.charAt(end))) end++;
        return end;
    }
    private static boolean name(String text) { return text != null && NAME.matcher(text).matches(); }
    private record Query(String commandPrefix, String targetPrefix) { }
}
