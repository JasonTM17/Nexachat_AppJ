package com.nexachat.feature.ask.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import com.nexachat.R;
import java.util.List;
import org.junit.Test;
import com.nexachat.feature.ask.dto.AskProvenance;
import com.nexachat.feature.ask.dto.AskResponse;
import com.nexachat.feature.ask.dto.AskUsage;
public final class AskAnswerFormatterTest {
    @Test
    public void plainSingleParagraphStaysUnchanged() {
        String answer = "  The migration starts on Friday at 09:00.  ";
        assertTrue(AskAnswerFormatter.isPlainSingleParagraph(answer, 0));
        assertTrue(AskAnswerFormatter.isPlainSingleParagraph(answer, 2));
        assertTrue(AskAnswerFormatter.isPlainSingleParagraph("", 1));
        assertTrue(AskAnswerFormatter.isPlainSingleParagraph(null, 1));
        List<AskAnswerFormatter.Block> blocks = AskAnswerFormatter.parse(answer, 2);
        assertEquals(1, blocks.size());
        assertEquals(AskAnswerFormatter.BlockKind.PARAGRAPH, blocks.get(0).kind());
        assertEquals("The migration starts on Friday at 09:00.", blocks.get(0).text());
        assertFalse(blocks.get(0).hasCitations());
    }

    @Test
    public void multiLineAndBulletAnswersBecomeStructuredBlocks() {
        String answer = "The team agreed:\r\n\r\n•  Launch on Friday\r\n-  Lan owns the draft\r\n*  Review by Thursday\r\n   • glued bullet\twith tabs  \r\n• \r\n";
        assertFalse(AskAnswerFormatter.isPlainSingleParagraph(answer, 0));
        List<AskAnswerFormatter.Block> blocks = AskAnswerFormatter.parse(answer, 0);
        assertEquals(5, blocks.size());
        assertEquals(AskAnswerFormatter.BlockKind.PARAGRAPH, blocks.get(0).kind());
        assertEquals("The team agreed:", blocks.get(0).text());
        assertEquals(AskAnswerFormatter.BlockKind.BULLET, blocks.get(1).kind());
        assertEquals("Launch on Friday", blocks.get(1).text());
        assertEquals("Lan owns the draft", blocks.get(2).text());
        assertEquals("Review by Thursday", blocks.get(3).text());
        assertEquals("glued bullet with tabs", blocks.get(4).text());
    }

    @Test
    public void lineWithoutSpaceAfterBulletCharacterIsStillABullet() {
        List<AskAnswerFormatter.Block> blocks = AskAnswerFormatter.parse("•First point\n- not a bullet?", 0);
        assertEquals(2, blocks.size());
        assertEquals(AskAnswerFormatter.BlockKind.BULLET, blocks.get(0).kind());
        assertEquals("First point", blocks.get(0).text());
        assertEquals(AskAnswerFormatter.BlockKind.BULLET, blocks.get(1).kind());
        assertEquals("not a bullet?", blocks.get(1).text());
        assertEquals(1, AskAnswerFormatter.parse("-5 degrees is cold", 0).size());
        assertEquals(AskAnswerFormatter.BlockKind.PARAGRAPH,
                AskAnswerFormatter.parse("-5 degrees is cold", 0).get(0).kind());
        assertEquals(AskAnswerFormatter.BlockKind.PARAGRAPH,
                AskAnswerFormatter.parse("**bold** stays plain text", 0).get(0).kind());
    }

    @Test
    public void inlineCitationMarkersResolveOnlyToExistingCitations() {
        String answer = "Lan owns it [1], with review [2] and missing [5] or [0].";
        assertFalse(AskAnswerFormatter.isPlainSingleParagraph("Single fact [1].", 2));
        List<AskAnswerFormatter.Block> blocks = AskAnswerFormatter.parse(answer, 2);
        assertEquals(1, blocks.size());
        AskAnswerFormatter.Block block = blocks.get(0);
        assertTrue(block.hasCitations());
        List<AskAnswerFormatter.Segment> segments = block.segments();
        assertEquals("Lan owns it ", segments.get(0).text());
        assertEquals(-1, segments.get(0).citationIndex());
        assertEquals("[1]", segments.get(1).text());
        assertEquals(0, segments.get(1).citationIndex());
        assertTrue(segments.get(1).isCitation());
        assertEquals("[2]", segments.get(3).text());
        assertEquals(1, segments.get(3).citationIndex());
        assertEquals(" and missing [5] or [0].", segments.get(4).text());
        assertEquals(-1, segments.get(4).citationIndex());

        List<AskAnswerFormatter.Block> noCitations = AskAnswerFormatter.parse(answer, 0);
        assertFalse(noCitations.get(0).hasCitations());
        assertEquals(1, noCitations.get(0).segments().size());
        assertEquals(answer, noCitations.get(0).text());
        assertTrue(AskAnswerFormatter.isPlainSingleParagraph("Single [1] fact.", 0));
        assertTrue(AskAnswerFormatter.isPlainSingleParagraph("Single [3] fact.", 2));
        assertFalse(AskAnswerFormatter.isPlainSingleParagraph("Single [1] fact.", 2));
    }

    @Test
    public void answerTextIsNeverInterpretedAsMarkup() {
        String answer = "<b>Bold</b> & <a href=\"https://example.test\">link</a>";
        assertTrue(AskAnswerFormatter.isPlainSingleParagraph(answer, 0));
        List<AskAnswerFormatter.Block> blocks = AskAnswerFormatter.parse(answer, 0);
        assertEquals(answer, blocks.get(0).text());
    }

