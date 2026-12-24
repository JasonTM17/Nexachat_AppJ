package com.nexachat.rag.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.assertThat;
public class AskSpeakerLookupTest {

    @Test
    public void parsesNaturalVietnameseMentionAsASoftCandidate() {
        AskSpeakerLookup lookup = AskSpeakerLookup.parseMention("Minh Khoa sẽ gửi gì?");

        assertThat(lookup).isNotNull();
        assertThat(lookup.name()).isEqualTo("Minh Khoa");
        assertThat(lookup.question()).isEqualTo("sẽ gửi gì?");
        assertThat(lookup.recentSpeech()).isFalse();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            Thằng cu Huy này nó nói gì á bạn | Huy
            thang cu huy nay no noi gi a ban | huy
            Thằng cu Huy này, nó nói gì á bạn | Huy
            Thằng cu Huy này nó nói gì á bạn 😅 | Huy
            Thằng cu Huy này nó nói gì vậy mọi người | Huy
            Thằng Huy vừa nhắn gì vậy? | Huy
            Con Huy mới nói gì | Huy
            Bạn Huy vừa nhắn gì | Huy
            Bạn Huy gửi gì? | Huy
            Huy nhắn gì? | Huy
            Huy bảo gì? | Huy
            Huy nhắn gì cho mình? | Huy
            Huy nhắn cho mình gì? | Huy
            Huy gửi gì cho mình? | Huy
            Huy nói gì với bạn? | Huy
            Huy nói gì cho tôi | Huy
            Huy nhắn là gì? | Huy
            Huy nói gì đi | Huy
            Bạn ơi Huy vừa nhắn gì | Huy
            Cho mình hỏi Huy nói gì | Huy
            Hôm qua Huy nói gì | Huy
            Huy hôm qua nhắn gì | Huy
            Huy sáng nay nói gì | Huy
            huy nói gì | huy
            Cái thằng cu Huy đó nói cái gì á bạn | Huy
            Thằng cu Nguyễn Văn Huy này nó vừa nói gì | Nguyễn Văn Huy
            Anh Huy ơi nói gì á | Huy
            Cho mình hỏi thằng cu Huy này nó nói gì á bạn | Huy
            Bạn Đăng vừa nói gì? | Đăng
            Anh Đăng đang nói gì | Đăng
            Chị Hà mới nhắn gì? | Hà
            Bạn Nhi nói gì | Nhi
            Thằng cu Huy này nó nói những gì vậy | Huy
            Thằng cu Huy này nó gửi ảnh gì | Huy
            Thằng cu Huy này nó có nói gì không | Huy
            Huy gửi ảnh gì? | Huy
            Huy gửi ảnh nào? | Huy
            Huy gửi ảnh chưa? | Huy
            Huy gửi ảnh cho mình chưa? | Huy
            Huy gửi cho mình ảnh chưa? | Huy
            Huy có gửi ảnh không? | Huy
            Huy gửi file nào? | Huy
            Huy nhắn gì gần nhất? | Huy
            Huy nói gì mới nhất | Huy
            Huy còn nói gì nữa không? | Huy
            Huy lại nói gì nữa | Huy
            Huy hay nói gì? | Huy
            Huy rep gì? | Huy
            Kaito_Huy nói gì? | Kaito_Huy
            Bạn Kaito_Huy vừa nhắn gì? | Kaito_Huy
            Thằng cu Huy này nó nói gì rồi | Huy
            """)
    void parsesColloquialTitledRecentSpeechMention(String question, String expectedName) {
        AskSpeakerLookup lookup = AskSpeakerLookup.parseMention(question);

        assertThat(lookup).as(question).isNotNull();
        assertThat(lookup.name()).as(question).isEqualTo(expectedName);
        assertThat(lookup.recentSpeech()).as(question).isTrue();
    }

    @Test
    void reducesSpeechTopicQuestionsToTheirTopicForSpeakerRetrieval() {
        AskSpeakerLookup topic = AskSpeakerLookup.parseMention("Huy kể gì về dự án?");

        assertThat(topic).isNotNull();
        assertThat(topic.name()).isEqualTo("Huy");
        assertThat(topic.question()).isEqualTo("dự án");
        assertThat(topic.recentSpeech()).isFalse();
        assertThat(AskSpeakerLookup.parseMention("Huy nói gì liên quan đến dự án?").question())
                .isEqualTo("dự án");
        assertThat(AskSpeakerLookup.parseMention("Huy nói về dự án thế nào?").question())
                .startsWith("dự án thế nào");
        assertThat(AskSpeakerLookup.parseMention("Huy chia sẻ gì về dự án?").question())
                .isEqualTo("dự án");
    }

    @Test
    void keepsReportedStatementsOnTheAttributionRoute() {
        AskSpeakerLookup reported = AskSpeakerLookup.parse("Huy nhắn là điểm đón ở Cửa Nam.");

        assertThat(reported).isNotNull();
        assertThat(reported.name()).isEqualTo("Huy");
        assertThat(reported.question()).isEqualTo("điểm đón ở Cửa Nam.");
        assertThat(reported.recentSpeech()).isFalse();
        assertThat(AskSpeakerLookup.parseMention("Huy nhắn là điểm đón ở Cửa Nam.").recentSpeech()).isFalse();
    }

    @Test
    void matchesDecoratedDisplayNamesByTheirWordTokens() {
        assertThat(AskSpeakerLookup.matchesSpeakerName("Kaito_Huy", "Huy")).isTrue();
        assertThat(AskSpeakerLookup.matchesSpeakerName("Kaito Huy", "Huy")).isTrue();
        assertThat(AskSpeakerLookup.matchesSpeakerName("Kaito_Huy", "Kaito Huy")).isTrue();
        assertThat(AskSpeakerLookup.matchesSpeakerName("Kaito_Huy", "Kaito")).isTrue();
        assertThat(AskSpeakerLookup.matchesSpeakerName("Kaito_Huy", "Huyền")).isFalse();
    }

    @Test
    void colloquialParserStaysBoundedOnLongAdverbRuns() {
        String question = "Thằng cu Huy " + "vừa mới ".repeat(60) + "xyz";

        assertThat(AskSpeakerLookup.parseMention(question)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Thằng này nói gì?",
            "Thằng cu này nói gì?",
            "Bạn này nói gì?",
            "Hôm nay ăn gì?",
            "Tháng sau nói gì?",
            "Bạn đang nói gì?",
            "mình nói gì?",
            "tôi nói gì?",
            "ai nói gì?"
    })
    void doesNotTreatGrammarWordsAsColloquialMemberMentions(String question) {
        AskSpeakerLookup lookup = AskSpeakerLookup.parseMention(question);

        if (lookup != null) {
            assertThat(lookup.recentSpeech()).as(question).isFalse();
        }
    }

    @Test
    void parsesProperNameWithDemonstrativeAndResumptivePronounAsSoftCandidate() {
        AskSpeakerLookup lookup = AskSpeakerLookup.parseMention("Huy này nó nói gì á bạn");

        assertThat(lookup).isNotNull();
        assertThat(lookup.name()).isEqualTo("Huy");
        assertThat(lookup.recentSpeech()).isTrue();
        assertThat(AskSpeakerLookup.parse("Quyên mới nói gì á bạn").name()).isEqualTo("Quyên");
        assertThat(AskSpeakerLookup.parseMention("Huy này nó nói gì á bạn").name()).isEqualTo("Huy");
    }

    @Test
    public void leavesEnglishNamedQuestionsOnTheProviderFirstRoute() {
        assertThat(AskSpeakerLookup.parseMention("What did Minh Khoa say about the projector?")).isNull();
    }

    @Test
    public void leavesOrdinaryQuestionsWithoutAMemberMentionAlone() {
        assertThat(AskSpeakerLookup.parseMention("Cuộc họp dự án Hoa Mai tổ chức ở đâu?")).isNull();
        assertThat(AskSpeakerLookup.parseMention("What did the client want?")).isNull();
        // A sentence-initial noun can look like a name; the caller confirms it resolves to a member.
        assertThat(AskSpeakerLookup.parseMention("Chuyến đi Đà Lạt khởi hành lúc mấy giờ?")).isNotNull();
    }
}
