package com.nexachat.feature.chat.sticker.model;

import androidx.annotation.NonNull;
import java.util.List;
/**
 * Curated unicode emoji catalog for the in-chat picker: common single-display
 * emojis (a base code point plus an optional U+FE0F variation selector, never
 * ZWJ sequences or skin-tone modifiers) grouped by mood so the grid reads
 * naturally from top to bottom. Pure data so JVM tests can pin the list.
 */
public final class EmojiCatalog {

    /** Glyph shown on the emoji tab at the start of the picker strip. */
    public static final String TAB_GLYPH = "😀";

    /** Grid column bounds: four columns on narrow screens, up to six on phones. */
    public static final int MIN_SPAN_COUNT = 4;
    public static final int MAX_SPAN_COUNT = 6;

    /** Minimum cell width used to pick a column count that keeps 48dp targets. */
    public static final int MIN_CELL_WIDTH_DP = 56;

    private static final List<String> ALL = List.of(
            // Smileys
            "😀", "😃", "😄", "😁", "😆", "😅", "😂", "🤣", "😊", "😇", "🙂", "😉",
            // Faces
            "😍", "🥰", "😘", "😋", "😛", "😜", "🤪", "🤗", "🤭", "🤔", "🤐", "😐",
            // Emotions
            "😏", "😒", "🙄", "😬", "😔", "😪", "😴", "🥳", "🥺", "😢", "😭", "😤",
            // More faces
            "😠", "😡", "😳", "😱", "😨", "😰", "😥", "😓", "🤒", "🤕", "🤢", "😎",
            // Gestures
            "👍", "👎", "👌", "✌️", "🤞", "🤟", "🤘", "👏", "🙌", "🙏", "🤝", "💪",
            // Gestures and hearts
            "👊", "✊", "👉", "👈", "❤️", "🧡", "💛", "💚", "💙", "💜", "🖤", "🤍",
            // Love
            "🤎", "💔", "❣️", "💕", "💞", "💓", "💗", "💖", "💘", "💝", "💋", "💌",
            // Animals
            "🐶", "🐱", "🐭", "🐹", "🐰", "🦊", "🐻", "🐼", "🐨", "🐯", "🦁", "🐮",
            // Animals and nature
            "🐷", "🐸", "🐵", "🙈", "🐔", "🐧", "🐦", "🦆", "🦉", "🦄", "🐝", "🦋",
            // Nature
            "🌸", "🌹", "🌻", "🌼", "🌈", "☀️", "🌙", "⭐", "✨", "⚡", "🔥", "🌊",
            // Food
            "🍎", "🍊", "🍋", "🍌", "🍉", "🍓", "🍒", "🍑", "🍍", "🥝", "🍅", "🥑",
            // Food and drink
            "🥦", "🍔", "🍕", "🍟", "🍜", "🍣", "🍚", "🍦", "🍰", "🎂", "🍫", "🍩",
            // Fun and travel
            "🍪", "☕", "🍺", "⚽", "🏀", "🏆", "🎯", "🎮", "🎉", "🎁", "🚗", "✈️");

    private EmojiCatalog() {
    }

    /** Every picker emoji in grid order. Immutable. */
    @NonNull
    public static List<String> all() {
        return ALL;
    }

    /** Glyph shown on the emoji tab (the first smiley in the catalog). */
    @NonNull
    public static String tabGlyph() {
        return TAB_GLYPH;
    }

    /**
     * Column count for a panel width in dp: roughly one column per 56dp,
     * clamped to 4..6 so every emoji cell keeps at least a 48dp touch target.
     */
    public static int spanCountForWidthDp(int widthDp) {
        if (widthDp <= 0) {
            return MIN_SPAN_COUNT;
        }
        int spans = widthDp / MIN_CELL_WIDTH_DP;
        return Math.max(MIN_SPAN_COUNT, Math.min(MAX_SPAN_COUNT, spans));
    }
}
