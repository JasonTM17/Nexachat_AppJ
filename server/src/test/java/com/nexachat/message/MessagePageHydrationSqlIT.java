package com.nexachat.message;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.testing.SqlStatementCounter;
import com.nexachat.testing.SqlStatementCounter.Measurement;
import com.nexachat.testing.SqlStatementCounterTestConfiguration;
import com.nexachat.testutil.FeatureItSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * SQL-count and wire-parity guards for message page sidecar hydration: one
 * statement loads attachments, reactions, mentions and E2EE rows for the page.
 */
@Import(SqlStatementCounterTestConfiguration.class)
public class MessagePageHydrationSqlIT extends FeatureItSupport {

    @Autowired
    private SqlStatementCounter sqlCounter;

    @Test
    public void plainTextHistoryPageUsesOneSidecarStatementAndKeepsResponseShape() throws Exception {
        Actor owner = newUser("Page owner");
        Actor peer = newUser("Page peer");
        UUID conversationId = openDirect(owner, peer);
        for (int index = 0; index < 5; index++) {
            sendText(conversationId, index % 2 == 0 ? owner : peer, "plain " + index)
                    .andExpect(status().isCreated());
        }
        getAs(owner, "/api/v1/users/me").andExpect(status().isOk());

        Measurement<MvcResult> plain = sqlCounter.measure(() ->
                mockMvc.perform(get("/api/v1/conversations/{id}/messages", conversationId)
                                .param("limit", "20")
                                .header("Authorization", bearer(owner)))
                        .andExpect(status().isOk())
                        .andReturn());

        // membership + page rows + one sidecar statement (was 6 with four sidecar queries).
        assertThat(plain.sqlExecutions()).isLessThanOrEqualTo(3);
        JsonNode items = json(plain.result()).path("items");
        assertThat(items.size()).isEqualTo(5);
        for (JsonNode item : items) {
            assertThat(item.path("content").asText()).startsWith("plain ");
            assertThat(item.path("attachments").isArray()).isTrue();
            assertThat(item.path("attachments").size()).isZero();
            assertThat(item.path("reactions").size()).isZero();
            assertThat(item.path("mentions").size()).isZero();
            assertThat(item.path("e2eeEnvelopes").isNull() || item.path("e2eeEnvelopes").isMissingNode()).isTrue();
        }
    }

    @Test
    public void pageSidecarsKeepAttachmentsReactionsMentionsE2eeAndReplyScope() throws Exception {
        Actor owner = newUser("Sidecar owner");
        Actor peer = newUser("Sidecar peer");
        UUID conversationId = openDirect(owner, peer);
        MvcResult rootCreated = sendText(conversationId, peer, "root message")
                .andExpect(status().isCreated()).andReturn();
        UUID rootId = UUID.fromString(json(rootCreated).get("id").asText());
        MvcResult replyCreated = mockMvc.perform(post("/api/v1/conversations/" + conversationId + "/messages")
                        .header("Authorization", bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "clientMessageId", UUID.randomUUID().toString(),
                                "type", "TEXT",
                                "content", "quoted reply",
                                "replyToId", rootId.toString()))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID replyId = UUID.fromString(json(replyCreated).get("id").asText());
        String storageKey = "attachments/page-it-" + UUID.randomUUID();
        UUID deviceId = UUID.randomUUID();
        String envelopes = "[{\"deviceId\":\"" + deviceId + "\",\"wrappedKey\":\"wrapped-key\"}]";
        jdbcTemplate.update("INSERT INTO message_reactions (message_id, user_id, emoji) VALUES (?, ?, ?)",
                rootId, owner.id(), "\uD83D\uDC4D");
        jdbcTemplate.update("""
                INSERT INTO message_mentions (message_id, conversation_id, user_id, mention_offset, mention_length)
                VALUES (?, ?, ?, ?, ?)
                """, replyId, conversationId, peer.id(), 0, 5);
        jdbcTemplate.update("""
                INSERT INTO message_attachments
                    (message_id, storage_key, original_name, mime_type, size_bytes, owner_id, created_at)
                VALUES (?, ?, ?, ?, ?, ?, now())
                """, replyId, storageKey, "spec.pdf", "application/pdf", 4321L, owner.id());
        jdbcTemplate.update(
                "UPDATE messages SET encryption = 'E2EE_V1', e2ee_envelopes = CAST(? AS jsonb) WHERE id = ?",
                envelopes, replyId);
        try {
            getAs(owner, "/api/v1/users/me").andExpect(status().isOk());

            Measurement<MvcResult> page = sqlCounter.measure(() ->
                    mockMvc.perform(get("/api/v1/conversations/{id}/messages", conversationId)
                                    .param("limit", "20")
                                    .header("Authorization", bearer(owner)))
                            .andExpect(status().isOk())
                            .andReturn());

            // membership + page rows + reply refs + one sidecar statement (was 7).
            assertThat(page.sqlExecutions()).isLessThanOrEqualTo(4);
            JsonNode items = json(page.result()).path("items");
            JsonNode root = findItem(items, rootId);
            JsonNode reply = findItem(items, replyId);
            assertThat(root).isNotNull();
            assertThat(reply).isNotNull();

            assertThat(root.path("reactions").size()).isEqualTo(1);
            assertThat(root.path("reactions").get(0).path("emoji").asText()).isEqualTo("\uD83D\uDC4D");
            assertThat(root.path("reactions").get(0).path("count").asLong()).isEqualTo(1);
            assertThat(root.path("reactions").get(0).path("byMe").asBoolean()).isTrue();
            assertThat(root.path("attachments").size()).isZero();
            assertThat(root.path("mentions").size()).isZero();

            assertThat(reply.path("replyTo").path("content").asText()).isEqualTo("root message");
            assertThat(reply.path("attachments").size()).isEqualTo(1);
            JsonNode attachment = reply.path("attachments").get(0);
            assertThat(attachment.path("url").asText()).isEqualTo("/api/v1/files/" + storageKey);
            assertThat(attachment.path("originalName").asText()).isEqualTo("spec.pdf");
            assertThat(attachment.path("mimeType").asText()).isEqualTo("application/pdf");
            assertThat(attachment.path("sizeBytes").asLong()).isEqualTo(4321L);
            assertThat(reply.path("mentions").size()).isEqualTo(1);
            assertThat(reply.path("mentions").get(0).path("userId").asText()).isEqualTo(peer.id().toString());
            assertThat(reply.path("mentions").get(0).path("offset").asInt()).isZero();
            assertThat(reply.path("mentions").get(0).path("length").asInt()).isEqualTo(5);
            assertThat(reply.path("encryption").asText()).isEqualTo("E2EE_V1");
            assertThat(reply.path("e2eeEnvelopes").size()).isEqualTo(1);
            assertThat(reply.path("e2eeEnvelopes").get(0).path("deviceId").asText())
                    .isEqualTo(deviceId.toString());
            assertThat(reply.path("e2eeEnvelopes").get(0).path("wrappedKey").asText()).isEqualTo("wrapped-key");
            assertThat(reply.path("reactions").size()).isZero();
        } finally {
            jdbcTemplate.update("DELETE FROM message_attachments WHERE storage_key = ?", storageKey);
        }
    }

    private static JsonNode findItem(JsonNode items, UUID id) {
        for (JsonNode item : items) {
            if (id.toString().equals(item.path("id").asText())) {
                return item;
            }
        }
        return null;
    }
}
