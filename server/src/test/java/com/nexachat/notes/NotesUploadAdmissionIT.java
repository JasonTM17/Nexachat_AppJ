package com.nexachat.notes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
/**
 * API-level regression for B2 bug 1: each note image upload holds exactly one
 * {@link com.nexachat.attachment.support.UploadAdmission} permit. With the Render
 * profile's two-permit gate, two overlapping note uploads — or a note upload
 * overlapping an attachment upload — must both complete instead of one
 * request holding both permits and every concurrent upload failing 429.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "nexachat.uploads.max-concurrent=2",
                "nexachat.uploads.acquire-timeout-ms=250"
        })
@AutoConfigureMockMvc
@ActiveProfiles("it")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class NotesUploadAdmissionIT {

    /** Minimal PNG (signature + IHDR start) — passes the magic-byte whitelist. */
    private static final byte[] PNG_BYTES = hex("89504E470D0A1A0A"
            + "0000000D4948445200000010000000100806000000");

    @DynamicPropertySource
    public static void datasourceProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> env("IT_DB_URL", "jdbc:postgresql://localhost:5433/nexachat"));
        registry.add("spring.datasource.username", () -> env("IT_DB_USER", "nexachat"));
        registry.add("spring.datasource.password", () -> env("IT_DB_PASSWORD", "nexachat"));
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "4");
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return (value == null || value.isBlank()) ? fallback : value;
    }

    private static byte[] hex(String hex) {
        int length = hex.length();
        byte[] out = new byte[length / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private StorageService storageService;

    private UUID userId;
    private String accessToken;

    @BeforeAll
    public void registerUploader() throws Exception {
        deleteUploaders();
        String phone = ItPhoneRanges.nextPhone(NotesUploadAdmissionIT.class);
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "phone", phone, "password", "secret123", "displayName", "Notes Gate IT"))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        userId = UUID.fromString(body.get("user").get("id").asText());
        accessToken = body.get("accessToken").asText();
        mockMvc.perform(put("/api/v1/notes/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "text", "Photo note", "audience", "EVERYONE"))))
                .andExpect(status().isOk());
    }

    @AfterAll
    public void deleteUploader() {
        deleteUploaders();
    }

    private void deleteUploaders() {
        // ItPhoneRanges.clean removes the users owned by this suite's prefix.
        ItPhoneRanges.clean(jdbcTemplate, NotesUploadAdmissionIT.class);
    }

    @BeforeEach
    public void resetStorage() {
        Mockito.reset(storageService);
        lenient().when(storageService.resolveUrl(anyString()))
                .thenAnswer(i -> "/api/v1/files/" + i.getArgument(0));
    }

    private MockMultipartHttpServletRequestBuilder notesImageUpload() {
        return multipart("/api/v1/notes/me/image")
                .file(new MockMultipartFile("file", "note.png", "image/png", PNG_BYTES))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken);
    }

    private MockMultipartHttpServletRequestBuilder attachmentUpload() {
        return multipart("/api/v1/attachments")
                .file(new MockMultipartFile("file", "photo.png", "image/png", PNG_BYTES))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken);
    }

    @Test
    public void twoConcurrentNoteImageUploadsBothCompleteOnATwoPermitGate() throws Exception {
        CountDownLatch entered = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        when(storageService.store(eq("notes"), anyString(), anyString(), any(byte[].class)))
                .thenAnswer(invocation -> {
                    entered.countDown();
                    if (!release.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("test release latch timed out");
                    }
                    return new StorageService.StoredFile(
                            "notes/" + UUID.randomUUID() + ".png", PNG_BYTES.length, "image/png");
                });

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<MvcResult> first = executor.submit(
                    () -> mockMvc.perform(notesImageUpload()).andReturn());
            Future<MvcResult> second = executor.submit(
                    () -> mockMvc.perform(notesImageUpload()).andReturn());
            // Both requests must reach storage simultaneously: each holds one
            // of the two permits (the old double acquire let only one through).
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            release.countDown();
            assertThat(first.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
            assertThat(second.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
        } finally {
            release.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    public void noteUploadHoldingOnePermitLeavesTheSecondForAnAttachmentUpload() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(storageService.store(eq("notes"), anyString(), anyString(), any(byte[].class)))
                .thenAnswer(invocation -> {
                    entered.countDown();
                    if (!release.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("test release latch timed out");
                    }
                    return new StorageService.StoredFile(
                            "notes/" + UUID.randomUUID() + ".png", PNG_BYTES.length, "image/png");
                });
        when(storageService.store(eq("attachments"), anyString(), anyString(), any(byte[].class)))
                .thenAnswer(invocation -> new StorageService.StoredFile(
                        "attachments/" + UUID.randomUUID() + ".png", PNG_BYTES.length, "image/png"));

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<MvcResult> notes = executor.submit(
                    () -> mockMvc.perform(notesImageUpload()).andReturn());
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();

            // The held note upload consumes one permit; the other upload type
            // must still be admitted while it is in flight.
            mockMvc.perform(attachmentUpload()).andExpect(status().isCreated());

            release.countDown();
            assertThat(notes.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
        } finally {
            release.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }
}
