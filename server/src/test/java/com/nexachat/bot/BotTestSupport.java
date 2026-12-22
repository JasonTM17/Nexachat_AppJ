package com.nexachat.bot;

import com.nexachat.testutil.FeatureItSupport;
import org.junit.jupiter.api.BeforeEach;
import java.util.UUID;

/** Existing test reset truncates users; re-establish the credential-free built-in identities. */
public abstract class BotTestSupport extends FeatureItSupport {
    @BeforeEach void seedBots() {
        for (var bot : BotCatalog.all()) {
            jdbcTemplate.update("""
                INSERT INTO users (id, display_name, show_presence, show_seen, suspended_at, suspended_reason)
                VALUES (?, ?, false, false, now(), 'Built-in bot identity') ON CONFLICT DO NOTHING
                """, bot.id(), bot.displayName());
        }
    }
    protected String botsPath(UUID conversation) { return "/api/v1/conversations/" + conversation + "/bots"; }
}
