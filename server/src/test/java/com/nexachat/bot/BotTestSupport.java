package com.nexachat.bot;

import com.nexachat.testutil.FeatureItSupport;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;

/** Existing test reset truncates users; re-establish the credential-free built-in identities and registry rows. */
public abstract class BotTestSupport extends FeatureItSupport {
    @Autowired
    protected BotRegistryRepository botRegistryRepository;

    @BeforeEach
    void seedBots() {
        botRegistryRepository.seedBuiltins();
    }

    protected String botsPath(UUID conversation) { return "/api/v1/conversations/" + conversation + "/bots"; }
}
