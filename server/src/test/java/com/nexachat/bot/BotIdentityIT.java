package com.nexachat.bot;


import com.nexachat.bot.support.BotCatalog;
import com.nexachat.bot.repository.BotRegistryRepository;
import com.nexachat.testutil.PostgresTestDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Real PostgreSQL evidence for V100 dynamic bot identity, its SQL defenses,
 * fresh/V99 migration paths, real delivery counts and history tombstones.
 */
class BotIdentityIT extends BotTestSupport {

    private static final UUID HELPER_ID = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID DICE_ID = UUID.fromString("00000000-0000-4000-8000-000000000002");

    private record DynamicBot(UUID id, UUID ownerId, String username) {
    }

    // ----------------------------------------------------------- migrations

    @Test
    void freshDatabaseAppliesV100WithCompleteSchemaAndBuiltinSeeds() {
        try (PostgresTestDatabase database = PostgresTestDatabase.create("bot-identity-fresh")) {
            Flyway flyway = flyway(database, null);
            flyway.migrate();
            flyway.validate();

            JdbcTemplate jdbc = new JdbcTemplate(database.dataSource());
            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM flyway_schema_history WHERE version = '100' AND success",
                    Integer.class)).isEqualTo(1);
            for (String table : List.of("bots", "bot_commands", "bot_dispatch_config",
                    "bot_updates", "bot_credential_operations")) {
                assertThat(tableExists(jdbc, table)).as("table %s", table).isTrue();
            }
            assertThat(columnExists(jdbc, "users", "account_kind")).isTrue();
            assertThat(columnExists(jdbc, "conversation_bots", "installation_epoch")).isTrue();
            assertThat(columnExists(jdbc, "conversation_members", "membership_epoch")).isTrue();
            for (String trigger : List.of(
                    "users_account_kind_guard",
                    "refresh_tokens_no_bot_account",
                    "email_otps_no_bot_account",
                    "user_identities_no_bot_account",
                    "user_device_tokens_no_bot_account",
                    "e2ee_devices_no_bot_account",
                    "bot_credential_operations_no_bot_owner",
                    "conversation_members_no_bot_account",
                    "contacts_no_bot_account",
                    "user_blocks_no_bot_account",
                    "bots_registry_guard",
                    "conversation_bots_registry_guard")) {
                assertThat(triggerExists(jdbc, trigger)).as("trigger %s", trigger).isTrue();
            }
            assertThat(constraintExists(jdbc, "conversation_bots", "conversation_bots_bot_id_fkey")).isTrue();
            assertThat(constraintExists(jdbc, "bot_updates", "bot_updates_source_unique")).isTrue();

            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM bots WHERE kind = 'BUILTIN' AND owner_id IS NULL"
                            + " AND enabled AND metadata_version = 1 AND token_hash IS NULL",
                    Integer.class)).isEqualTo(2);
            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM users WHERE id IN (?, ?) AND account_kind = 'BOT'",
                    Integer.class, HELPER_ID, DICE_ID)).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM bot_dispatch_config WHERE mode = 'POLLING'",
                    Integer.class)).isEqualTo(2);

            BotRegistryRepository registry = new BotRegistryRepository(jdbc);
            assertThat(registry.commandDtos(HELPER_ID))
                    .isEqualTo(BotCatalog.find("helper_bot").orElseThrow().commands());
            assertThat(registry.commandDtos(DICE_ID))
                    .isEqualTo(BotCatalog.find("dice_bot").orElseThrow().commands());
            assertThat(registry.commands(HELPER_ID)).hasSize(4);
            assertThat(registry.commands(HELPER_ID).stream()
                    .filter(c -> c.command().equals("echo")).findFirst().orElseThrow().usageSuffix())
                    .isEqualTo(" <text>");

            BotRegistryRepository.BotProfile helper = registry.findById(HELPER_ID).orElseThrow();
            assertThat(helper.kind()).isEqualTo("BUILTIN");
            assertThat(helper.displayName()).isEqualTo("Helper Bot");
            assertThat(helper.description()).isEqualTo("Get command help, repeat text and check UTC time.");
            assertThat(helper.credentialActive()).isFalse();

            BotRegistryRepository.DeliverySnapshot delivery = registry.currentDelivery(HELPER_ID).orElseThrow();
            assertThat(delivery.mode()).isEqualTo("POLLING");
            assertThat(delivery.url()).isNull();
            assertThat(delivery.secretConfigured()).isFalse();
            assertThat(delivery.pendingUpdateCount()).isZero();
            assertThat(delivery.inFlightCount()).isZero();
            assertThat(delivery.generation()).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM bot_updates", Integer.class)).isZero();

            BotRegistryRepository.DiscoveryPage page = registry.discover("", 20, null);
            assertThat(page.items()).extracting(BotRegistryRepository.BotProfile::username)
                    .containsExactly("dice_bot", "helper_bot");
            assertThat(page.nextCursor()).isNull();
        }
    }

    @Test
    void v48UpgradePreservesHistoryAndBackfillsKindEpochsAndRegistry() {
        try (PostgresTestDatabase database = PostgresTestDatabase.create("bot-identity-upgrade")) {
            Flyway upToV99 = flyway(database, "99");
            upToV99.migrate();
            JdbcTemplate jdbc = new JdbcTemplate(database.dataSource());

            UUID humanId = UUID.fromString("10000000-0000-4000-8000-000000000001");
            UUID chatId = UUID.fromString("20000000-0000-4000-8000-000000000001");
            UUID messageId = UUID.fromString("30000000-0000-4000-8000-000000000001");
            jdbc.update("INSERT INTO users (id, phone, password_hash, display_name) VALUES (?, ?, ?, ?)",
                    humanId, "+84900000001", "x".repeat(60), "Owner Up");
            jdbc.update("INSERT INTO conversations (id, type, title, created_by) VALUES (?, 'GROUP', 'Legacy', ?)",
                    chatId, humanId);
            jdbc.update("INSERT INTO conversation_members (conversation_id, user_id, role) VALUES (?, ?, 'ADMIN')",
                    chatId, humanId);
            jdbc.update("INSERT INTO conversation_bots (conversation_id, bot_id, installed_by) VALUES (?, ?, ?)",
                    chatId, HELPER_ID, humanId);
            jdbc.update("""
                    INSERT INTO messages (id, conversation_id, sender_id, client_message_id, type, content)
                    VALUES (?, ?, ?, ?, 'TEXT', 'Legacy bot reply')
                    """, messageId, chatId, HELPER_ID, UUID.randomUUID());

            Flyway latest = flyway(database, null);
            latest.migrate();
            latest.validate();

            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM flyway_schema_history WHERE version = '100' AND success",
                    Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT account_kind FROM users WHERE id = ?",
                    String.class, HELPER_ID)).isEqualTo("BOT");
            assertThat(jdbc.queryForObject("SELECT account_kind FROM users WHERE id = ?",
                    String.class, humanId)).isEqualTo("HUMAN");

            UUID installationEpoch = jdbc.queryForObject(
                    "SELECT installation_epoch FROM conversation_bots WHERE conversation_id = ? AND bot_id = ?",
                    UUID.class, chatId, HELPER_ID);
            assertThat(installationEpoch).isNotNull();
            UUID membershipEpoch = jdbc.queryForObject(
                    "SELECT membership_epoch FROM conversation_members WHERE conversation_id = ? AND user_id = ?",
                    UUID.class, chatId, humanId);
            assertThat(membershipEpoch).isNotNull();

            assertThat(jdbc.queryForObject("SELECT content FROM messages WHERE id = ?",
                    String.class, messageId)).isEqualTo("Legacy bot reply");
            assertThat(jdbc.queryForObject("""
                    SELECT u.display_name FROM messages m JOIN users u ON u.id = m.sender_id
                    WHERE m.id = ?
                    """, String.class, messageId)).isEqualTo("Helper Bot");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM bot_updates", Integer.class)).isZero();

            BotRegistryRepository registry = new BotRegistryRepository(jdbc);
            assertThat(registry.findById(HELPER_ID)).isPresent();
            assertThat(registry.findById(HELPER_ID).orElseThrow().username()).isEqualTo("helper_bot");
            assertThat(registry.commandDtos(HELPER_ID))
                    .isEqualTo(BotCatalog.find("helper_bot").orElseThrow().commands());
            BotRegistryRepository.DeliverySnapshot delivery = registry.currentDelivery(HELPER_ID).orElseThrow();
            assertThat(delivery.mode()).isEqualTo("POLLING");
            assertThat(delivery.pendingUpdateCount()).isZero();
            assertThat(delivery.inFlightCount()).isZero();

            // Reinstall regenerates the installation epoch; registered guards
            // continue to reject BOT installers and human bot rows.
            jdbc.update("DELETE FROM conversation_bots WHERE conversation_id = ? AND bot_id = ?",
                    chatId, HELPER_ID);
            jdbc.update("INSERT INTO conversation_bots (conversation_id, bot_id, installed_by) VALUES (?, ?, ?)",
                    chatId, HELPER_ID, humanId);
            UUID reinstalledEpoch = jdbc.queryForObject(
                    "SELECT installation_epoch FROM conversation_bots WHERE conversation_id = ? AND bot_id = ?",
                    UUID.class, chatId, HELPER_ID);
            assertThat(reinstalledEpoch).isNotNull().isNotEqualTo(installationEpoch);
            assertThatThrownBy(() -> jdbc.update(
                    "UPDATE conversation_bots SET installed_by = ? WHERE conversation_id = ? AND bot_id = ?",
                    HELPER_ID, chatId, HELPER_ID))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining("installed_by")
                    .hasMessageContaining("HUMAN");
            assertThatThrownBy(() -> jdbc.update(
                    "INSERT INTO bots (id, kind, username) VALUES (?, 'BUILTIN', 'human_bot')", humanId))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining("BOT account");
        }
    }

    // ------------------------------------------------------ direct SQL guards

    @Test
    void directSqlRejectsBotCredentialsRosterContactsAndBlocks() throws Exception {
        Actor owner = newUser("Owner");
        Actor member = newUser("Member");
        UUID chat = createGroup(owner, "Guarded", member);
        DynamicBot bot = registerExternalBot(owner, "dynamic_bot");

        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE users SET account_kind = 'HUMAN' WHERE id = ?", bot.id()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("account_kind is immutable");
        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE users SET phone = '+84901112233' WHERE id = ?", bot.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE users SET email = 'bot@example.com', email_verified_at = now() WHERE id = ?", bot.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE users SET role = 'ADMIN' WHERE id = ?", bot.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE users SET show_presence = TRUE, show_seen = TRUE WHERE id = ?", bot.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE users SET suspended_at = NULL WHERE id = ?", bot.id()))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO refresh_tokens (user_id, token_hash, expires_at) VALUES (?, ?, now() + interval '1 day')",
                bot.id(), "a".repeat(64)))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("refresh_tokens cannot reference BOT account");
        assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO email_otps (id, user_id, purpose, email, code_hash, expires_at, created_at)
                VALUES (?, ?, 'VERIFY_EMAIL', 'bot@example.com', ?, now() + interval '10 minutes', now())
                """, UUID.randomUUID(), bot.id(), "b".repeat(64)))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("email_otps cannot reference BOT account");
        assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO user_identities (user_id, provider, subject)
                VALUES (?, 'google', 'bot-subject')
                """, bot.id()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("user_identities cannot reference BOT account");
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO user_device_tokens (user_id, token) VALUES (?, 'device-token-bot')", bot.id()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("user_device_tokens cannot reference BOT account");
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO e2ee_devices (id, user_id, public_key) VALUES (?, ?, ?)",
                UUID.randomUUID(), bot.id(), new byte[32]))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("e2ee_devices cannot reference BOT account");
        assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO bot_credential_operations
                    (owner_id, operation_id, operation, fingerprint, bot_id, generation)
                VALUES (?, ?, 'CREATE', ?, ?, 1)
                """, bot.id(), UUID.randomUUID(), new byte[32], bot.id()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("bot_credential_operations cannot reference BOT owner");

        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO conversation_members (conversation_id, user_id, role) VALUES (?, ?, 'MEMBER')",
                chat, bot.id()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("conversation_members_no_builtin_bots")
                .hasMessageContaining("BOT account");
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO contacts (owner_id, contact_user_id) VALUES (?, ?)", owner.id(), bot.id()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("contacts cannot reference BOT account");
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO contacts (owner_id, contact_user_id) VALUES (?, ?)", bot.id(), owner.id()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("contacts cannot reference BOT account");
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)", owner.id(), bot.id()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("user_blocks cannot reference BOT account");
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)", bot.id(), owner.id()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("user_blocks cannot reference BOT account");

        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO conversation_bots (conversation_id, bot_id, installed_by) VALUES (?, ?, ?)",
                chat, owner.id(), owner.id()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("BOT account");
        UUID unregisteredBot = createBotUser("Unregistered Bot");
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO conversation_bots (conversation_id, bot_id, installed_by) VALUES (?, ?, ?)",
                chat, unregisteredBot, owner.id()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("not a registered bot");
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO conversation_bots (conversation_id, bot_id, installed_by) VALUES (?, ?, ?)",
                chat, bot.id(), HELPER_ID))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("installed_by")
                .hasMessageContaining("HUMAN");

        jdbcTemplate.update(
                "INSERT INTO conversation_bots (conversation_id, bot_id, installed_by) VALUES (?, ?, ?)",
                chat, bot.id(), owner.id());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT installation_epoch FROM conversation_bots WHERE conversation_id = ? AND bot_id = ?",
                UUID.class, chat, bot.id())).isNotNull();
        jdbcTemplate.update("""
                INSERT INTO bot_credential_operations
                    (owner_id, operation_id, operation, fingerprint, bot_id, generation)
                VALUES (?, ?, 'CREATE', ?, ?, 1)
                """, owner.id(), UUID.randomUUID(), new byte[32], bot.id());

        // Suspended HUMANS retain the existing relationship policy; only
        // account_kind BOT is rejected by the SQL triggers.
        Actor suspended = newUser("Suspended Human");
        jdbcTemplate.update(
                "UPDATE users SET suspended_at = now(), suspended_reason = 'Policy check' WHERE id = ?",
                suspended.id());
        jdbcTemplate.update(
                "INSERT INTO conversation_members (conversation_id, user_id, role) VALUES (?, ?, 'MEMBER')",
                chat, suspended.id());
        jdbcTemplate.update(
                "INSERT INTO contacts (owner_id, contact_user_id) VALUES (?, ?)", owner.id(), suspended.id());
        jdbcTemplate.update(
                "INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)", owner.id(), suspended.id());
        assertThat(countRows("SELECT count(*) FROM conversation_members WHERE user_id = ?", suspended.id()))
                .isEqualTo(1);
    }

    // ------------------------------------------------ epochs and history FKs

    @Test
    void epochsRegenerateAndTombstoneRetainsHistoryAndFks() throws Exception {
        Actor owner = newUser("Owner");
        Actor member = newUser("Member");
        UUID chat = createGroup(owner, "History", member);

        UUID memberEpoch = jdbcTemplate.queryForObject(
                "SELECT membership_epoch FROM conversation_members WHERE conversation_id = ? AND user_id = ?",
                UUID.class, chat, member.id());
        jdbcTemplate.update(
                "UPDATE conversation_members SET role = 'ADMIN' WHERE conversation_id = ? AND user_id = ?",
                chat, member.id());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT membership_epoch FROM conversation_members WHERE conversation_id = ? AND user_id = ?",
                UUID.class, chat, member.id())).isEqualTo(memberEpoch);
        jdbcTemplate.update(
                "DELETE FROM conversation_members WHERE conversation_id = ? AND user_id = ?", chat, member.id());
        jdbcTemplate.update(
                "INSERT INTO conversation_members (conversation_id, user_id, role) VALUES (?, ?, 'MEMBER')",
                chat, member.id());
        UUID rejoinedEpoch = jdbcTemplate.queryForObject(
                "SELECT membership_epoch FROM conversation_members WHERE conversation_id = ? AND user_id = ?",
                UUID.class, chat, member.id());
        assertThat(rejoinedEpoch).isNotNull().isNotEqualTo(memberEpoch);

        DynamicBot bot = registerExternalBot(owner, "history_bot");
        jdbcTemplate.update(
                "INSERT INTO conversation_bots (conversation_id, bot_id, installed_by) VALUES (?, ?, ?)",
                chat, bot.id(), owner.id());
        UUID installationEpoch = jdbcTemplate.queryForObject(
                "SELECT installation_epoch FROM conversation_bots WHERE conversation_id = ? AND bot_id = ?",
                UUID.class, chat, bot.id());
        jdbcTemplate.update(
                "DELETE FROM conversation_bots WHERE conversation_id = ? AND bot_id = ?", chat, bot.id());
        jdbcTemplate.update(
                "INSERT INTO conversation_bots (conversation_id, bot_id, installed_by) VALUES (?, ?, ?)",
                chat, bot.id(), owner.id());
        UUID reinstalledEpoch = jdbcTemplate.queryForObject(
                "SELECT installation_epoch FROM conversation_bots WHERE conversation_id = ? AND bot_id = ?",
                UUID.class, chat, bot.id());
        assertThat(reinstalledEpoch).isNotNull().isNotEqualTo(installationEpoch);

        UUID botMessage = insertMessage(chat, bot.id(), "Bot history message");
        UUID humanMessage = insertMessage(chat, owner.id(), "Human source message");
        insertUpdate(bot.id(), 1L, humanMessage, chat, owner.id(), "READY",
                Instant.now().minusSeconds(30), Instant.now().plusSeconds(3600), null, null);

        jdbcTemplate.update("""
                UPDATE bots SET deleted_at = now(), enabled = FALSE, token_hash = NULL WHERE id = ?
                """, bot.id());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT deleted_at IS NOT NULL AND username = 'history_bot' FROM bots WHERE id = ?",
                Boolean.class, bot.id())).isTrue();
        assertThat(countRows("SELECT count(*) FROM messages WHERE conversation_id = ? AND type = 'TEXT'", chat))
                .isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT u.display_name FROM messages m JOIN users u ON u.id = m.sender_id WHERE m.id = ?
                """, String.class, botMessage)).isEqualTo("Bot history_bot");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT u.display_name FROM messages m JOIN users u ON u.id = m.sender_id WHERE m.id = ?
                """, String.class, humanMessage)).isEqualTo("Owner");
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id = ? AND source_message_id = ?",
                bot.id(), humanMessage)).isEqualTo(1);

        // The tombstone keeps the users/history FK parents; hard deletion is
        // still refused and duplicate source updates remain impossible.
        assertThatThrownBy(() -> jdbcTemplate.update("DELETE FROM users WHERE id = ?", bot.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertUpdate(bot.id(), 2L, humanMessage, chat, owner.id(), "READY",
                Instant.now().minusSeconds(30), Instant.now().plusSeconds(3600), null, null))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("bot_updates_source_unique");
    }

    // ---------------------------------------------- delivery counts/projection

    @Test
    void currentDeliveryProjectsRealCountsTtlLeaseAndModeWithoutSecrets() throws Exception {
        Actor owner = newUser("Owner");
        Actor member = newUser("Member");
        UUID chat = createGroup(owner, "Delivery", member);
        DynamicBot bot = registerExternalBot(owner, "delivery_bot");

        BotRegistryRepository.DeliverySnapshot empty = botRegistryRepository.currentDelivery(bot.id()).orElseThrow();
        assertThat(empty.mode()).isEqualTo("POLLING");
        assertThat(empty.url()).isNull();
        assertThat(empty.secretConfigured()).isFalse();
        assertThat(empty.pendingUpdateCount()).isZero();
        assertThat(empty.inFlightCount()).isZero();
        assertThat(empty.generation()).isZero();

        UUID source1 = insertMessage(chat, owner.id(), "pending ready");
        UUID source2 = insertMessage(chat, owner.id(), "pending expired");
        UUID source3 = insertMessage(chat, owner.id(), "in flight active");
        UUID source4 = insertMessage(chat, owner.id(), "claimed lease expired");
        UUID source5 = insertMessage(chat, owner.id(), "acked");
        UUID source6 = insertMessage(chat, owner.id(), "dropped");
        Instant now = Instant.now();
        insertUpdate(bot.id(), 1L, source1, chat, owner.id(), "READY",
                now.minusSeconds(30), now.plusSeconds(3600), null, null);
        insertUpdate(bot.id(), 2L, source2, chat, owner.id(), "READY",
                now.minusSeconds(7200), now.minusSeconds(3600), null, null);
        UUID activeLease = UUID.randomUUID();
        insertUpdate(bot.id(), 3L, source3, chat, owner.id(), "CLAIMED",
                now.minusSeconds(30), now.plusSeconds(3600), activeLease, now.plusSeconds(60));
        insertUpdate(bot.id(), 4L, source4, chat, owner.id(), "CLAIMED",
                now.minusSeconds(30), now.plusSeconds(3600), UUID.randomUUID(), now.minusSeconds(60));
        insertUpdate(bot.id(), 5L, source5, chat, owner.id(), "ACKED",
                now.minusSeconds(30), now.plusSeconds(3600), null, null);
        insertUpdate(bot.id(), 6L, source6, chat, owner.id(), "DROPPED",
                now.minusSeconds(30), now.plusSeconds(3600), null, null);

        BotRegistryRepository.DeliverySnapshot counted = botRegistryRepository.currentDelivery(bot.id()).orElseThrow();
        assertThat(counted.pendingUpdateCount()).isEqualTo(3);
        assertThat(counted.inFlightCount()).isEqualTo(1);

        jdbcTemplate.update("UPDATE bots SET delivery_generation = 3 WHERE id = ?", bot.id());
        jdbcTemplate.update("""
                UPDATE bot_dispatch_config
                SET mode = 'WEBHOOK', webhook_url = 'https://example.com/hook',
                    webhook_secret_ciphertext = ?, webhook_secret_nonce = ?, webhook_key_version = 1,
                    last_success_at = ?, last_error_at = ?, last_error_code = 'TIMEOUT',
                    next_retry_at = ?, updated_at = now()
                WHERE bot_id = ?
                """, new byte[]{1, 2, 3, 4}, new byte[12], Timestamp.from(now.minusSeconds(120)),
                Timestamp.from(now.minusSeconds(60)), Timestamp.from(now.plusSeconds(300)), bot.id());

        BotRegistryRepository.DeliverySnapshot webhook = botRegistryRepository.currentDelivery(bot.id()).orElseThrow();
        assertThat(webhook.mode()).isEqualTo("WEBHOOK");
        assertThat(webhook.url()).isEqualTo("https://example.com/hook");
        assertThat(webhook.secretConfigured()).isTrue();
        assertThat(webhook.generation()).isEqualTo(3);
        assertThat(webhook.lastErrorCode()).isEqualTo("TIMEOUT");
        assertThat(webhook.lastSuccessAt()).isNotNull();
        assertThat(webhook.nextRetryAt()).isNotNull();

        jdbcTemplate.update("""
                UPDATE bot_dispatch_config
                SET mode = 'POLLING', webhook_url = NULL, webhook_secret_ciphertext = NULL,
                    webhook_secret_nonce = NULL, webhook_key_version = NULL
                WHERE bot_id = ?
                """, bot.id());
        BotRegistryRepository.DeliverySnapshot polling = botRegistryRepository.currentDelivery(bot.id()).orElseThrow();
        assertThat(polling.mode()).isEqualTo("POLLING");
        assertThat(polling.url()).isNull();
        assertThat(polling.secretConfigured()).isFalse();
    }

    // ---------------------------------------------- registry identity bounds

    @Test
    void registryIdentityBoundsAndUniquenessAreEnforced() throws Exception {
        Actor owner = newUser("Owner");
        Actor member = newUser("Member");
        UUID chat = createGroup(owner, "Bounds", member);
        DynamicBot bot = registerExternalBot(owner, "bounds_bot");

        jdbcTemplate.update("UPDATE users SET display_name = ? WHERE id = ?", "n".repeat(60), bot.id());
        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE users SET display_name = ? WHERE id = ?", "n".repeat(61), bot.id()))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE bots SET username = 'renamed_bot' WHERE id = ?", bot.id()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("immutable");

        UUID duplicateBotUser = createBotUser("Duplicate Bot");
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO bots (id, owner_id, kind, username) VALUES (?, ?, 'EXTERNAL', 'bounds_bot')",
                duplicateBotUser, owner.id()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("bots_username_key");

        UUID invalidBotUser = createBotUser("Invalid Bot");
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO bots (id, owner_id, kind, username) VALUES (?, ?, 'EXTERNAL', 'Bad_Bot')",
                invalidBotUser, owner.id()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("bots_username_format");

        UUID botOwnedUser = createBotUser("Bot Owned");
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO bots (id, owner_id, kind, username) VALUES (?, ?, 'EXTERNAL', 'bot_owned_bot')",
                botOwnedUser, HELPER_ID))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("owner_id")
                .hasMessageContaining("HUMAN");

        UUID botRowForHuman = owner.id();
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO bots (id, kind, username) VALUES (?, 'BUILTIN', 'human_owned_bot')", botRowForHuman))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("BOT account");

        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE bots SET token_hash = ? WHERE id = ?", new byte[31], bot.id()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("bots_token_hash_length");
        jdbcTemplate.update("UPDATE bots SET token_hash = ? WHERE id = ?", new byte[32], bot.id());
        jdbcTemplate.update(
                "INSERT INTO conversation_bots (conversation_id, bot_id, installed_by) VALUES (?, ?, ?)",
                chat, bot.id(), owner.id());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT installation_epoch FROM conversation_bots WHERE conversation_id = ? AND bot_id = ?",
                UUID.class, chat, bot.id())).isNotNull();
    }

    // -------------------------------------------------------------- helpers

    private DynamicBot registerExternalBot(Actor owner, String username) {
        UUID id = createBotUser("Bot " + username);
        jdbcTemplate.update("""
                INSERT INTO bots (id, owner_id, kind, username, description, enabled)
                VALUES (?, ?, 'EXTERNAL', ?, 'Test bot', TRUE)
                """, id, owner.id(), username);
        jdbcTemplate.update("INSERT INTO bot_dispatch_config (bot_id, mode) VALUES (?, 'POLLING')", id);
        return new DynamicBot(id, owner.id(), username);
    }

    private UUID createBotUser(String displayName) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO users (id, display_name, show_presence, show_seen,
                                   suspended_at, suspended_reason, account_kind)
                VALUES (?, ?, FALSE, FALSE, now(), 'Bot identity', 'BOT')
                """, id, displayName);
        return id;
    }

    private UUID insertMessage(UUID chat, UUID sender, String content) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO messages (id, conversation_id, sender_id, client_message_id, type, content)
                VALUES (?, ?, ?, ?, 'TEXT', ?)
                """, id, chat, sender, UUID.randomUUID(), content);
        return id;
    }

    private void insertUpdate(UUID botId, long updateId, UUID sourceMessage, UUID chat, UUID sender,
                              String state, Instant createdAt, Instant expiresAt,
                              UUID leaseId, Instant leaseUntil) {
        jdbcTemplate.update("""
                INSERT INTO bot_updates (bot_id, update_id, source_message_id, conversation_id,
                    source_sender_id, source_revision, installation_epoch, requester_membership_epoch,
                    state, attempts, next_attempt_at, lease_id, lease_until, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?, 0, ?, ?, ?, 0, ?, ?, ?, ?, ?)
                """, botId, updateId, sourceMessage, chat, sender, UUID.randomUUID(), UUID.randomUUID(),
                state, Timestamp.from(createdAt),
                leaseId, leaseUntil == null ? null : Timestamp.from(leaseUntil),
                Timestamp.from(createdAt), Timestamp.from(expiresAt));
    }

    private static Flyway flyway(PostgresTestDatabase database, String target) {
        var configuration = Flyway.configure()
                .dataSource(database.jdbcUrl(), database.username(), database.password())
                .locations("classpath:db/migration");
        if (target != null) {
            configuration = configuration.target(target);
        }
        return configuration.load();
    }

    private static boolean tableExists(JdbcTemplate jdbc, String table) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT count(*) > 0 FROM information_schema.tables
                WHERE table_schema = 'public' AND table_name = ?
                """, Boolean.class, table));
    }

    private static boolean columnExists(JdbcTemplate jdbc, String table, String column) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT count(*) > 0 FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = ? AND column_name = ?
                """, Boolean.class, table, column));
    }

    private static boolean triggerExists(JdbcTemplate jdbc, String trigger) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT count(*) > 0
                FROM pg_trigger t
                JOIN pg_class c ON c.oid = t.tgrelid
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = 'public' AND NOT t.tgisinternal AND t.tgname = ?
                """, Boolean.class, trigger));
    }

    private static boolean constraintExists(JdbcTemplate jdbc, String table, String constraint) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT count(*) > 0
                FROM pg_constraint con
                JOIN pg_class c ON c.oid = con.conrelid
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = 'public' AND c.relname = ? AND con.conname = ?
                """, Boolean.class, table, constraint));
    }
}
