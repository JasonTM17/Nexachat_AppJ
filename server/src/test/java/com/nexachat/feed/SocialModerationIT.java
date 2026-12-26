package com.nexachat.feed;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.testutil.FeatureItSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.StreamSupport;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
@TestPropertySource(properties = "nexachat.notes.enabled=true")
public class SocialModerationIT extends FeatureItSupport {
    private static final String REVIEW = "/api/v1/admin/feed/reports";
    private static final String NOTES = "/api/v1/notes";
    private static final String FLAGS = "/api/v1/admin/social/settings/flags";
    private static final String EVIDENCE = "Synthetic note reported verbatim";

    @BeforeEach
    public void enableWeb() {
        enableSocialFeatures();
    }

    @Test
    public void noteReportingRequiresCurrentVisibilityAndReturnsNoEvidenceToTheReporter() throws Exception {
        Actor author = newUser("Note author");
        Actor mutual = newUser("Mutual friend");
        Actor outsider = newUser("Unrelated reader");
        Actor staff = withRole(newUser("Note moderator"), "MODERATOR");
        jdbcTemplate.update("INSERT INTO contacts (owner_id, contact_user_id) VALUES (?, ?), (?, ?)",
                author.id(), mutual.id(), mutual.id(), author.id());
        UUID note = note(author, "FRIENDS");
        UUID version = visibleVersion(mutual, note);

        mockMvc.perform(post("/api/v1/reports").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(payload("NOTE", note))))
                .andExpect(status().isUnauthorized());
        reportNote(author, note, version).andExpect(status().isNotFound());
        reportNote(outsider, note, version).andExpect(status().isNotFound());
        postAs(mutual, "/api/v1/reports", payload("NOTE", note)).andExpect(status().isBadRequest());
        var filed = json(reportNote(mutual, note, version).andExpect(status().isCreated()));
        assertThat(filed.hasNonNull("messageSnapshot")).isFalse();
        reportNote(mutual, note, version).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(filed.path("id").asText()));
        var mine = json(getAs(mutual, "/api/v1/reports/mine").andExpect(status().isOk())).path("items");
        assertThat(mine.get(0).hasNonNull("messageSnapshot")).isFalse();
        getAs(outsider, REVIEW + "?content=NOTE").andExpect(status().isForbidden());
        assertThat(queue(staff, "?content=NOTE").get(0).path("messageSnapshot").asText()).isEqualTo(EVIDENCE);
        assertThat(queue(staff, "").isEmpty()).isTrue();

        postAs(author, "/api/v1/users/" + mutual.id() + "/block", null).andExpect(status().isNoContent());
        reportNote(mutual, note, version).andExpect(status().isNotFound());
        putAs(author, NOTES + "/me", Map.of("noteId", note, "expectedRevision", 1,
                "text", "New publicly visible revision", "audience", "EVERYONE")).andExpect(status().isOk());
        UUID newVersion = visibleVersion(outsider, note);
        assertThat(newVersion).isNotEqualTo(version);
        reportNote(outsider, note, newVersion).andExpect(status().isCreated());

        jdbcTemplate.update("""
                UPDATE account_notes SET created_at = now() - interval '25 hours',
                    expires_at = now() - interval '1 hour' WHERE id = ?
                """, note);
        reportNote(outsider, note, newVersion).andExpect(status().isNotFound());
        assertThat(queue(staff, "?content=NOTE").get(0).path("targetDeleted").asBoolean()).isTrue();
        assertThat(countRows("SELECT count(*) FROM reports WHERE target_id = ?", note)).isEqualTo(2);
    }

    @Test
    public void reportCapturesOnlyTheViewedRevisionAndDedupeIsPerRevision() throws Exception {
        Actor author = newUser("Editing author");
        Actor reader = newUser("Reader");
        Actor moderator = withRole(newUser("Reviewer"), "MODERATOR");
        UUID note = note(author, "EVERYONE");
        UUID originalVersion = visibleVersion(reader, note);
        UUID originalReport = id(json(reportNote(reader, note, originalVersion).andExpect(status().isCreated())));
        String completeText = ("e" + "\u0301".repeat(8)).repeat(64);
        putAs(author, NOTES + "/me", Map.of("noteId", note, "expectedRevision", 1,
                "text", completeText, "audience", "EVERYONE")).andExpect(status().isOk());
        reportNote(reader, note, originalVersion).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("NOTE_CONFLICT"));
        assertThat(ids(queue(moderator, "?content=NOTE"))).containsExactly(originalReport);
        UUID nextVersion = visibleVersion(reader, note);
        assertThat(nextVersion).isNotEqualTo(originalVersion);
        UUID newReport = id(json(reportNote(reader, note, nextVersion).andExpect(status().isCreated())));
        assertThat(newReport).isNotEqualTo(originalReport);
        reportNote(reader, note, nextVersion).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(newReport.toString()));
        var items = queue(moderator, "?content=NOTE");
        assertThat(StreamSupport.stream(items.spliterator(), false)
                .filter(row -> newReport.equals(id(row))).findFirst().orElseThrow().path("messageSnapshot").asText())
                .isEqualTo(completeText);
        postAs(moderator, REVIEW + "/" + originalReport + "/note/hide", Map.of("reason", "Old version"))
                .andExpect(status().isConflict());
        postAs(moderator, REVIEW + "/" + newReport + "/note/hide", Map.of("reason", "Reviewed exact version"))
                .andExpect(status().isNoContent());
    }

    @Test
    public void noteModerationRequiresReasonAndScopeAndNeverActsOnAnEditedVersion() throws Exception {
        Actor author = newUser("Note author");
        Actor reader = newUser("Reader");
        Actor moderator = withRole(newUser("Reviewer"), "MODERATOR");
        UUID note = note(author, "EVERYONE");
        UUID version = visibleVersion(reader, note);
        UUID report = id(json(reportNote(reader, note, version).andExpect(status().isCreated())));
        String item = REVIEW + "/" + report;
        postAs(reader, item + "/note/hide", Map.of("reason", "test")).andExpect(status().isForbidden());
        postAs(moderator, item + "/note/hide", Map.of("reason", " ")).andExpect(status().isBadRequest());
        UUID legacy = UUID.randomUUID();
        UUID current = UUID.randomUUID();
        for (UUID notification : List.of(legacy, current)) {
            jdbcTemplate.update("""
                    INSERT INTO activity_notifications
                        (id, recipient_id, actor_id, kind, target_id, secondary_id, created_at, superseded)
                    VALUES (?, ?, ?, 'NOTE_REPLY', ?, ?, now(), ?)
                    """, notification, author.id(), reader.id(), UUID.randomUUID(), note, legacy.equals(notification));
        }
        postAs(moderator, item + "/note/hide", Map.of("reason", "Abuse confirmed")).andExpect(status().isNoContent());
        assertThat(countRows("SELECT count(*) FROM activity_notifications WHERE id = ?", legacy)).isOne();
        assertThat(countRows("SELECT count(*) FROM activity_notifications WHERE id = ?", current)).isZero();
        getAs(reader, NOTES).andExpect(jsonPath("$.notes").isEmpty());
        getAs(reader, "/api/social/v1/notes").andExpect(jsonPath("$.notes").isEmpty());
        reportNote(reader, note, version).andExpect(status().isNotFound());
        putAs(author, NOTES + "/me", Map.of("noteId", note, "expectedRevision", 1,
                "text", "Edit while hidden", "audience", "EVERYONE")).andExpect(status().isConflict());
        postAs(moderator, item + "/note/unhide", Map.of("reason", "Restored on review")).andExpect(status().isNoContent());
        getAs(reader, NOTES).andExpect(jsonPath("$.notes[0].id").value(note.toString()));

        putAs(author, NOTES + "/me", Map.of("noteId", note, "expectedRevision", 1,
                "text", "Personal update", "audience", "FRIENDS")).andExpect(status().isOk());
        assertThat(queue(moderator, "?content=NOTE").get(0).path("targetChanged").asBoolean()).isTrue();
        assertThat(queue(moderator, "?content=NOTE").get(0).hasNonNull("targetBody")).isFalse();
        postAs(moderator, item + "/note/hide", Map.of("reason", "Old report")).andExpect(status().isConflict());
        postAs(moderator, item + "/resolve", Map.of("status", "REVIEWED")).andExpect(status().isBadRequest());
        postAs(moderator, item + "/resolve", Map.of("status", "REVIEWED", "reason", "Reviewed evidence"))
                .andExpect(status().isNoContent());
        assertThat(countRows("SELECT count(*) FROM admin_audit_log WHERE action IN ('NOTE_REPORT_HIDE', 'NOTE_REPORT_UNHIDE') "
                + "AND reason IS NOT NULL")).isEqualTo(2);
        assertThat(countRows("SELECT count(*) FROM admin_audit_log WHERE action = 'FEED_REPORT_RESOLVE' AND reason IS NOT NULL"))
                .isEqualTo(1);
    }

    @Test
    public void clipReportClassificationAndAssignmentStayCorrectAcrossCompetingModerators() throws Exception {
        Actor uploader = newUser("Uploader");
        Actor reader = newUser("Reporter");
        Actor first = withRole(newUser("First moderator"), "MODERATOR");
        Actor second = withRole(newUser("Second moderator"), "MODERATOR");
        Actor admin = withRole(newUser("Admin"), "ADMIN");
        Actor inactive = withRole(newUser("Inactive moderator"), "MODERATOR");
        jdbcTemplate.update("UPDATE users SET suspended_at = now() WHERE id = ?", inactive.id());

        UUID clip = publish(uploader, upload(uploader));
        UUID clipReport = id(json(report(reader, "POST", clip).andExpect(status().isCreated())));
        UUID comment = id(json(postAs(uploader, "/api/v1/feed/posts/" + clip + "/comments",
                Map.of("clientCommentId", UUID.randomUUID(), "body", "Own sample comment")).andExpect(status().isCreated())));
        UUID commentReport = id(json(report(reader, "COMMENT", comment).andExpect(status().isCreated())));
        UUID textPost = publish(uploader, null);
        report(reader, "POST", textPost).andExpect(status().isCreated());
        assertThat(ids(queue(first, "?content=SHORT_VIDEO"))).containsExactlyInAnyOrder(clipReport, commentReport);
        getAs(reader, "/api/v1/admin/feed/assignees").andExpect(status().isForbidden());
        var staff = json(getAs(first, "/api/v1/admin/feed/assignees").andExpect(status().isOk()));
        assertThat(StreamSupport.stream(staff.spliterator(), false).map(row -> row.path("userId").asText()))
                .containsExactlyInAnyOrder(first.id().toString(), second.id().toString(), admin.id().toString());
        assign(reader, clipReport, first.id(), 0).andExpect(status().isForbidden());
        assign(first, clipReport, second.id(), 0).andExpect(status().isForbidden());
        assign(admin, clipReport, reader.id(), 0).andExpect(status().isBadRequest());
        assign(admin, clipReport, inactive.id(), 0).andExpect(status().isBadRequest());
        postAs(first, REVIEW + "/" + clipReport + "/note/hide", Map.of("reason", "not a note"))
                .andExpect(status().isNotFound());

        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var result = pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return assign(first, clipReport, first.id(), 0).andReturn().getResponse().getStatus();
            });
            var competing = pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return assign(second, clipReport, second.id(), 0).andReturn().getResponse().getStatus();
            });
            start.countDown();
            assertThat(List.of(result.get(15, TimeUnit.SECONDS), competing.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(204, 409);
        }
        Actor owner = ids(queue(first, "?content=SHORT_VIDEO&assignee=ME")).contains(clipReport) ? first : second;
        Actor other = owner == first ? second : first;
        patchAs(owner, REVIEW + "/" + clipReport + "/assignment", Map.of("expectedRevision", 1))
                .andExpect(status().isBadRequest());
        assign(other, clipReport, null, 1).andExpect(status().isForbidden());
        assign(owner, clipReport, null, 1).andExpect(status().isNoContent());
        assertThat(ids(queue(first, "?content=SHORT_VIDEO&assignee=UNASSIGNED")))
                .containsExactlyInAnyOrder(clipReport, commentReport);
        assign(admin, clipReport, first.id(), 2).andExpect(status().isNoContent());
        assertThat(ids(queue(admin, "?content=SHORT_VIDEO&assignee=" + first.id()))).containsExactly(clipReport);
        postAs(first, REVIEW + "/" + clipReport + "/resolve", Map.of("status", "REVIEWED"))
                .andExpect(status().isNoContent());
        assign(admin, clipReport, second.id(), 3).andExpect(status().isConflict());
        assertThat(countRows("SELECT count(*) FROM admin_audit_log WHERE action = 'FEED_REPORT_ASSIGN'")).isEqualTo(3);
    }

    @Test
    public void pauseBlocksPublishedShortClipOnBothAliasesAndMediaPathsWithoutDisablingUploads() throws Exception {
        Actor uploader = newUser("Author");
        Actor reader = newUser("Viewer");
        Actor moderator = withRole(newUser("Moderator"), "MODERATOR");
        Actor admin = withRole(newUser("Administrator"), "ADMIN");
        UUID asset = upload(uploader);
        UUID clip = publish(uploader, asset);
        UUID clipReport = id(json(report(reader, "POST", clip).andExpect(status().isCreated())));
        UUID legacyAsset = upload(uploader);
        jdbcTemplate.update("UPDATE public_images SET video_duration_ms = NULL WHERE id = ?", legacyAsset);
        UUID legacy = publish(uploader, legacyAsset);
        UUID text = publish(uploader, null);
        String key = jdbcTemplate.queryForObject("SELECT storage_key FROM public_images WHERE id = ?", String.class, asset);
        Map<String, Object> paused = Map.of("expectedRevision", 1, "webEnabled", true, "videoUploadsEnabled", true,
                "shortVideosVisible", false);
        patchAs(moderator, FLAGS, paused).andExpect(status().isForbidden());
        patchAsWithStepUp(admin, FLAGS, paused, "SOCIAL_SETTINGS").andExpect(status().isOk())
                .andExpect(jsonPath("$.shortVideosVisible").value(false));
        patchAsWithStepUp(admin, FLAGS, paused, "SOCIAL_SETTINGS").andExpect(status().isConflict());
        patchAsWithStepUp(admin, FLAGS, Map.of("expectedRevision", 2, "webEnabled", true, "videoUploadsEnabled", true),
                "SOCIAL_SETTINGS").andExpect(status().isOk()).andExpect(jsonPath("$.shortVideosVisible").value(false));
        mockMvc.perform(get("/api/social/v1/config")).andExpect(status().isOk())
                .andExpect(jsonPath("$.shortVideosVisible").value(false))
                .andExpect(jsonPath("$.videoUploadsEnabled").value(true)).andExpect(header().string("Cache-Control", containsString("no-store")));
        for (String alias : List.of("/api/v1/feed", "/api/social/v1")) {
            assertThat(ids(json(getAs(reader, alias + "/posts").andExpect(status().isOk())).path("items")))
                    .containsExactlyInAnyOrder(text, legacy);
            getAs(reader, alias + "/posts?media=SHORT_VIDEO").andExpect(jsonPath("$.items").isEmpty());
            getAs(reader, alias + "/posts/" + clip).andExpect(status().isNotFound());
            getAs(reader, alias + "/posts/" + clip + "/comments").andExpect(status().isNotFound());
            getAs(uploader, alias + "/videos/" + asset).andExpect(status().isNotFound());
            mockMvc.perform(get(alias + "/videos/" + asset).header(HttpHeaders.AUTHORIZATION, bearer(reader))
                    .header(HttpHeaders.RANGE, "bytes=0-3")).andExpect(status().isNotFound());
        }
        getAs(reader, "/api/v1/files/" + key).andExpect(status().isNotFound());
        postAsWithStepUp(moderator, REVIEW + "/" + clipReport + "/video", null, "CONTENT_REVEAL")
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")));
        Actor anotherUploader = newUser("Second author");
        UUID second = publish(anotherUploader, upload(anotherUploader));
        getAs(reader, "/api/v1/feed/posts/" + second).andExpect(status().isNotFound());
        patchAsWithStepUp(admin, FLAGS, Map.of("expectedRevision", 3, "webEnabled", true, "videoUploadsEnabled", true,
                "shortVideosVisible", true), "SOCIAL_SETTINGS").andExpect(status().isOk());
        assertThat(ids(json(getAs(reader, "/api/v1/feed/posts?media=SHORT_VIDEO")
                .andExpect(status().isOk())).path("items"))).containsExactlyInAnyOrder(clip, second);
        mockMvc.perform(get("/api/v1/feed/videos/" + asset).header(HttpHeaders.AUTHORIZATION, bearer(reader))
                .header(HttpHeaders.RANGE, "bytes=0-3")).andExpect(status().isPartialContent())
                .andExpect(header().string("Cache-Control", containsString("max-age=604800")));
    }

    private UUID note(Actor author, String audience) throws Exception {
        return id(json(putAs(author, NOTES + "/me", Map.of("text", EVIDENCE, "audience", audience))
                .andExpect(status().isOk())));
    }

    private static Map<String, Object> payload(String target, UUID id) {
        return Map.of("targetType", target, "targetId", id, "reason", "HARASSMENT");
    }

    private ResultActions report(Actor actor, String target, UUID id) throws Exception {
        return postAs(actor, "/api/v1/reports", payload(target, id));
    }

    private ResultActions reportNote(Actor actor, UUID id, UUID version) throws Exception {
        return postAs(actor, "/api/v1/reports", Map.of("targetType", "NOTE", "targetId", id,
                "expectedNoteVersion", version, "reason", "HARASSMENT"));
    }

    private UUID visibleVersion(Actor actor, UUID noteId) throws Exception {
        var notes = json(getAs(actor, NOTES).andExpect(status().isOk())).path("notes");
        return UUID.fromString(StreamSupport.stream(notes.spliterator(), false)
                .filter(row -> noteId.equals(id(row))).findFirst().orElseThrow().path("reportVersion").asText());
    }

    private JsonNode queue(Actor staff, String query) throws Exception {
        return json(getAs(staff, REVIEW + query).andExpect(status().isOk())).path("items");
    }

    private static UUID id(JsonNode row) {
        return UUID.fromString(row.path("id").asText());
    }

    private static List<UUID> ids(JsonNode items) {
        return StreamSupport.stream(items.spliterator(), false).map(SocialModerationIT::id).toList();
    }

    private ResultActions assign(Actor actor, UUID report, UUID assignee, long revision) throws Exception {
        Map<String, Object> payload = new HashMap<>();
        payload.put("assigneeId", assignee);
        payload.put("expectedRevision", revision);
        return patchAs(actor, REVIEW + "/" + report + "/assignment", payload);
    }

    private UUID publish(Actor actor, UUID video) throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("body", "QA Social post", "clientPostId", UUID.randomUUID()));
        if (video != null) {
            body.put("videoId", video);
        }
        return id(json(postAs(actor, "/api/v1/feed/posts", body).andExpect(status().isCreated())));
    }

    private UUID upload(Actor actor) throws Exception {
        try (var video = getClass().getResourceAsStream("/fixtures/feed_video_h264_64x48.mp4")) {
            assertThat(video).isNotNull();
            return UUID.fromString(json(mockMvc.perform(multipart("/api/v1/feed/videos")
                    .file(new MockMultipartFile("file", "clip.mp4", "video/mp4", video))
                    .header(HttpHeaders.AUTHORIZATION, bearer(actor)))
                    .andExpect(status().isCreated())).path("videoId").asText());
        }
    }
}