    @Test
    public void provenanceKindCoversLlmExtractiveAndCacheOrigins() {
        AskUsage usage = new AskUsage(0, 0, false);
        assertEquals(AskAnswerFormatter.ProvenanceKind.AI,
                AskAnswerFormatter.provenanceKind(new AskResponse("ok", List.of(), "LLM", usage)));
        assertEquals(AskAnswerFormatter.ProvenanceKind.EXTRACTIVE,
                AskAnswerFormatter.provenanceKind(new AskResponse("ok", List.of(), "EXTRACTIVE", usage)));
        assertEquals(AskAnswerFormatter.ProvenanceKind.CACHE,
                AskAnswerFormatter.provenanceKind(new AskResponse("ok", List.of(), "CACHE", usage)));
        AskResponse cacheFromAi = new AskResponse("ok", List.of(), "CACHE", usage, false, null,
                false, null, null, false, false, false,
                new AskProvenance("LLM", "deepseek", "exact", null, false));
        assertEquals(AskAnswerFormatter.ProvenanceKind.CACHE_AI,
                AskAnswerFormatter.provenanceKind(cacheFromAi));
        AskResponse cacheFromMessages = new AskResponse("ok", List.of(), "CACHE", usage, false, null,
                false, null, null, false, false, false,
                new AskProvenance("EXTRACTIVE", null, "semantic", null, false));
        assertEquals(AskAnswerFormatter.ProvenanceKind.CACHE_EXTRACTIVE,
                AskAnswerFormatter.provenanceKind(cacheFromMessages));
        AskResponse cachedModeFromProvenance = new AskResponse("ok", List.of(), "LLM", usage, false,
                null, false, null, null, false, false, false,
                new AskProvenance("LLM", "deepseek", "exact", null, false));
        assertEquals(AskAnswerFormatter.ProvenanceKind.CACHE_AI,
                AskAnswerFormatter.provenanceKind(cachedModeFromProvenance));
        assertEquals(AskAnswerFormatter.ProvenanceKind.AI, AskAnswerFormatter.provenanceKind(null));
    }

    @Test
    public void abstainReasonsMapToSpecificCopyAndSafeFallbacks() {
        assertEquals(AskNotFoundCopy.ReasonKind.NO_EVIDENCE, AskNotFoundCopy.kind("NO_EVIDENCE"));
        assertEquals(AskNotFoundCopy.ReasonKind.LOW_SCORE, AskNotFoundCopy.kind(" LOW_SCORE "));
        assertEquals(AskNotFoundCopy.ReasonKind.CONTEXT_SUPPRESSED,
                AskNotFoundCopy.kind("CONTEXT_SUPPRESSED"));
        assertEquals(AskNotFoundCopy.ReasonKind.OTHER, AskNotFoundCopy.kind(null));
        assertEquals(AskNotFoundCopy.ReasonKind.OTHER, AskNotFoundCopy.kind("TIMEOUT"));
        assertEquals(R.string.ask_not_found_no_evidence, AskNotFoundCopy.statusRes("NO_EVIDENCE"));
        assertEquals(R.string.ask_not_found_low_score, AskNotFoundCopy.statusRes("LOW_SCORE"));
        assertEquals(R.string.ask_not_found_context_suppressed,
                AskNotFoundCopy.statusRes("CONTEXT_SUPPRESSED"));
        assertEquals(R.string.ask_not_found, AskNotFoundCopy.statusRes(null));
        assertEquals(R.string.ask_clarify_hint_no_evidence,
                AskNotFoundCopy.defaultHintRes("NO_EVIDENCE"));
        assertEquals(R.string.ask_clarify_hint_low_score,
                AskNotFoundCopy.defaultHintRes("LOW_SCORE"));
        assertEquals(R.string.ask_clarify_hint_context_suppressed,
                AskNotFoundCopy.defaultHintRes("CONTEXT_SUPPRESSED"));
        assertEquals(R.string.ask_clarify_hint_default, AskNotFoundCopy.defaultHintRes("TIMEOUT"));
        assertEquals(List.of(R.string.ask_fallback_when, R.string.ask_fallback_who),
                AskNotFoundCopy.fallbackSuggestionRes("NO_EVIDENCE"));
        assertEquals(List.of(R.string.ask_fallback_who, R.string.ask_fallback_when),
                AskNotFoundCopy.fallbackSuggestionRes("LOW_SCORE"));
        assertEquals(List.of(R.string.ask_fallback_recent, R.string.ask_fallback_when),
                AskNotFoundCopy.fallbackSuggestionRes("CONTEXT_SUPPRESSED"));
        assertEquals(2, AskNotFoundCopy.fallbackSuggestionRes(null).size());
    }

    @Test
    public void contextSuppressedNoLongerMapsToExternalAiUnavailable() {
        assertNull(AskErrorMapper.fromNoAnswerReason("CONTEXT_SUPPRESSED"));
        assertNull(AskErrorMapper.fromNoAnswerReason("NO_EVIDENCE"));
        assertNull(AskErrorMapper.fromNoAnswerReason("LOW_SCORE"));
        assertEquals(AskError.EXTERNAL_AI_UNAVAILABLE,
                AskErrorMapper.fromNoAnswerReason("CONSENT_REQUIRED"));
        assertEquals(AskError.TIMED_OUT, AskErrorMapper.fromNoAnswerReason("TIMEOUT"));
        assertEquals(AskError.TEMPORARILY_UNAVAILABLE,
                AskErrorMapper.fromNoAnswerReason("PROVIDER_ERROR"));
    }
}
