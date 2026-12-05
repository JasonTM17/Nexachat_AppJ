package com.nexachat.summary;

public interface SummaryProvider {

    ProviderResult summarize(SummaryWindow window, SummaryLanguage language);

    default ProviderResult summarize(SummaryWindow window, SummaryLanguage language, Runnable requireCurrentSources) {
        requireCurrentSources.run();
        return summarize(window, language);
    }

    String id();
}
