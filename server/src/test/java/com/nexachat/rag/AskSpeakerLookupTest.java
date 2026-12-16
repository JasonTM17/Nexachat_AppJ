package com.nexachat.rag;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AskSpeakerLookupTest {

    @Test
    void parsesNaturalVietnameseMentionAsASoftCandidate() {
        AskSpeakerLookup lookup = AskSpeakerLookup.parseMention("Minh Khoa sẽ gửi gì?");

        assertThat(lookup).isNotNull();
        assertThat(lookup.name()).isEqualTo("Minh Khoa");
        assertThat(lookup.question()).isEqualTo("sẽ gửi gì?");
        assertThat(lookup.recentSpeech()).isFalse();
    }

    @Test
    void parsesEnglishWhatDidNameQuestionAsASoftCandidate() {
        AskSpeakerLookup lookup = AskSpeakerLookup.parseMention("What did Minh Khoa say about the projector?");

        assertThat(lookup).isNotNull();
        assertThat(lookup.name()).isEqualTo("Minh Khoa");
        assertThat(lookup.question()).isEqualTo("say about the projector?");
    }

    @Test
    void leavesOrdinaryQuestionsWithoutAMemberMentionAlone() {
        assertThat(AskSpeakerLookup.parseMention("Cuộc họp dự án Hoa Mai tổ chức ở đâu?")).isNull();
        assertThat(AskSpeakerLookup.parseMention("What did the client want?")).isNull();
        // A sentence-initial noun can look like a name; the caller confirms it resolves to a member.
        assertThat(AskSpeakerLookup.parseMention("Chuyến đi Đà Lạt khởi hành lúc mấy giờ?")).isNotNull();
    }
}
