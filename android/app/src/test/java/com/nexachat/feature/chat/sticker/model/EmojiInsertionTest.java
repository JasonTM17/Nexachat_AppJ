package com.nexachat.feature.chat.sticker.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
/** Pure JVM rules for inserting emojis at the composer caret or selection. */
public final class EmojiInsertionTest {

    @Test
    public void insertsAtStartMiddleAndEnd() {
        EmojiInsertion.Result start = EmojiInsertion.insert("hello", 0, 0, "😀", 10_000);
        assertTrue(start.isChanged());
        assertEquals("😀hello", start.getText());
        assertEquals(0, start.getReplacedStart());
        assertEquals(0, start.getReplacedEnd());
        assertEquals(2, start.getSelectionStart());
        assertEquals(2, start.getSelectionEnd());

        EmojiInsertion.Result middle = EmojiInsertion.insert("hello", 2, 2, "😀", 10_000);
        assertEquals("he😀llo", middle.getText());
        assertEquals(2, middle.getReplacedStart());
        assertEquals(2, middle.getReplacedEnd());
        assertEquals(4, middle.getSelectionStart());

        EmojiInsertion.Result end = EmojiInsertion.insert("hello", 5, 5, "❤️", 10_000);
        assertEquals("hello❤️", end.getText());
        assertEquals(5, end.getReplacedStart());
        assertEquals(5, end.getReplacedEnd());
        assertEquals(7, end.getSelectionStart());
        assertEquals(7, end.getSelectionEnd());
    }

    @Test
    public void replacesTheSelectedRange() {
        EmojiInsertion.Result result = EmojiInsertion.insert("hello world", 6, 11, "😀", 10_000);
        assertTrue(result.isChanged());
        assertEquals("hello 😀", result.getText());
        assertEquals(6, result.getReplacedStart());
        assertEquals(11, result.getReplacedEnd());
        assertEquals(8, result.getSelectionStart());
        assertEquals(8, result.getSelectionEnd());
    }

    @Test
    public void reversedSelectionIsNormalized() {
        EmojiInsertion.Result result = EmojiInsertion.insert("hello", 4, 1, "😀", 10_000);
        assertEquals("h😀o", result.getText());
        assertEquals(1, result.getReplacedStart());
        assertEquals(4, result.getReplacedEnd());
        assertEquals(3, result.getSelectionStart());
    }

    @Test
    public void invalidSelectionFallsBackToTheEnd() {
        EmojiInsertion.Result negative = EmojiInsertion.insert("hello", -1, -1, "😀", 10_000);
        assertEquals("hello😀", negative.getText());
        assertEquals(5, negative.getReplacedStart());
        assertEquals(5, negative.getReplacedEnd());
        assertEquals(7, negative.getSelectionStart());

        EmojiInsertion.Result pastEnd = EmojiInsertion.insert("hello", 99, 120, "😀", 10_000);
        assertEquals("hello😀", pastEnd.getText());
        assertEquals(7, pastEnd.getSelectionStart());

        EmojiInsertion.Result missing = EmojiInsertion.insert("hello", -1, 2, "😀", 10_000);
        assertEquals("hello😀", missing.getText());
        assertEquals(5, missing.getReplacedStart());
        assertEquals(5, missing.getReplacedEnd());
    }

    @Test
    public void nullOrEmptyInputsAreHandled() {
        EmojiInsertion.Result nullText = EmojiInsertion.insert(null, -1, -1, "😀", 10_000);
        assertTrue(nullText.isChanged());
        assertEquals("😀", nullText.getText());
        assertEquals(2, nullText.getSelectionStart());

        EmojiInsertion.Result nullEmoji = EmojiInsertion.insert("hello", 2, 2, null, 10_000);
        assertFalse(nullEmoji.isChanged());
        assertEquals("hello", nullEmoji.getText());
        assertEquals(2, nullEmoji.getSelectionStart());
        assertEquals(2, nullEmoji.getSelectionEnd());

        EmojiInsertion.Result emptyEmoji = EmojiInsertion.insert("hello", 2, 2, "", 10_000);
        assertFalse(emptyEmoji.isChanged());
        assertEquals("hello", emptyEmoji.getText());
    }

    @Test
    public void maxLengthAllowsAnExactFitAndRejectsOverflow() {
        EmojiInsertion.Result exact = EmojiInsertion.insert("abc", 3, 3, "😀", 5);
        assertTrue(exact.isChanged());
        assertEquals("abc😀", exact.getText());
        assertEquals(5, exact.getSelectionStart());

        EmojiInsertion.Result overflow = EmojiInsertion.insert("abcd", 4, 4, "😀", 5);
        assertFalse(overflow.isChanged());
        assertEquals("abcd", overflow.getText());
        assertEquals(4, overflow.getReplacedStart());
        assertEquals(4, overflow.getReplacedEnd());
        assertEquals(4, overflow.getSelectionStart());
        assertEquals(4, overflow.getSelectionEnd());
    }

    @Test
    public void replacingASelectionFreesRoomWithinMaxLength() {
        EmojiInsertion.Result result = EmojiInsertion.insert("abcd", 2, 4, "😀", 4);
        assertTrue(result.isChanged());
        assertEquals("ab😀", result.getText());
        assertEquals(4, result.getSelectionStart());
    }

    @Test
    public void nonPositiveMaxLengthMeansUnlimited() {
        EmojiInsertion.Result result = EmojiInsertion.insert("abc", 3, 3, "😀", 0);
        assertTrue(result.isChanged());
        assertEquals("abc😀", result.getText());
    }

    @Test
    public void neverSplitsSurrogatePairsAtEitherBoundary() {
        String text = "a😀b"; // a=0, high=1, low=2, b=3
        EmojiInsertion.Result startInside = EmojiInsertion.insert(text, 2, 2, "❤️", 100);
        assertTrue(startInside.isChanged());
        assertEquals("a❤️b", startInside.getText());
        assertEquals(1, startInside.getReplacedStart());
        assertEquals(3, startInside.getReplacedEnd());
        assertEquals(3, startInside.getSelectionStart());

        EmojiInsertion.Result endInside = EmojiInsertion.insert(text, 1, 2, "❤️", 100);
        assertEquals("a❤️b", endInside.getText());
        assertEquals(1, endInside.getReplacedStart());
        assertEquals(3, endInside.getReplacedEnd());

        EmojiInsertion.Result startAtLow = EmojiInsertion.insert(text, 2, 3, "❤️", 100);
        assertEquals("a❤️b", startAtLow.getText());
        assertEquals(1, startAtLow.getReplacedStart());
        assertEquals(3, startAtLow.getReplacedEnd());
    }

    @Test
    public void surrogateBoundaryRespectsMaxLengthBudget() {
        String text = "a😀"; // length 3; replacing the pair leaves 1 char
        EmojiInsertion.Result result = EmojiInsertion.insert(text, 2, 2, "😀", 3);
        assertTrue(result.isChanged());
        assertEquals("a😀", result.getText());
        assertEquals(3, result.getSelectionStart());

        EmojiInsertion.Result tooLong = EmojiInsertion.insert("a😀bc", 2, 2, "😀", 4);
        assertFalse("replacing the surrogate pair leaves 'a' + 'bc' + emoji = 5 > 4",
                tooLong.isChanged());
        assertEquals("a😀bc", tooLong.getText());
        assertEquals(1, tooLong.getReplacedStart());
        assertEquals(3, tooLong.getReplacedEnd());
    }
}
