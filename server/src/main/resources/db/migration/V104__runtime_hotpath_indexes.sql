-- V104: additive partial indexes for live call reconciliation and bot webhook
-- head capture. Regular CREATE INDEX matches V82/V85/V103 (CONCURRENTLY is
-- not permitted inside Flyway's transactional migrations).

-- CallStartupReconciler / CallRecordRepository.findByStateIn(RINGING, ACTIVE):
-- avoids scanning historical ENDED rows.
CREATE INDEX IF NOT EXISTS idx_call_records_live_state
    ON call_records (state)
    WHERE state IN ('RINGING', 'ACTIVE');

-- BotDeliveryRepository.captureDueWebhookHeads LATERAL subquery:
-- single ordered scan across READY and CLAIMED rows per bot.
CREATE INDEX IF NOT EXISTS idx_bot_updates_live_head
    ON bot_updates (bot_id, update_id)
    WHERE state IN ('READY', 'CLAIMED');

-- BotDeliveryRepository.captureDueWebhookHeads outer filter:
-- narrow scan over active webhook-configured bots.
CREATE INDEX IF NOT EXISTS idx_bot_dispatch_config_webhook_active
    ON bot_dispatch_config (bot_id)
    WHERE mode = 'WEBHOOK'
      AND webhook_url IS NOT NULL
      AND webhook_secret_ciphertext IS NOT NULL
      AND webhook_secret_nonce IS NOT NULL
      AND webhook_key_version IS NOT NULL;
