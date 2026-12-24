package com.nexachat.core.ui.support;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.List;
/**
 * Curated extra reaction emojis offered behind the picker's trailing "more" tile. Every entry is
 * a single-display unicode glyph (a base code point plus an optional U+FE0F variation selector,
 * never ZWJ sequences or skin-tone modifiers) and never repeats one of the six primary reactions
 * in {@link ReactionSet}. Pure data so JVM tests can pin the catalog.
 */
public final class ReactionExtraCatalog {

    private static final List<String> ALL = List.of(
            // Top reactions
            "✨", "🏆", "🧡", "🔥", "💯", "👏",
            // Love
            "🥰", "😍", "🤩", "😘", "🤗", "🥳",
            // Celebrate
            "🎉", "🎊", "🙌", "👌", "🤝", "💪",
            // Hearts and sparkle
            "👑", "💎", "🌟", "⭐", "💛", "💚",
            "💙", "💜", "🖤", "🤍", "🤎", "💖",
            "💗", "💓", "💞", "💕", "💋", "😎",
            // Faces
            "🤔", "🤣", "😁", "😊", "😅", "😉",
            "🤭", "😇", "🤓", "🤠", "🥺", "😭",
            "😤", "😡", "🤯", "😱", "🙈", "🙉",
            // Gestures
            "🙊", "👎", "✌️", "🤞", "🤟", "👊",
            "✊", "👋", "🤙", "☝️", "🌈", "🌸",
            // Nature and treats
            "🌹", "🌻", "🍀", "☕", "🎂", "🎁",
            // Play and celebrations
            "⚽", "🏀", "🎮", "🚀", "☀️", "🌙",
            "⚡", "🎯", "🥇", "🎵");

    private ReactionExtraCatalog() {
    }

    /** Every extra reaction emoji in picker grid order. Immutable. */
    @NonNull
    public static List<String> all() {
        return ALL;
    }

    public static int size() {
        return ALL.size();
    }

    /** True when {@code emoji} is one of the curated extra reactions (primary reactions are not). */
    public static boolean contains(@Nullable String emoji) {
        return emoji != null && ALL.contains(emoji);
    }
}
