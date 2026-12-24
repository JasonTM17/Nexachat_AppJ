package com.nexachat.summary.llm.support;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.model.SummaryMessage;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
public class LanguageCheckTest {

    @Test
    public void detectsVietnameseAndEnglishFromHintWords() {
        assertEquals(SummaryLanguage.VI, LanguageCheck.detect(List.of(message("Nhóm sẽ chốt việc ngày mai"))));
        assertEquals(SummaryLanguage.EN, LanguageCheck.detect(List.of(message("The team will review the budget"))));
        assertEquals(SummaryLanguage.EN, LanguageCheck.detect(null));
    }

    @Test
    public void matchRequiresLettersAndTheRequestedLanguage() {
        assertFalse(LanguageCheck.matches("   ", SummaryLanguage.VI));
        assertFalse(LanguageCheck.matches(null, SummaryLanguage.EN));
        assertTrue(LanguageCheck.matches("Nhóm sẽ chốt việc ngày mai", SummaryLanguage.VI));
        assertFalse(LanguageCheck.matches("The team will review the budget", SummaryLanguage.VI));
        assertTrue(LanguageCheck.matches("The team will review the budget", SummaryLanguage.EN));
        assertTrue(LanguageCheck.matches("14:30", SummaryLanguage.VI));
        assertTrue(LanguageCheck.matches("Room A302", SummaryLanguage.VI));
        assertTrue(LanguageCheck.matches("Alice", SummaryLanguage.VI));
        assertTrue(LanguageCheck.matches("v2.4.1", SummaryLanguage.EN));
        assertFalse(LanguageCheck.matches("Tomorrow morning", SummaryLanguage.VI));
        assertFalse(LanguageCheck.matches("Friday afternoon", SummaryLanguage.VI));
        assertFalse(LanguageCheck.matches("Budget approved yesterday", SummaryLanguage.VI));
        assertFalse(LanguageCheck.matches("Phong hop moi", SummaryLanguage.EN));
        assertFalse(LanguageCheck.matches("Demain matin mardi", SummaryLanguage.EN));
        assertFalse(LanguageCheck.matches("Morgen um neun Uhr treffen wir uns im Buero", SummaryLanguage.EN));
        assertTrue(LanguageCheck.matches("Check [REDACTED_URL] now.", SummaryLanguage.EN));
        assertFalse(LanguageCheck.matches("Check [REDACTED_URL] now.", SummaryLanguage.VI));
        assertTrue(LanguageCheck.matches("The team reviewed the budget with Thảo today.", SummaryLanguage.EN));
        assertTrue(LanguageCheck.matches("We ordered phở and confirmed the schedule.", SummaryLanguage.EN));
        assertFalse(LanguageCheck.matches("Phòng họp mới", SummaryLanguage.EN));
        // Proper names keep native spelling in any language: short capitalized tokens with
        // Vietnamese diacritics but no Vietnamese function words are language-neutral.
        assertTrue(LanguageCheck.matches("Homestay Đồi Thông", SummaryLanguage.EN));
        assertTrue(LanguageCheck.matches("Homestay Đồi Thông", SummaryLanguage.VI));
        assertTrue(LanguageCheck.matches("Nguyễn Văn An", SummaryLanguage.EN));
        // Grounded cross-lingual answers quote Vietnamese proper nouns verbatim: marks in
        // quoted names must not outweigh English function words.
        assertTrue(LanguageCheck.matches("We are staying at the homestay Đồi Thông.", SummaryLanguage.EN));
        assertTrue(LanguageCheck.matches("At homestay Đồi Thông (3 rooms, 2 nights).", SummaryLanguage.EN));
        // Vietnamese prose keeps failing English even when short or partly capitalized.
        assertFalse(LanguageCheck.matches("Mình sẽ gửi bản thiết kế trước thứ Tư", SummaryLanguage.EN));
        assertFalse(LanguageCheck.matches("Ừ đừng", SummaryLanguage.EN));
    }

    @Test
    public void shortVietnameseVenueAnswersPassAndEnglishProseStillFails() {
        assertTrue(LanguageCheck.matches("Hội trường A.", SummaryLanguage.VI));
        assertTrue(LanguageCheck.matches("Tại hội trường A.", SummaryLanguage.VI));
        assertTrue(LanguageCheck.matches("Ở hội trường A.", SummaryLanguage.VI));
        assertTrue(LanguageCheck.matches("Diễn ra tại hội trường A.", SummaryLanguage.VI));
        assertTrue(LanguageCheck.matches("Buổi trình diễn diễn ra tại hội trường A.", SummaryLanguage.VI));
        assertTrue(LanguageCheck.matches("Hoi truong A.", SummaryLanguage.VI));
        assertTrue(LanguageCheck.matches("Phong 402.", SummaryLanguage.VI));
        assertTrue(LanguageCheck.matches("19:30 ngày 20/12", SummaryLanguage.VI));
        assertFalse(LanguageCheck.matches("Hội trường A.", SummaryLanguage.EN));
        assertFalse(LanguageCheck.matches("The meeting is on Friday.", SummaryLanguage.VI));
        assertFalse(LanguageCheck.matches("Room 402 is booked.", SummaryLanguage.VI));
        assertTrue(LanguageCheck.matches("The meeting is in hall A.", SummaryLanguage.EN));
    }

    private static SummaryMessage message(String text) {
        return new SummaryMessage(UUID.randomUUID(), 1, UUID.randomUUID(), "An", text, Instant.parse("2026-11-06T00:00:00Z"), null);
    }
}
