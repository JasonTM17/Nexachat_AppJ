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

    /**
     * Genuine stored WEBHOOK mode fixture for plan 03-07 (before plan 03-09
     * adds the configuration control API): writes the real bot_delivery mode,
     * destination and authoritative bots.delivery_generation bump so polling
     * conflicts are proven against persisted state, never a stubbed service.
     */
    protected void storeWebhookModeFixture(UUID botId) {
        int updated = jdbcTemplate.update("""
                UPDATE bot_delivery
                SET mode = 'WEBHOOK', webhook_url = ?,
                    poll_lease_id = NULL, poll_lease_until = NULL, updated_at = now()
                WHERE bot_id = ?
                """, "https://webhook-fixture.example.test/hook", botId);
        if (updated != 1) {
            jdbcTemplate.update("""
                    INSERT INTO bot_delivery (bot_id, mode, webhook_url)
                    VALUES (?, 'WEBHOOK', ?)
                    """, botId, "https://webhook-fixture.example.test/hook");
        }
        jdbcTemplate.update(
                "UPDATE bots SET delivery_generation = delivery_generation + 1 WHERE id = ?", botId);
    }
}
