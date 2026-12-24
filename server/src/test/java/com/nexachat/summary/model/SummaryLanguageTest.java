package com.nexachat.summary.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
public class SummaryLanguageTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    public void acceptsEnumNamesAndBcp47LocaleTags() throws Exception {
        assertThat(mapper.readValue("\"AUTO\"", SummaryLanguage.class)).isEqualTo(SummaryLanguage.AUTO);
        assertThat(mapper.readValue("\"auto\"", SummaryLanguage.class)).isEqualTo(SummaryLanguage.AUTO);
        assertThat(mapper.readValue("\"\"", SummaryLanguage.class)).isEqualTo(SummaryLanguage.AUTO);
        assertThat(mapper.readValue("null", SummaryLanguage.class)).isNull();
        assertThat(mapper.readValue("\"en-US\"", SummaryLanguage.class)).isEqualTo(SummaryLanguage.EN);
        assertThat(mapper.readValue("\"en_GB\"", SummaryLanguage.class)).isEqualTo(SummaryLanguage.EN);
        assertThat(mapper.readValue("\"EN\"", SummaryLanguage.class)).isEqualTo(SummaryLanguage.EN);
        assertThat(mapper.readValue("\"vi-VN\"", SummaryLanguage.class)).isEqualTo(SummaryLanguage.VI);
        assertThat(mapper.readValue("\"vi\"", SummaryLanguage.class)).isEqualTo(SummaryLanguage.VI);
    }

    @Test
    public void rejectsUnsupportedLanguageTags() {
        assertThatThrownBy(() -> SummaryLanguage.fromJson("fr-FR"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
