package com.nexachat.feature.ask.model;

import androidx.annotation.DrawableRes;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import com.nexachat.R;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
/** Editable question templates shown before the first ask in a sheet session. */
public final class AskSuggestions {
    public static final int MAX_DRAFT_CHARS = 500;
    public static final int MAX_CONVERSATION_NAME_CHARS = 60;
    static final int GRID_COLUMNS = 2;
    static final int GRID_MIN_CARD_WIDTH_DP = 148;
    public static final int GRID_COLUMN_GAP_DP = 8;
    static final float GRID_TWO_COLUMN_MAX_FONT_SCALE = 1.5f;

    public static final List<Suggestion> STARTERS = List.of(
            new Suggestion(R.string.ask_starter_timing, R.string.ask_suggestion_timing,
                    R.string.ask_topic_timing, R.drawable.ic_ask_time),
            new Suggestion(R.string.ask_starter_place, R.string.ask_suggestion_place,
                    R.string.ask_topic_place, R.drawable.ic_location),
            new Suggestion(R.string.ask_starter_people, R.string.ask_suggestion_people,
                    R.string.ask_topic_people, R.drawable.ic_person_outline),
            new Suggestion(R.string.ask_starter_deadline, R.string.ask_suggestion_deadline,
                    R.string.ask_topic_deadline, R.drawable.ic_hourglass_top));

    public static final List<Suggestion> PERSONAL_STARTERS = List.of(
            new Suggestion(R.string.ask_starter_recent, R.string.ask_suggestion_recent,
                    R.string.ask_topic_recent, R.drawable.ic_person_outline),
            new Suggestion(R.string.ask_starter_media, R.string.ask_suggestion_media,
                    R.string.ask_topic_media, R.drawable.ic_image),
            new Suggestion(R.string.ask_starter_personal_plan, R.string.ask_suggestion_personal_plan,
                    R.string.ask_topic_personal_plan, R.drawable.ic_ask_time),
            new Suggestion(R.string.ask_starter_reminder, R.string.ask_suggestion_reminder,
                    R.string.ask_topic_reminder, R.drawable.ic_hourglass_top));

    public static final Suggestion PEER_RECENT = new Suggestion(
            R.string.ask_starter_recent, R.string.ask_suggestion_recent_peer,
            R.string.ask_topic_recent, R.drawable.ic_person_outline, true);

    public static List<Suggestion> forConversation(boolean group) {
        return forConversation(group, null);
    }

    public static List<Suggestion> forConversation(boolean group, @Nullable String conversationName) {
        if (group) {
            return STARTERS;
        }
        String name = normalizeConversationName(conversationName);
        if (name.isEmpty()) {
            return PERSONAL_STARTERS;
        }
        List<Suggestion> personalized = new ArrayList<>(PERSONAL_STARTERS);
        personalized.set(0, PEER_RECENT);
        return Collections.unmodifiableList(personalized);
    }

    /** Collapses whitespace and caps a peer/chat name used inside a starter question. */
    public static String normalizeConversationName(@Nullable String raw) {
        if (raw == null) {
            return "";
        }
        String collapsed = raw.replaceAll("[\\s\\u00A0\\p{Cntrl}]+", " ").trim();
        if (collapsed.length() > MAX_CONVERSATION_NAME_CHARS) {
            int cut = MAX_CONVERSATION_NAME_CHARS;
            if (Character.isHighSurrogate(collapsed.charAt(cut - 1))) {
                cut--;
            }
            collapsed = collapsed.substring(0, cut).trim();
        }
        return collapsed;
    }

    /**
     * Column count for the starter cards: two when every card keeps at least
     * {@link #GRID_MIN_CARD_WIDTH_DP}dp and font scaling stays below 150%; otherwise one
     * column so example questions wrap in readable lines instead of squeezing or
     * overflowing at 200% font or narrow/split-screen widths.
     */
    public static int gridColumns(int contentWidthDp, float fontScale) {
        int minimumTwoColumnWidth = GRID_MIN_CARD_WIDTH_DP * GRID_COLUMNS + GRID_COLUMN_GAP_DP;
        return contentWidthDp >= minimumTwoColumnWidth && fontScale < GRID_TWO_COLUMN_MAX_FONT_SCALE
                ? GRID_COLUMNS : 1;
    }

    /** Bounds text filled into the editable composer so chips never bypass the 500-char limit. */
    public static String clampDraft(@Nullable String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.length() <= MAX_DRAFT_CHARS) {
            return trimmed;
        }
        int cut = MAX_DRAFT_CHARS;
        if (Character.isHighSurrogate(trimmed.charAt(cut - 1))) {
            cut--;
        }
        return trimmed.substring(0, cut).trim();
    }

    public record Suggestion(@StringRes int label, @StringRes int question, @StringRes int topic,
                      @DrawableRes int icon, boolean usesConversationName) {
        public Suggestion(@StringRes int label, @StringRes int question, @StringRes int topic,
                   @DrawableRes int icon) {
            this(label, question, topic, icon, false);
        }
    }

    private AskSuggestions() {
    }
}
