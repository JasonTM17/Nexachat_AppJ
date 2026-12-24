package com.nexachat.notes;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.testutil.FeatureItSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
public class NotesImageVariantIT extends FeatureItSupport {

    private static final String NOTES = "/api/v1/notes";
    private static final String SOCIAL_NOTES = "/api/social/v1/notes";

    @BeforeEach
    public void enableNotesOnWebSocial() {
        enableSocialFeatures();
    }

    @Test
    public void jpegVariantsResizeAcrossAliasesHonorValidatorsAndKeepNoStore() throws Exception {
        Actor author = newUser("Variant Author");
        Actor friend = newUser("Variant Friend");
        Actor stranger = newUser("Variant Stranger");
        becomeFriends(author, friend);
        String noteId = publish(author, NOTES, "FRIENDS");
        byte[] original = NotesImageVariantFixtures.jpeg(1080, 1350);
        JsonNode attached = attach(author, NOTES, "note.jpg", "image/jpeg", original);
        String imageUrl = attached.path("imageUrl").asText();
        assertThat(imageUrl).isEqualTo(NOTES + "/" + noteId + "/image?v=2");

        // 320 card variant through the Android alias.
        MvcResult card = getAs(friend, NOTES + "/" + noteId + "/image?v=2&w=320")
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/jpeg"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, not(containsString("max-age"))))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, "inline"))
                .andReturn();
        String etag320 = card.getResponse().getHeader("ETag");
        assertThat(etag320).startsWith("\"notes/").endsWith("-w320-v1\"");
        byte[] cardBytes = card.getResponse().getContentAsByteArray();
        assertThat(card.getResponse().getContentLength()).isEqualTo(cardBytes.length);
        assertThat(card.getResponse().getHeader("ETag")).isEqualTo(etag320);
        assertThat(cardBytes.length).isLessThan(original.length);
        BufferedImage cardImage = NotesImageVariantFixtures.decode(cardBytes);
        assertThat(cardImage.getWidth()).isEqualTo(320);
        assertThat(cardImage.getHeight()).isEqualTo(400);

        // 640 dialog variant through the Web Social alias.
        MvcResult dialog = getAs(friend, SOCIAL_NOTES + "/" + noteId + "/image?v=2&w=640")
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/jpeg"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn();
        String etag640 = dialog.getResponse().getHeader("ETag");
        assertThat(etag640).startsWith("\"notes/").endsWith("-w640-v1\"").isNotEqualTo(etag320);
        BufferedImage dialogImage = NotesImageVariantFixtures.decode(dialog.getResponse().getContentAsByteArray());
        assertThat(dialogImage.getWidth()).isEqualTo(640);
        assertThat(dialogImage.getHeight()).isEqualTo(800);

        // Matching validators return 304 with the same validator and privacy headers, zero body.
        for (String validator : List.of(etag640, "W/" + etag640, "\"other\", " + etag640, "*")) {
            MvcResult notModified = getWithValidator(friend,
                    SOCIAL_NOTES + "/" + noteId + "/image?v=2&w=640", validator)
                    .andExpect(status().isNotModified())
                    .andExpect(header().string("ETag", etag640))
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                    .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                    .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, "inline"))
                    .andReturn();
            assertThat(notModified.getResponse().getContentAsByteArray()).isEmpty();
            assertThat(notModified.getResponse().getContentLength()).isLessThanOrEqualTo(0);
        }
        // A different validator still renders the variant.
        MvcResult mismatch = getWithValidator(friend, NOTES + "/" + noteId + "/image?v=2&w=320",
                "\"notes/other.jpg-w320-v1\"")
                .andExpect(status().isOk())
                .andReturn();
        assertThat(mismatch.getResponse().getHeader("ETag")).isEqualTo(etag320);
        assertThat(mismatch.getResponse().getContentAsByteArray()).isEqualTo(cardBytes);

        // 960 is the largest allowlisted variant. A cold-cache wildcard `*`
        // renders first and returns 304 with the real variant ETag, never a
        // fabricated validator.
        MvcResult wildcard960 = getWithValidator(friend, NOTES + "/" + noteId + "/image?v=2&w=960", "*")
                .andExpect(status().isNotModified())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andReturn();
        String etag960 = wildcard960.getResponse().getHeader("ETag");
        assertThat(etag960).startsWith("\"notes/").endsWith("-w960-v1\"").isNotEqualTo(etag640);
        assertThat(wildcard960.getResponse().getContentAsByteArray()).isEmpty();
        BufferedImage large = NotesImageVariantFixtures.decode(getAs(friend,
                NOTES + "/" + noteId + "/image?v=2&w=960")
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", etag960))
                .andReturn().getResponse().getContentAsByteArray());
        assertThat(large.getWidth()).isEqualTo(960);
        assertThat(large.getHeight()).isEqualTo(1200);

        // The author can read their own variant too.
        getAs(author, NOTES + "/" + noteId + "/image?v=2&w=320").andExpect(status().isOk());

        // Invalid widths are rejected with the allowlist message.
        for (String invalid : List.of("0", "-320", "160", "480", "641", "1080", "320px", "abc")) {
            getAs(friend, NOTES + "/" + noteId + "/image?v=2&w=" + invalid)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.error.message").value(containsString("320, 640, 960")));
        }

        // Missing or blank w keeps the existing full-size response semantics.
        for (String query : List.of("?v=2", "?v=2&w=")) {
            MvcResult full = getAs(friend, NOTES + "/" + noteId + "/image" + query)
                    .andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/jpeg"))
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                    .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                    .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, "inline"))
                    .andReturn();
            assertThat(full.getResponse().getHeader("ETag")).isNull();
            assertThat(full.getResponse().getContentAsByteArray()).isEqualTo(original);
        }
        MvcResult blankWidth = mockMvc.perform(get(NOTES + "/" + noteId + "/image")
                        .param("v", "2").param("w", "   ")
                        .header(HttpHeaders.AUTHORIZATION, bearer(friend)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/jpeg"))
                .andReturn();
        assertThat(blankWidth.getResponse().getHeader("ETag")).isNull();
        assertThat(blankWidth.getResponse().getContentAsByteArray()).isEqualTo(original);

        // Authentication and non-disclosing visibility rules are unchanged for variant requests.
        mockMvc.perform(get(NOTES + "/" + noteId + "/image?v=2&w=320"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get(SOCIAL_NOTES + "/" + noteId + "/image?v=2&w=320"))
                .andExpect(status().isUnauthorized());
        for (String alias : List.of(NOTES, SOCIAL_NOTES)) {
            getAs(stranger, alias + "/" + noteId + "/image?v=2&w=320")
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error.code").value("NOTE_UNAVAILABLE"));
            getWithValidator(stranger, alias + "/" + noteId + "/image?v=2&w=320", etag320)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error.code").value("NOTE_UNAVAILABLE"));
        }
    }

    @Test
    public void pngWebpNarrowAndCorruptSourcesResizeOrFallBackWithoutRegressing() throws Exception {
        Actor author = newUser("Fallback Author");
        Actor friend = newUser("Fallback Friend");
        becomeFriends(author, friend);
        String noteId = publish(author, SOCIAL_NOTES, "FRIENDS");
        String imagePath = SOCIAL_NOTES + "/" + noteId + "/image";

        // Transparent PNG resizes to a flattened JPEG.
        byte[] png = NotesImageVariantFixtures.pngWithTransparency(800, 600);
        attach(author, SOCIAL_NOTES, "note.png", "image/png", png);
        MvcResult pngVariant = getAs(friend, imagePath + "?v=2&w=640")
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/jpeg"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn();
        assertThat(pngVariant.getResponse().getHeader("ETag")).startsWith("\"notes/").endsWith("-w640-v1\"");
        BufferedImage pngImage = NotesImageVariantFixtures.decode(pngVariant.getResponse().getContentAsByteArray());
        assertThat(pngImage.getWidth()).isEqualTo(640);
        assertThat(pngImage.getHeight()).isEqualTo(480);
        int flattened = pngImage.getRGB(20, 20);
        assertThat((flattened >> 16) & 0xff).isGreaterThan(225);
        assertThat((flattened >> 8) & 0xff).isGreaterThan(225);
        assertThat(flattened & 0xff).isGreaterThan(225);

        // WebP falls back to the original stream and never opens a variant.
        byte[] webp = NotesImageVariantFixtures.webp();
        attach(author, SOCIAL_NOTES, "note.webp", "image/webp", webp);
        MvcResult webpFull = getAs(friend, imagePath + "?v=3&w=320")
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/webp"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn();
        assertThat(webpFull.getResponse().getHeader("ETag")).isNull();
        assertThat(webpFull.getResponse().getContentAsByteArray()).isEqualTo(webp);

        // A narrow JPEG is never upscaled; the original bytes are served.
        byte[] narrow = NotesImageVariantFixtures.jpeg(200, 100);
        attach(author, NOTES, "narrow.jpg", "image/jpeg", narrow);
        MvcResult narrowFull = getAs(friend, imagePath + "?v=4&w=320")
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/jpeg"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn();
        assertThat(narrowFull.getResponse().getHeader("ETag")).isNull();
        assertThat(narrowFull.getResponse().getContentAsByteArray()).isEqualTo(narrow);

        // B2 regression: wildcard `*` on a non-renderable variant must not 304
        // with a fabricated variant ETag; it falls through to the original.
        for (String validator : List.of("*", "\"other\", *")) {
            MvcResult narrowWildcard = getWithValidator(friend, imagePath + "?v=4&w=320", validator)
                    .andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/jpeg"))
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                    .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                    .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, "inline"))
                    .andReturn();
            assertThat(narrowWildcard.getResponse().getHeader("ETag")).as("validator %s", validator).isNull();
            assertThat(narrowWildcard.getResponse().getContentAsByteArray()).isEqualTo(narrow);
        }

        // Narrow PNG (200x120, the live repro shape) also falls back for `*`.
        byte[] narrowPng = NotesImageVariantFixtures.pngWithTransparency(200, 120);
        attach(author, NOTES, "narrow.png", "image/png", narrowPng);
        for (String validator : List.of("*", "\"other\", *")) {
            MvcResult pngWildcard = getWithValidator(friend, imagePath + "?v=8&w=320", validator)
                    .andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/png"))
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                    .andReturn();
            assertThat(pngWildcard.getResponse().getHeader("ETag")).as("validator %s", validator).isNull();
            assertThat(pngWildcard.getResponse().getContentAsByteArray()).isEqualTo(narrowPng);
        }

        // A pixel-bomb PNG (100000x100000 IHDR) is not renderable: `*` serves
        // the original bytes with no ETag instead of 304 + invented validator.
        byte[] pixelBomb = NotesImageVariantFixtures.pixelBombPng();
        attach(author, NOTES, "bomb.png", "image/png", pixelBomb);
        MvcResult bombWildcard = getWithValidator(friend, imagePath + "?v=9&w=960", "*")
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/png"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn();
        assertThat(bombWildcard.getResponse().getHeader("ETag")).isNull();
        assertThat(bombWildcard.getResponse().getContentAsByteArray()).isEqualTo(pixelBomb);

        // A corrupt JPEG with a JPEG extension falls back to the original bytes and is not cached.
        byte[] corrupt = new byte[] {(byte) 0xff, (byte) 0xd8, (byte) 0xff, 0x00, 0x01, 0x02, 0x03};
        attach(author, NOTES, "corrupt.jpg", "image/jpeg", corrupt);
        for (int attempt = 0; attempt < 2; attempt++) {
            MvcResult corruptFull = getAs(friend, imagePath + "?v=5&w=320")
                    .andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/jpeg"))
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                    .andReturn();
            assertThat(corruptFull.getResponse().getHeader("ETag")).isNull();
            assertThat(corruptFull.getResponse().getContentAsByteArray()).isEqualTo(corrupt);
            MvcResult corruptWildcard = getWithValidator(friend, imagePath + "?v=5&w=320", "*")
                    .andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/jpeg"))
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                    .andReturn();
            assertThat(corruptWildcard.getResponse().getHeader("ETag")).isNull();
            assertThat(corruptWildcard.getResponse().getContentAsByteArray()).isEqualTo(corrupt);
        }

        // Replacing the image yields a new immutable key and ETag; the old validator no longer matches.
        byte[] firstJpeg = NotesImageVariantFixtures.jpeg(1080, 1350);
        attach(author, NOTES, "first.jpg", "image/jpeg", firstJpeg);
        String firstEtag = getAs(friend, imagePath + "?v=6&w=320")
                .andExpect(status().isOk())
                .andReturn().getResponse().getHeader("ETag");
        byte[] secondJpeg = NotesImageVariantFixtures.jpeg(1200, 1500);
        attach(author, NOTES, "second.jpg", "image/jpeg", secondJpeg);
        MvcResult replaced = getWithValidator(friend, imagePath + "?v=7&w=320", firstEtag)
                .andExpect(status().isOk())
                .andReturn();
        assertThat(replaced.getResponse().getHeader("ETag")).isNotEqualTo(firstEtag);
        assertThat(replaced.getResponse().getHeader("ETag")).endsWith("-w320-v1\"");
        BufferedImage replacedImage = NotesImageVariantFixtures.decode(
                replaced.getResponse().getContentAsByteArray());
        assertThat(replacedImage.getWidth()).isEqualTo(320);
        assertThat(replacedImage.getHeight()).isEqualTo(400);
    }

    @Test
    public void visibilityChangesApplyBeforeVariantCacheOrValidatorAndRemovalRevokesAccess() throws Exception {
        Actor author = newUser("Visibility Author");
        Actor friend = newUser("Visibility Friend");
        Actor stranger = newUser("Visibility Stranger");
        becomeFriends(author, friend);
        String noteId = publish(author, NOTES, "FRIENDS");
        byte[] original = NotesImageVariantFixtures.jpeg(1080, 1350);
        attach(author, NOTES, "note.jpg", "image/jpeg", original);
        String imagePath = NOTES + "/" + noteId + "/image?v=2&w=320";

        MvcResult first = getAs(friend, imagePath).andExpect(status().isOk()).andReturn();
        String etag = first.getResponse().getHeader("ETag");
        byte[] firstBody = first.getResponse().getContentAsByteArray();

        // Restricting the audience hides the cached variant immediately, even with a matching ETag.
        putAs(author, NOTES + "/me", Map.of(
                "noteId", noteId, "expectedRevision", 2, "text", "Photo note", "audience", "CLOSE_FRIENDS"))
                .andExpect(status().isOk());
        getAs(friend, imagePath)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOTE_UNAVAILABLE"));
        getWithValidator(friend, imagePath, etag)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOTE_UNAVAILABLE"));
        getWithValidator(stranger, imagePath, etag)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOTE_UNAVAILABLE"));

        // Selecting the friend as a close friend restores access and reuses the same cached variant.
        putAs(author, NOTES + "/close-friends/" + friend.id()).andExpect(status().is2xxSuccessful());
        MvcResult restored = getAs(friend, imagePath).andExpect(status().isOk()).andReturn();
        assertThat(restored.getResponse().getHeader("ETag")).isEqualTo(etag);
        assertThat(restored.getResponse().getContentAsByteArray()).isEqualTo(firstBody);

        // Removing the image makes the endpoint non-disclosing again.
        deleteAs(author, NOTES + "/me/image").andExpect(status().isOk());
        getAs(friend, imagePath)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOTE_UNAVAILABLE"));
        getWithValidator(author, imagePath, etag)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOTE_UNAVAILABLE"));
    }

    private ResultActions getWithValidator(Actor actor, String path, String ifNoneMatch) throws Exception {
        return mockMvc.perform(get(path)
                .header(HttpHeaders.AUTHORIZATION, bearer(actor))
                .header(HttpHeaders.IF_NONE_MATCH, ifNoneMatch));
    }

    private String publish(Actor author, String alias, String audience) throws Exception {
        putAs(author, alias + "/me", Map.of("text", "Photo note", "audience", audience))
                .andExpect(status().isOk());
        return read(author, alias).path("own").path("id").asText();
    }

    private JsonNode read(Actor viewer, String alias) throws Exception {
        return json(getAs(viewer, alias)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store"))));
    }

    private JsonNode attach(Actor author, String alias, String name, String contentType, byte[] bytes)
            throws Exception {
        return json(mockMvc.perform(multipart(alias + "/me/image")
                        .file(new MockMultipartFile("file", name, contentType, bytes))
                        .header(HttpHeaders.AUTHORIZATION, bearer(author)))
                .andExpect(status().isOk()));
    }

    private void becomeFriends(Actor a, Actor b) {
        jdbcTemplate.update("INSERT INTO contacts (owner_id, contact_user_id) VALUES (?, ?)", a.id(), b.id());
        jdbcTemplate.update("INSERT INTO contacts (owner_id, contact_user_id) VALUES (?, ?)", b.id(), a.id());
    }
}
