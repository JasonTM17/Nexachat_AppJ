package com.nexachat.summary.service;

import java.util.Set;
import java.util.UUID;
import com.nexachat.summary.model.ProviderResult;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.model.SummaryWindow;
public interface SummaryProvider {

    ProviderResult summarize(SummaryWindow window, SummaryLanguage language);

    default ProviderResult summarize(SummaryWindow window, SummaryLanguage language, Runnable requireCurrentSources) {
        requireCurrentSources.run();
        return summarize(window, language);
    }

    default ProviderResult summarize(SummaryWindow window, SummaryLanguage language, Runnable requireCurrentSources,
            Set<UUID> excludedSenders) {
        return summarize(window, language, requireCurrentSources);
    }

    default ProviderResult summarize(SummaryWindow window, SummaryLanguage language, Runnable requireCurrentSources,
            Set<UUID> excludedSenders, boolean refresh) {
        return summarize(window, language, requireCurrentSources, excludedSenders);
    }

    String id();
}
