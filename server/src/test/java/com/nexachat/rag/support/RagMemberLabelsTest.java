package com.nexachat.rag.support;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.rag.model.RagContextItem;
import com.nexachat.rag.model.RagMessage;
public class RagMemberLabelsTest {

    private final UUID conversationId = UUID.randomUUID();

    @Test
    public void rewritesAnUnambiguousMemberNameToItsSenderLabel() {
        RagMessage lan = message(1, "Trần Lan", "Chốt lịch họp dự án Hoa Mai nhé.");
        RagMessage minh = message(2, "Minh Khoa", "Mình sẽ gửi bản thiết kế giao diện.");
        List<RagContextItem> context = List.of(item(1, "U1", lan), item(2, "U2", minh));
        Map<UUID, RagMessage> messages = Map.of(lan.id(), lan, minh.id(), minh);

        assertThat(RagMemberLabels.rewriteMentions(
                "Minh Khoa đã nhận những việc gì?", context, messages))
                .isEqualTo("U2 đã nhận những việc gì?");
        assertThat(RagMemberLabels.rewriteMentions(
                "What did Minh Khoa say about the projector?", context, messages))
                .isEqualTo("What did U2 say about the projector?");
    }

    @Test
    public void leavesAmbiguousDisplayNamesUntouched() {
        RagMessage first = message(1, "Minh Khoa", "Mình gửi thiết kế.");
        RagMessage second = message(2, "Minh Khoa", "Mình in tài liệu.");
        List<RagContextItem> context = List.of(item(1, "U1", first), item(2, "U2", second));
        Map<UUID, RagMessage> messages = Map.of(first.id(), first, second.id(), second);

        assertThat(RagMemberLabels.rewriteMentions(
                "Minh Khoa đã nhận những việc gì?", context, messages))
                .isEqualTo("Minh Khoa đã nhận những việc gì?");
    }

    @Test
    public void leavesQuestionWithoutAMemberMentionUntouched() {
        RagMessage minh = message(1, "Minh Khoa", "Mình sẽ gửi bản thiết kế.");
        List<RagContextItem> context = List.of(item(1, "U1", minh));
        Map<UUID, RagMessage> messages = Map.of(minh.id(), minh);

        assertThat(RagMemberLabels.rewriteMentions(
                "Hạn nộp báo cáo tổng kết là ngày nào?", context, messages))
                .isEqualTo("Hạn nộp báo cáo tổng kết là ngày nào?");
    }

    private RagMessage message(long seq, String senderName, String content) {
        return new RagMessage(UUID.randomUUID(), conversationId, seq, UUID.randomUUID(),
                senderName, content, Instant.EPOCH, null, null);
    }

    private static RagContextItem item(int index, String label, RagMessage message) {
        return new RagContextItem(index, List.of(message.id()), message.seq(), label, message.content());
    }
}
