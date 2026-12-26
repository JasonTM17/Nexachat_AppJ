package com.nexachat.attachment;

import com.nexachat.attachment.service.StorageService;
import com.nexachat.attachment.support.AvatarUrlPolicy;
import com.nexachat.attachment.support.MediaResponseHelper;
import com.nexachat.testutil.FeatureItSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * SQL-count regression for SRV-3: the raw {@code /api/v1/files/**} path must
 * touch no authZ table for server-generated avatar keys (full GET, {@code ?w}
 * variant and 304 included), and at most one projection query (plus the
 * membership checks the rule actually needs) for attachment keys.
 *
 * <p>Every JDBC statement prepared on the request thread is recorded through a
 * test-only {@link DataSource} wrapper, so both Hibernate/JPA queries and
 * JdbcTemplate feed queries are counted. Actors are warmed once so the JWT
 * validity lookup is served from its cache and does not add noise.</p>
 */
@Import(FileAuthzQueryBudgetIT.SqlCountingConfiguration.class)
public class FileAuthzQueryBudgetIT extends FeatureItSupport {

    private static final byte[] PNG_BYTES = hex("89504E470D0A1A0A0000000D4948445200000010000000100806000000");

    @Test
    public void avatarFullVariantAnd304IssueZeroSqlStatements() throws Exception {
        Actor viewer = newUser("Avatar viewer");
        warm(viewer);
        byte[] jpeg = AvatarVariantFixtures.jpeg(640, 640);
        StorageService.StoredFile stored = storageService.store("avatars", "avatar.jpg", "image/jpeg", jpeg);
        String key = stored.storageKey();
        assertThat(AvatarUrlPolicy.isServerGeneratedAvatarStorageKey(key)).isTrue();
        String fullEtag = MediaResponseHelper.strongEtagForStorageKey(key);
        String variantEtag = "\"" + key + "-w160-v1\"";

        // Full-size GET.
        clearSql();
        mockMvc.perform(get("/api/v1/files/" + key).header(HttpHeaders.AUTHORIZATION, bearer(viewer)))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", fullEtag))
                .andExpect(header().string("Cache-Control",
                        "max-age=604800, private, immutable"));
        assertThat(recordedSql()).as("avatar full GET SQL").isEmpty();

        // Conditional GET → 304.
        clearSql();
        mockMvc.perform(get("/api/v1/files/" + key)
                        .header(HttpHeaders.AUTHORIZATION, bearer(viewer))
                        .header(HttpHeaders.IF_NONE_MATCH, fullEtag))
                .andExpect(status().isNotModified())
                .andExpect(header().string("ETag", fullEtag))
                .andExpect(header().string("Cache-Control",
                        "max-age=604800, private, immutable"));
        assertThat(recordedSql()).as("avatar full 304 SQL").isEmpty();

        // On-demand 160w variant (render then cache hit), then variant 304.
        clearSql();
        mockMvc.perform(get("/api/v1/files/" + key + "?w=160")
                        .header(HttpHeaders.AUTHORIZATION, bearer(viewer)))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/jpeg"))
                .andExpect(header().string("ETag", variantEtag))
                .andExpect(header().string("Cache-Control",
                        "max-age=604800, private, immutable"));
        assertThat(recordedSql()).as("avatar variant render SQL").isEmpty();

        clearSql();
        mockMvc.perform(get("/api/v1/files/" + key + "?w=160")
                        .header(HttpHeaders.AUTHORIZATION, bearer(viewer)))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", variantEtag));
        assertThat(recordedSql()).as("avatar variant cache-hit SQL").isEmpty();

        clearSql();
        mockMvc.perform(get("/api/v1/files/" + key + "?w=160")
                        .header(HttpHeaders.AUTHORIZATION, bearer(viewer))
                        .header(HttpHeaders.IF_NONE_MATCH, variantEtag))
                .andExpect(status().isNotModified())
                .andExpect(header().string("ETag", variantEtag));
        assertThat(recordedSql()).as("avatar variant 304 SQL").isEmpty();
    }

    @Test
    public void attachmentOwnerMemberAndNonMemberQueryBudgets() throws Exception {
        Actor owner = newUser("Attachment owner");
        Actor member = newUser("Attachment member");
        Actor outsider = newUser("Attachment outsider");
        warm(owner);
        warm(member);
        warm(outsider);
        UUID conversationId = openDirect(owner, member);
        JsonNodeRef boundUpload = uploadAttachmentWithMetadata(owner);
        sendImage(conversationId, owner, boundUpload.id());
        String url = boundUpload.url();

        // Owner: one projection query, no membership lookup.
        clearSql();
        MvcResult ownerGet = mockMvc.perform(get(url).header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/png"))
                .andExpect(header().string("Cache-Control",
                        "max-age=604800, private, immutable"))
                .andReturn();
        List<String> ownerSql = recordedSql();
        assertThat(ownerSql).as("attachment owner SQL").hasSize(1);
        assertThat(countMatching(ownerSql, "message_attachments")).isEqualTo(1);
        String etag = ownerGet.getResponse().getHeader("ETag");
        assertThat(etag).isNotBlank();

        // Owner revalidation: still exactly one metadata query, no storage read.
        clearSql();
        mockMvc.perform(get(url)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .header(HttpHeaders.IF_NONE_MATCH, etag))
                .andExpect(status().isNotModified())
                .andExpect(header().string("ETag", etag));
        assertThat(recordedSql()).as("attachment owner 304 SQL").hasSize(1);

        // Bound conversation member: projection + admitted-at membership = 2.
        clearSql();
        mockMvc.perform(get(url).header(HttpHeaders.AUTHORIZATION, bearer(member)))
                .andExpect(status().isOk());
        List<String> memberSql = recordedSql();
        assertThat(memberSql).as("attachment member SQL").hasSize(2);
        assertThat(countMatching(memberSql, "message_attachments")).isEqualTo(1);
        assertThat(countMatching(memberSql, "conversation_members")).isEqualTo(1);

        // Non-member: projection + membership miss + group-avatar fallback = 3.
        clearSql();
        mockMvc.perform(get(url).header(HttpHeaders.AUTHORIZATION, bearer(outsider)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_MEMBER"));
        List<String> outsiderSql = recordedSql();
        assertThat(outsiderSql).as("attachment non-member SQL").hasSize(3);
        assertThat(countMatching(outsiderSql, "message_attachments")).isEqualTo(1);
        assertThat(countMatching(outsiderSql, "conversation_members")).isEqualTo(2);

        // Unbound upload is owner-only and still costs one query.
        String unboundUrl = uploadAttachment(owner);
        clearSql();
        mockMvc.perform(get(unboundUrl).header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk());
        assertThat(recordedSql()).as("unbound attachment owner SQL").hasSize(1);
        clearSql();
        mockMvc.perform(get(unboundUrl).header(HttpHeaders.AUTHORIZATION, bearer(member)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_MEMBER"));
        List<String> unboundDeniedSql = recordedSql();
        assertThat(unboundDeniedSql).as("unbound attachment non-owner SQL").hasSize(2);
        assertThat(countMatching(unboundDeniedSql, "message_attachments")).isEqualTo(1);

        // Unknown prefix fails closed with zero SQL; missing attachment row costs one lookup.
        clearSql();
        mockMvc.perform(get("/api/v1/files/other/secret.bin")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("FILE_NOT_FOUND"));
        assertThat(recordedSql()).as("unknown prefix SQL").isEmpty();

        clearSql();
        mockMvc.perform(get("/api/v1/files/attachments/" + UUID.randomUUID() + ".png")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("FILE_NOT_FOUND"));
        List<String> missingRowSql = recordedSql();
        assertThat(missingRowSql).as("missing attachment row SQL").hasSize(1);
        assertThat(countMatching(missingRowSql, "message_attachments")).isEqualTo(1);

        // Hand-placed avatar keys keep the fail-closed attachment lookup (non-policy name → no-store path).
        clearSql();
        mockMvc.perform(get("/api/v1/files/avatars/legacy.png")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isNotFound());
        List<String> legacyAvatarSql = recordedSql();
        assertThat(legacyAvatarSql).as("hand-placed avatar SQL").hasSize(1);
        assertThat(countMatching(legacyAvatarSql, "message_attachments")).isEqualTo(1);
    }

    @Test
    public void deletedExpiredAndPeerSuppressedAttachmentsFailClosedWithOneQuery() throws Exception {
        Actor owner = newUser("Suppression owner");
        Actor member = newUser("Suppression member");
        warm(owner);
        warm(member);
        UUID conversationId = openDirect(owner, member);
        JsonNodeRef uploaded = uploadAttachmentWithMetadata(owner);
        sendImage(conversationId, owner, uploaded.id());
        UUID messageId = UUID.fromString(jdbcTemplate.queryForObject(
                "SELECT message_id::text FROM message_attachments WHERE id = ?", String.class, uploaded.id()));

        // Peer-suppressed: non-owner member gets ATTACHMENT_NOT_FOUND from the
        // projection alone (no membership lookup); the owner still reads it.
        jdbcTemplate.update("UPDATE messages SET peer_suppressed = true WHERE id = ?", messageId);
        clearSql();
        mockMvc.perform(get(uploaded.url()).header(HttpHeaders.AUTHORIZATION, bearer(member)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("ATTACHMENT_NOT_FOUND"));
        List<String> suppressedSql = recordedSql();
        assertThat(suppressedSql).hasSize(1);
        assertThat(countMatching(suppressedSql, "message_attachments")).isEqualTo(1);

        clearSql();
        mockMvc.perform(get(uploaded.url()).header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk());
        assertThat(recordedSql()).hasSize(1);
        jdbcTemplate.update("UPDATE messages SET peer_suppressed = false WHERE id = ?", messageId);

        // Expired disappearing message stops serving immediately.
        jdbcTemplate.update("UPDATE messages SET expires_at = now() - interval '1 minute' WHERE id = ?", messageId);
        for (Actor actor : List.of(owner, member)) {
            clearSql();
            mockMvc.perform(get(uploaded.url()).header(HttpHeaders.AUTHORIZATION, bearer(actor)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error.code").value("ATTACHMENT_NOT_FOUND"));
            assertThat(recordedSql()).as("expired attachment SQL for %s", actor.name()).hasSize(1);
        }
        jdbcTemplate.update("UPDATE messages SET expires_at = NULL WHERE id = ?", messageId);

        // Deleted message attachment fails closed with the same code.
        jdbcTemplate.update("UPDATE messages SET deleted_at = now() WHERE id = ?", messageId);
        for (Actor actor : List.of(owner, member)) {
            clearSql();
            mockMvc.perform(get(uploaded.url()).header(HttpHeaders.AUTHORIZATION, bearer(actor)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error.code").value("ATTACHMENT_NOT_FOUND"));
            assertThat(recordedSql()).as("deleted attachment SQL for %s", actor.name()).hasSize(1);
        }
    }

    @Test
    public void groupAvatarFallbackForLaterMemberCostsThreeQueries() throws Exception {
        Actor owner = newUser("Group owner");
        Actor member = newUser("Group member");
        Actor lateMember = newUser("Group late member");
        Actor roster = newUser("Group roster");
        warm(owner);
        warm(member);
        warm(lateMember);
        UUID avatarGroup = createGroup(owner, "Avatar host", member, roster);
        JsonNodeRef uploaded = uploadAttachmentWithMetadata(owner);
        String url = uploaded.url();
        sendImage(avatarGroup, owner, uploaded.id());
        mockMvc.perform(patch("/api/v1/conversations/" + avatarGroup)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("avatarUrl", url + "?v=1"))))
                .andExpect(status().isOk());
        // The late member joins only after the message that owns the avatar was sent.
        postAs(owner, "/api/v1/conversations/" + avatarGroup + "/members",
                Map.of("userIds", List.of(lateMember.id())))
                .andExpect(status().isNoContent());

        // Member present when the message was sent: projection + admitted-at = 2.
        clearSql();
        mockMvc.perform(get(url).header(HttpHeaders.AUTHORIZATION, bearer(member)))
                .andExpect(status().isOk());
        List<String> memberSql = recordedSql();
        assertThat(memberSql).hasSize(2);
        assertThat(countMatching(memberSql, "message_attachments")).isEqualTo(1);
        assertThat(countMatching(memberSql, "conversation_members")).isEqualTo(1);

        // Late member not admitted at send time: projection + admitted-at miss
        // + group-avatar fallback grant = 3 queries, still 200.
        clearSql();
        mockMvc.perform(get(url).header(HttpHeaders.AUTHORIZATION, bearer(lateMember)))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/png"));
        List<String> lateSql = recordedSql();
        assertThat(lateSql).hasSize(3);
        assertThat(countMatching(lateSql, "message_attachments")).isEqualTo(1);
        assertThat(countMatching(lateSql, "conversation_members")).isEqualTo(2);
    }

    @Test
    public void feedStorageKeySkipsAttachmentLookupAndUsesFeedRule() throws Exception {
        enableSocialFeatures();
        Actor owner = newUser("Feed owner");
        Actor reader = newUser("Feed reader");
        warm(owner);
        warm(reader);
        byte[] jpeg = AvatarVariantFixtures.jpeg(320, 240);
        MvcResult upload = mockMvc.perform(multipart("/api/v1/feed/images")
                        .file(new MockMultipartFile("file", "feed.jpg", "image/jpeg", jpeg))
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isCreated())
                .andReturn();
        String imageId = json(upload).get("imageId").asText();
        String storageKey = jdbcTemplate.queryForObject(
                "SELECT storage_key FROM public_images WHERE id = ?::uuid", String.class, imageId);
        assertThat(storageKey).startsWith("feed/");

        clearSql();
        mockMvc.perform(get("/api/v1/files/" + storageKey)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk());
        List<String> ownerSql = recordedSql();
        assertThat(countMatching(ownerSql, "message_attachments")).isZero();
        assertThat(countMatching(ownerSql, "public_images")).isEqualTo(2);
        assertThat(ownerSql).hasSize(2);

        // Another authenticated user: feed rule denies (owner-only unbound),
        // still without touching message_attachments.
        clearSql();
        mockMvc.perform(get("/api/v1/files/" + storageKey)
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("FILE_NOT_FOUND"));
        List<String> readerSql = recordedSql();
        assertThat(countMatching(readerSql, "message_attachments")).isZero();
        assertThat(countMatching(readerSql, "public_images")).isEqualTo(1);
    }

    // ------------------------------------------------------------- helpers

    @Autowired
    private StorageService storageService;

    private record JsonNodeRef(String url, UUID id) {
    }

    private String uploadAttachment(Actor actor) throws Exception {
        return uploadAttachmentWithMetadata(actor).url();
    }

    private JsonNodeRef uploadAttachmentWithMetadata(Actor actor) throws Exception {
        MvcResult result = mockMvc.perform(multipart("/api/v1/attachments")
                        .file(new MockMultipartFile("file", "photo.png", "image/png", PNG_BYTES))
                        .header(HttpHeaders.AUTHORIZATION, bearer(actor)))
                .andExpect(status().isCreated())
                .andReturn();
        var body = json(result);
        return new JsonNodeRef(body.get("url").asText(), UUID.fromString(body.get("id").asText()));
    }

    private void sendImage(UUID conversationId, Actor sender, UUID attachmentId) throws Exception {
        postAs(sender, "/api/v1/conversations/" + conversationId + "/messages",
                Map.of("clientMessageId", UUID.randomUUID().toString(),
                        "type", "IMAGE",
                        "attachmentIds", List.of(attachmentId.toString())))
                .andExpect(status().isCreated());
    }

    /** Warms the JWT validity cache so measured requests carry only path queries. */
    private void warm(Actor actor) throws Exception {
        getAs(actor, "/api/v1/files/avatars/warm-" + UUID.randomUUID() + ".png");
    }

    private static void clearSql() {
        SqlRecorder.clear();
    }

    private static List<String> recordedSql() {
        return SqlRecorder.statements();
    }

    private static long countMatching(List<String> statements, String fragment) {
        return statements.stream()
                .map(sql -> sql.toLowerCase(Locale.ROOT))
                .filter(sql -> sql.contains(fragment))
                .count();
    }

    private static byte[] hex(String hex) {
        int length = hex.length();
        byte[] out = new byte[length / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    /** Thread-local statement log filled by the wrapped DataSource. */
    static final class SqlRecorder {
        private static final ThreadLocal<List<String>> STATEMENTS = ThreadLocal.withInitial(ArrayList::new);

        private SqlRecorder() {
        }

        static void clear() {
            STATEMENTS.get().clear();
        }

        static List<String> statements() {
            return List.copyOf(STATEMENTS.get());
        }

        static void record(String sql) {
            STATEMENTS.get().add(sql);
        }
    }

    /** Counts every PreparedStatement/CreateStatement prepared on the request thread. */
    static final class RecordingDataSource extends DelegatingDataSource {
        RecordingDataSource(DataSource target) {
            super(target);
        }

        @Override
        public Connection getConnection() throws SQLException {
            return wrap(super.getConnection());
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return wrap(super.getConnection(username, password));
        }

        private static Connection wrap(Connection connection) {
            return (Connection) Proxy.newProxyInstance(
                    Connection.class.getClassLoader(),
                    new Class<?>[] {Connection.class},
                    (proxy, method, args) -> {
                        String name = method.getName();
                        if ("equals".equals(name)) {
                            return proxy == args[0];
                        }
                        if ("hashCode".equals(name)) {
                            return System.identityHashCode(proxy);
                        }
                        if ("toString".equals(name)) {
                            return "RecordingConnection";
                        }
                        if ("prepareStatement".equals(name) && args != null
                                && args.length > 0 && args[0] instanceof String sql) {
                            SqlRecorder.record(sql);
                        } else if ("createStatement".equals(name)) {
                            SqlRecorder.record("createStatement");
                        }
                        try {
                            return method.invoke(connection, args);
                        } catch (InvocationTargetException failure) {
                            throw failure.getCause();
                        }
                    });
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    public static class SqlCountingConfiguration {
        @Bean
        public static BeanPostProcessor sqlRecordingDataSourcePostProcessor() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    if (bean instanceof DataSource dataSource && !(bean instanceof RecordingDataSource)) {
                        return new RecordingDataSource(dataSource);
                    }
                    return bean;
                }
            };
        }
    }
}
