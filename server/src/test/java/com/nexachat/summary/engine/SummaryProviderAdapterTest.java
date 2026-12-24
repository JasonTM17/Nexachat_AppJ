package com.nexachat.summary.engine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.nexachat.summary.engine.model.SummaryCandidate;
import com.nexachat.summary.engine.model.SummaryMessage;
import com.nexachat.summary.engine.service.LocalExtractiveSummaryProvider;
import com.nexachat.summary.engine.support.OverviewComposer;
public class SummaryProviderAdapterTest {
    @Test
    public void implementsTheServerProviderContractAndMapsCitationsBackToUuidDtos() {
        LocalExtractiveSummaryProvider provider = new LocalExtractiveSummaryProvider();
        UUID conversationId = UUID.randomUUID();
        UUID firstId = UUID.randomUUID();
        UUID secondId = UUID.randomUUID();
        UUID thirdId = UUID.randomUUID();
        UUID senderA = UUID.randomUUID();
        UUID senderB = UUID.randomUUID();
        com.nexachat.summary.model.SummaryWindow window = new com.nexachat.summary.model.SummaryWindow(
                conversationId,
                1,
                3,
                List.of(
                        new com.nexachat.summary.model.SummaryMessage(firstId, 1, senderA, "Người A",
                                "Mọi người thống nhất dùng bảng màu xanh.", null, null),
                        new com.nexachat.summary.model.SummaryMessage(secondId, 2, senderB, "Người B",
                                "Nhớ gửi ảnh trước thứ 6.", null, null),
                        new com.nexachat.summary.model.SummaryMessage(thirdId, 3, senderA, "Người A",
                                "Ai sẽ kiểm tra phần tương phản?", null, null)));

        com.nexachat.summary.model.ProviderResult result = provider.summarize(
                window, com.nexachat.summary.model.SummaryLanguage.AUTO);
        Set<UUID> inputIds = Set.of(firstId, secondId, thirdId);
        Set<UUID> citations = new HashSet<>();
        result.content().keyPoints().forEach(item -> citations.addAll(item.messageIds()));
        result.content().decisions().forEach(item -> citations.addAll(item.messageIds()));
        result.content().questions().forEach(item -> citations.addAll(item.messageIds()));
        result.content().actionItems().forEach(item -> citations.addAll(item.messageIds()));

        assertEquals("LOCAL", provider.id());
        assertEquals(com.nexachat.summary.model.SummaryLanguage.VI, result.language());
        assertNull(result.model());
        assertTrue(inputIds.containsAll(citations));
        assertTrue(result.content().decisions().stream().anyMatch(item -> item.messageIds().contains(firstId)));
        assertTrue(result.content().actionItems().stream().anyMatch(item -> item.messageIds().contains(secondId)));
    }

    @Test
    public void requestedLanguageNeverOverridesTheDetectedLanguageOfVerbatimExtracts() {
        LocalExtractiveSummaryProvider provider = new LocalExtractiveSummaryProvider();
        UUID senderA = UUID.randomUUID();
        com.nexachat.summary.model.SummaryWindow window = new com.nexachat.summary.model.SummaryWindow(
                UUID.randomUUID(),
                1,
                3,
                List.of(
                        new com.nexachat.summary.model.SummaryMessage(UUID.randomUUID(), 1, senderA, "Người A",
                                "Mọi người thống nhất dùng bảng màu xanh.", null, null),
                        new com.nexachat.summary.model.SummaryMessage(UUID.randomUUID(), 2, senderA, "Người A",
                                "Nhớ gửi ảnh trước thứ 6.", null, null),
                        new com.nexachat.summary.model.SummaryMessage(UUID.randomUUID(), 3, senderA, "Người A",
                                "Ai sẽ kiểm tra phần tương phản?", null, null)));

        com.nexachat.summary.model.ProviderResult result = provider.summarize(
                window, com.nexachat.summary.model.SummaryLanguage.EN);

        assertEquals(com.nexachat.summary.model.SummaryLanguage.VI, result.language());
        assertTrue(result.content().overview().contains("Mọi người thống nhất")
                || result.content().keyPoints().stream()
                        .anyMatch(item -> item.text().contains("Mọi người thống nhất")));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "EN | The launch room for Thursday is %s. | Please print badges for volunteers.",
            "VI | Nhóm chốt diễn tập chiều thứ Năm ở phòng %s. | Nhờ nhóm thiết kế in thẻ cho tình nguyện viên."
    })
    public void preservesDifferentRoomNumbersButDeduplicatesTheSameValue(
            com.nexachat.summary.model.SummaryLanguage language, String roomTemplate, String otherPoint) {
        UUID firstId = UUID.randomUUID();
        UUID updatedId = UUID.randomUUID();
        UUID repeatedId = UUID.randomUUID();
        UUID otherId = UUID.randomUUID();
        UUID senderA = UUID.randomUUID();
        UUID senderB = UUID.randomUUID();
        var window = new com.nexachat.summary.model.SummaryWindow(UUID.randomUUID(), 1, 5, List.of(
                new com.nexachat.summary.model.SummaryMessage(firstId, 1, senderA, "A", roomTemplate.formatted("301"), null, null),
                new com.nexachat.summary.model.SummaryMessage(updatedId, 2, senderB, "B", roomTemplate.formatted("303"), null, null),
                new com.nexachat.summary.model.SummaryMessage(repeatedId, 3, senderB, "B", roomTemplate.formatted("303"), null, null),
                new com.nexachat.summary.model.SummaryMessage(otherId, 4, senderA, "A", otherPoint, null, null),
                new com.nexachat.summary.model.SummaryMessage(UUID.randomUUID(), 5, senderA, "A", "ok", null, null)));

        var content = new LocalExtractiveSummaryProvider().summarize(window, language).content();

        Set<UUID> citations = new HashSet<>();
        content.keyPoints().forEach(item -> citations.addAll(item.messageIds()));
        assertEquals(Set.of(firstId, updatedId, otherId), citations);
        assertTrue(content.overview().contains(roomTemplate.formatted("301")));
        assertTrue(content.overview().contains(roomTemplate.formatted("303")));
    }

    @Test
    public void overviewJoinsSentencesWithoutTerminalPunctuationWithAPeriod() {
        SummaryCandidate first = candidate("Cuoc hop du an thu Sau nay");
        SummaryCandidate second = candidate("Hop du an vao tuan sau");
        SummaryCandidate third = candidate("Da chot lich.");

        String overview = OverviewComposer.compose(List.of(first, second, third));

        assertEquals("Cuoc hop du an thu Sau nay. Hop du an vao tuan sau. Da chot lich.", overview);
    }

    private static SummaryCandidate candidate(String text) {
        return new SummaryCandidate(
                new SummaryMessage(UUID.randomUUID().toString(), 1, "sender", "A", text),
                List.of(), List.of(), 1.0);
    }
}
