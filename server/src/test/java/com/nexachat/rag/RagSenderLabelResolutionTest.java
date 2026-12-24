package com.nexachat.rag;

import com.nexachat.summary.model.SummaryLanguage;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.rag.model.RagContextItem;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.service.AskService;
/**
 * Provider answers name senders with anonymized labels (U1, U2, ...). Before the
 * answer is cached, {@link AskService#resolveSenderLabels} maps whole-token labels
 * back to member-visible display names, or to a localized second-person pronoun
 * for the asking member.
 */
public class RagSenderLabelResolutionTest {

    private static final UUID CONVERSATION = UUID.randomUUID();
    private static final UUID ASKER = UUID.randomUUID();
    private static final UUID PEER = UUID.randomUUID();

    private static RagMessage askerMessage() {
        return RagTestSupport.message(CONVERSATION, UUID.randomUUID(), 1, ASKER, "Lan",
                "Chốt lịch họp dự án Hoa Mai vào 9 giờ sáng thứ Năm tại phòng 402 tầng 4 nhé.");
    }

    private static RagMessage peerMessage() {
        return RagTestSupport.message(CONVERSATION, UUID.randomUUID(), 2, PEER, "Minh Anh",
                "Ok, mình sẽ gửi bản thiết kế giao diện trước 17 giờ thứ Tư.");
    }

    private static RagContextItem item(int index, String label, RagMessage message) {
        return new RagContextItem(index, List.of(message.id()), message.seq(), label,
                message.content(), List.of(message.id()));
    }

    private static Map<UUID, RagMessage> messages(RagMessage... messages) {
        Map<UUID, RagMessage> byId = new java.util.HashMap<>();
        for (RagMessage message : messages) {
            byId.put(message.id(), message);
        }
        return byId;
    }

    @Test
    public void peerLabelResolvesToMemberDisplayName() {
        RagMessage asker = askerMessage();
        RagMessage peer = peerMessage();
        String resolved = AskService.resolveSenderLabels(
                "U2 cho biết sẽ gửi bản thiết kế giao diện trước 17 giờ thứ Tư.",
                List.of(item(1, "U1", asker), item(2, "U2", peer)),
                messages(asker, peer), ASKER, SummaryLanguage.VI);

        assertThat(resolved)
                .isEqualTo("Minh Anh cho biết sẽ gửi bản thiết kế giao diện trước 17 giờ thứ Tư.")
                .doesNotContain("U2");
    }

    @Test
    public void askerLabelResolvesToVietnamesePronoun() {
        RagMessage asker = askerMessage();
        RagMessage peer = peerMessage();
        List<RagContextItem> context = List.of(item(1, "U1", asker), item(2, "U2", peer));
        Map<UUID, RagMessage> messages = messages(asker, peer);

        assertThat(AskService.resolveSenderLabels(
                "U1 đã chốt lịch họp.", context, messages, ASKER, SummaryLanguage.VI))
                .isEqualTo("Bạn đã chốt lịch họp.");
        assertThat(AskService.resolveSenderLabels(
                "Theo U2 thì U1 đã chốt lịch.", context, messages, ASKER, SummaryLanguage.VI))
                .isEqualTo("Theo Minh Anh thì bạn đã chốt lịch.");
    }

    @Test
    public void askerLabelResolvesToEnglishPronoun() {
        RagMessage asker = RagTestSupport.message(CONVERSATION, UUID.randomUUID(), 1, ASKER,
                "Lan", "The meeting is on Thursday.");
        RagMessage peer = peerMessage();
        List<RagContextItem> context = List.of(item(1, "U1", asker), item(2, "U2", peer));

        assertThat(AskService.resolveSenderLabels(
                "U1 scheduled the meeting, and U2 confirmed it.",
                context, messages(asker, peer), ASKER, SummaryLanguage.EN))
                .isEqualTo("You scheduled the meeting, and Minh Anh confirmed it.");
    }

    @Test
    public void labelsOutsideTheContextStayUntouched() {
        RagMessage peer = peerMessage();
        List<RagContextItem> context = List.of(item(1, "U1", peer));

        assertThat(AskService.resolveSenderLabels(
                "U9 không xuất hiện trong ngữ cảnh, còn U1 đã xác nhận.",
                context, messages(peer), ASKER, SummaryLanguage.VI))
                .isEqualTo("U9 không xuất hiện trong ngữ cảnh, còn Minh Anh đã xác nhận.");
    }

    @Test
    public void nonWholeTokenLookalikesStayUntouched() {
        RagMessage peer = peerMessage();
        List<RagContextItem> context = List.of(item(1, "U2", peer));

        assertThat(AskService.resolveSenderLabels(
                "UX improvements ship in the U23-team build, per U2.",
                context, messages(peer), ASKER, SummaryLanguage.EN))
                .isEqualTo("UX improvements ship in the U23-team build, per Minh Anh.");
    }

    @Test
    public void blankDisplayNameKeepsTheLabel() {
        RagMessage anonymous = RagTestSupport.message(CONVERSATION, UUID.randomUUID(), 1, PEER,
                "", "nội dung");
        assertThat(AskService.resolveSenderLabels(
                "U1 đã nói vậy.", List.of(item(1, "U1", anonymous)),
                messages(anonymous), ASKER, SummaryLanguage.VI))
                .isEqualTo("U1 đã nói vậy.");
    }
}
