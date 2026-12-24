package com.nexachat.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
/**
 * End-to-end integration test for shared two-sided conversation wallpaper (V66):
 * preset visibility across both participants, custom photo upload &amp; member-only
 * streaming, outsider denial (403), and reset (404 on photo read).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("it")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class ConversationWallpaperFlowIT {

    private static final byte[] PNG_BYTES = HexFormat.of().parseHex(
            "89504E470D0A1A0A0000000D49484452000000010000000108060000001F15C489"
                    + "0000000A49444154789C63000100000500010D0A2DB40000000049454E44AE426082");

    @DynamicPropertySource
    public static void datasourceProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> env("IT_DB_URL", "jdbc:postgresql://localhost:5433/nexachat"));
        registry.add("spring.datasource.username", () -> env("IT_DB_USER", "nexachat"));
        registry.add("spring.datasource.password", () -> env("IT_DB_PASSWORD", "nexachat"));
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "4");
        registry.add("nexachat.rate-limit.messages.conversation-mutation-per-minute", () -> "1000");
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return (value == null || value.isBlank()) ? fallback : value;
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private record TestUser(UUID id, String phone, String accessToken) {
    }

    private TestUser alice;
    private TestUser bob;
    private TestUser outsider;

    @BeforeAll
    public void setUp() throws Exception {
        ItPhoneRanges.clean(jdbcTemplate, ConversationWallpaperFlowIT.class);
        alice = register("WP Alice");
        bob = register("WP Bob");
        outsider = register("WP Outsider");
    }

    @AfterAll
    public void cleanUp() {
        ItPhoneRanges.clean(jdbcTemplate, ConversationWallpaperFlowIT.class);
    }

    private TestUser register(String name) throws Exception {
        String phone = ItPhoneRanges.nextPhone(ConversationWallpaperFlowIT.class);
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "phone", phone,
                                "password", "Str0ngPass#123",
                                "displayName", name))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return new TestUser(
                UUID.fromString(json.path("user").path("id").asText()),
                phone,
                json.path("accessToken").asText());
    }

    @Test
    public void sharedPresetAndCustomPhotoVisibleToBothSides() throws Exception {
        MvcResult convRes = mockMvc.perform(post("/api/v1/conversations/direct")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + alice.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("phone", bob.phone()))))
                .andExpect(status().isCreated())
                .andReturn();
        String convId = objectMapper.readTree(convRes.getResponse().getContentAsString()).path("id").asText();

        // 1. Alice sets preset -> Bob sees it in inbox
        mockMvc.perform(put("/api/v1/conversations/" + convId + "/wallpaper")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + alice.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("key", "aurora", "dim", 30))))
                .andExpect(status().isNoContent());

        JsonNode bobInbox = inboxFor(bob, convId);
        assertThat(bobInbox.path("wallpaperKey").asText()).isEqualTo("aurora");
        assertThat(bobInbox.path("wallpaperDim").asInt()).isEqualTo(30);

        // 2. Alice uploads custom PNG -> Bob sees photo:<token> and can download exact bytes; outsider gets 403
        MvcResult uploadRes = mockMvc.perform(multipart("/api/v1/conversations/" + convId + "/wallpaper/photo")
                        .file(new MockMultipartFile("file", "custom.png", "image/png", PNG_BYTES))
                        .param("dim", "40")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + alice.accessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.wallpaperDim").value(40))
                .andReturn();
        String photoKey = objectMapper.readTree(uploadRes.getResponse().getContentAsString())
                .path("wallpaperKey").asText();
        assertThat(photoKey).startsWith("photo:");
        String version = photoKey.substring("photo:".length());

        JsonNode bobInboxAfterPhoto = inboxFor(bob, convId);
        assertThat(bobInboxAfterPhoto.path("wallpaperKey").asText()).isEqualTo(photoKey);
        assertThat(bobInboxAfterPhoto.path("wallpaperDim").asInt()).isEqualTo(40);

        byte[] downloaded = mockMvc.perform(get("/api/v1/conversations/" + convId + "/wallpaper/photo")
                        .param("v", version)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bob.accessToken()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(downloaded).isEqualTo(PNG_BYTES);

        mockMvc.perform(get("/api/v1/conversations/" + convId + "/wallpaper/photo")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + outsider.accessToken()))
                .andExpect(status().isForbidden());

        // 3. Bob clears wallpaper -> Alice sees null key, photo GET returns 404
        mockMvc.perform(delete("/api/v1/conversations/" + convId + "/wallpaper")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bob.accessToken()))
                .andExpect(status().isNoContent());

        JsonNode aliceInboxCleared = inboxFor(alice, convId);
        JsonNode clearedKey = aliceInboxCleared.path("wallpaperKey");
        assertThat(clearedKey.isMissingNode() || clearedKey.isNull()).isTrue();
        assertThat(aliceInboxCleared.path("wallpaperDim").asInt()).isZero();

        mockMvc.perform(get("/api/v1/conversations/" + convId + "/wallpaper/photo")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + alice.accessToken()))
                .andExpect(status().isNotFound());
    }

    private JsonNode inboxFor(TestUser user, String convId) throws Exception {
        MvcResult res = mockMvc.perform(get("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.accessToken()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode list = objectMapper.readTree(res.getResponse().getContentAsString());
        for (JsonNode item : list) {
            if (convId.equals(item.path("id").asText())) {
                return item;
            }
        }
        throw new AssertionError("Conversation " + convId + " missing from inbox");
    }
}
