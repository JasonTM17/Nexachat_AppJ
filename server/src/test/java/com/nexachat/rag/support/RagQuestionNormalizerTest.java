package com.nexachat.rag.support;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
/**
 * Locks the observed {@link RagQuestionNormalizer#normalize} contract as
 * implemented on top of {@code Tokenizer.foldForMatching} (NFC, NFD
 * mark-strip, đ→d, Locale.ROOT lowercase) plus the run-collapsing replaceAll.
 */
public class RagQuestionNormalizerTest {

    @Test
    public void nullAndBlankInputsShareOneResult() {
        assertEquals("", RagQuestionNormalizer.normalize(null));
        assertEquals("", RagQuestionNormalizer.normalize(""));
        assertEquals("", RagQuestionNormalizer.normalize("   "));
        assertEquals("", RagQuestionNormalizer.normalize(" \t\r\n "));
    }

    @Test
    public void keepsLettersAndNumbersAndFoldsCase() {
        assertEquals("hello world 123", RagQuestionNormalizer.normalize("Hello World 123"));
        // Vietnamese fold: NFD strip + đ/Đ mapped to d/D before lowercasing.
        assertEquals("banh dau ha noi 2024", RagQuestionNormalizer.normalize("Bánh Đậu Hà Nội 2024"));
    }

    @Test
    public void collapsesOtherCharacterRunsToSingleSpaceBeforeTrim() {
        assertEquals("a b c", RagQuestionNormalizer.normalize("a...b??c"));
        assertEquals("hello world 7", RagQuestionNormalizer.normalize("!!  Hello  World 7!! "));
        assertEquals("it s ready", RagQuestionNormalizer.normalize("it's ready"));
    }

    @Test
    public void semanticSkeletonTreatsSummaryParaphrasesAsEquivalent() {
        assertEquals("summarize",
                RagQuestionNormalizer.semanticSkeleton("Tóm tắt nội dung chính của cuộc trò chuyện"));
        assertEquals("summarize",
                RagQuestionNormalizer.semanticSkeleton("Tóm tắt cuộc trò chuyện giúp mình"));
        assertEquals("summarize",
                RagQuestionNormalizer.semanticSkeleton("Tóm tắt lại nội dung chính của cuộc trò chuyện này"));
        assertEquals("summarize",
                RagQuestionNormalizer.semanticSkeleton("Summarize the main points of this chat"));
        assertEquals("summarize",
                RagQuestionNormalizer.semanticSkeleton("Catch me up on this conversation"));
        assertEquals("summarize",
                RagQuestionNormalizer.semanticSkeleton("Please summarize the conversation"));
        assertEquals("summarize",
                RagQuestionNormalizer.semanticSkeleton("Tổng hợp nội dung chính của cuộc trò chuyện"));
    }

    @Test
    public void semanticSkeletonKeepsDistinctIntentsEntitiesNumbersTimeAndNegation() {
        assertNotEquals(RagQuestionNormalizer.semanticSkeleton("List the action items"),
                RagQuestionNormalizer.semanticSkeleton("Summarize the main points"));
        assertNotEquals(RagQuestionNormalizer.semanticSkeleton("Summarize the budget"),
                RagQuestionNormalizer.semanticSkeleton("Summarize the venue"));
        assertNotEquals(RagQuestionNormalizer.semanticSkeleton("Summarize the meeting on Monday"),
                RagQuestionNormalizer.semanticSkeleton("Summarize the meeting on Tuesday"));
        assertNotEquals(RagQuestionNormalizer.semanticSkeleton("Summarize what Minh said"),
                RagQuestionNormalizer.semanticSkeleton("Summarize what Lan said"));
        assertNotEquals(RagQuestionNormalizer.semanticSkeleton("Tóm tắt những việc đã làm"),
                RagQuestionNormalizer.semanticSkeleton("Tóm tắt những việc chưa làm"));
        assertNotEquals(RagQuestionNormalizer.semanticSkeleton("Summarize the conversation in English"),
                RagQuestionNormalizer.semanticSkeleton("Summarize the conversation in Vietnamese"));
        assertNotEquals(RagQuestionNormalizer.semanticSkeleton("Summarize 3 decisions"),
                RagQuestionNormalizer.semanticSkeleton("Summarize 4 decisions"));
        assertNotEquals(RagQuestionNormalizer.semanticSkeleton("Summarize the approved items"),
                RagQuestionNormalizer.semanticSkeleton("Summarize the rejected items"));
        assertNotEquals(RagQuestionNormalizer.semanticSkeleton("Summarize the conversation without guessing"),
                RagQuestionNormalizer.semanticSkeleton("Summarize the conversation"));
        assertNotEquals(RagQuestionNormalizer.semanticSkeleton(
                        "Tóm tắt nội dung chính của cuộc trò chuyện về ngân sách"),
                RagQuestionNormalizer.semanticSkeleton("Tóm tắt nội dung chính của cuộc trò chuyện"));
    }

    @Test
    public void semanticSkeletonIsNullWhenOnlyFillerRemainsAndEmptyInputIsSafe() {
        assertNull(RagQuestionNormalizer.semanticSkeleton(null));
        assertNull(RagQuestionNormalizer.semanticSkeleton("   "));
        assertNull(RagQuestionNormalizer.semanticSkeleton("the of this chat"));
    }
}
