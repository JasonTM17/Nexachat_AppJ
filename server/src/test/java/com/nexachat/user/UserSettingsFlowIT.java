package com.nexachat.user;

import com.nexachat.testutil.ItPhoneRanges;
import com.nexachat.auth.service.JwtService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.mail.service.EmailUnsubscribeTokenService;
import com.nexachat.summary.service.PreparedSummaryProvider;
import com.nexachat.summary.repository.SummaryConsentRepository;
import com.nexachat.summary.model.SummaryFallbackReason;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.service.SummaryProviderSelector;
import com.nexachat.summary.model.SummaryMessage;
import com.nexachat.summary.model.SummaryWindow;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
@SpringBootTest(properties = {
        "nexachat.summary.provider=auto",
        "nexachat.summary.llm.enabled=true",
        "nexachat.summary.llm.api-key=local-test-token"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("it")
public class UserSettingsFlowIT {

    private static final String SETTINGS_URI = "/api/v1/users/me/settings";
    private static final AtomicInteger FAKE_LLM_REQUESTS = new AtomicInteger();
    private static volatile HttpServer fakeLlmServer;

    @DynamicPropertySource
    public static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> env("IT_DB_URL",
                "jdbc:postgresql://localhost:5433/nexachat"));
        registry.add("spring.datasource.username", () -> env("IT_DB_USER", "nexachat"));
        registry.add("spring.datasource.password", () -> env("IT_DB_PASSWORD", "nexachat"));
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "2");
        registry.add("nexachat.summary.llm.base-url", UserSettingsFlowIT::fakeLlmBaseUrl);
    }

    private static String fakeLlmBaseUrl() {
        if (fakeLlmServer == null) {
            synchronized (UserSettingsFlowIT.class) {
                if (fakeLlmServer == null) {
                    try {
                        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                        server.createContext("/chat/completions", exchange -> {
                            FAKE_LLM_REQUESTS.incrementAndGet();
                            exchange.getRequestBody().readAllBytes();
                            exchange.sendResponseHeaders(503, -1);
                            exchange.close();
                        });
                        server.start();
                        fakeLlmServer = server;
                    } catch (IOException exception) {
                        throw new IllegalStateException("Could not start the fake summary provider", exception);
                    }
                }
            }
        }
        return "http://127.0.0.1:" + fakeLlmServer.getAddress().getPort();
    }

    @AfterAll
    public static void stopFakeLlmServer() {
        if (fakeLlmServer != null) {
            fakeLlmServer.stop(0);
        }
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private SummaryConsentRepository summaryConsentRepository;
    @Autowired
    private SummaryProviderSelector summaryProviderSelector;
    @Autowired
    private EmailUnsubscribeTokenService emailUnsubscribeTokenService;

    private User user;
    private String accessToken;

    @BeforeEach
    public void createUser() {
        user = userRepository.saveAndFlush(User.create(
                ItPhoneRanges.nextPhone(UserSettingsFlowIT.class), "x".repeat(60), "Settings fixture"));
        accessToken = jwtService.generateAccessToken(user);
    }

    @AfterEach
    public void removeUser() {
        SecurityContextHolder.clearContext();
        if (user != null) {
            userRepository.deleteById(user.getId());
        }
    }

    @Test
    public void getAndPatchExposeIndependentPresenceAndSummaryConsentSettings() throws Exception {
        FAKE_LLM_REQUESTS.set(0);
        mockMvc.perform(get(SETTINGS_URI).header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.showPresence").value(true))
                .andExpect(jsonPath("$.showSeen").value(true))
                .andExpect(jsonPath("$.aiSummaryConsent").value(false));
        assertThat(summaryConsentRepository.isConsented(user.getId())).isFalse();

        mockMvc.perform(patch(SETTINGS_URI)
                        .header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"aiSummaryConsent\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.showPresence").value(true))
                .andExpect(jsonPath("$.showSeen").value(true))
                .andExpect(jsonPath("$.aiSummaryConsent").value(true));
        assertThat(summaryConsentRepository.isConsented(user.getId())).isTrue();
        PreparedSummaryProvider consentedSelection = summaryProviderSelector.prepare(
                summaryConsentRepository.isConsented(user.getId()));
        assertThat(consentedSelection.cacheProvider()).isEqualTo("LLM");
        assertThat(consentedSelection.fallbackReason()).isNull();
        mockMvc.perform(get(SETTINGS_URI).header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.aiSummaryConsent").value(true));

        mockMvc.perform(patch(SETTINGS_URI)
                        .header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"showPresence\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.showPresence").value(false))
                .andExpect(jsonPath("$.showSeen").value(true))
                .andExpect(jsonPath("$.aiSummaryConsent").value(true));

        mockMvc.perform(patch(SETTINGS_URI)
                        .header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"aiSummaryConsent\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.showPresence").value(false))
                .andExpect(jsonPath("$.showSeen").value(true))
                .andExpect(jsonPath("$.aiSummaryConsent").value(false));
        assertThat(summaryConsentRepository.isConsented(user.getId())).isFalse();
        PreparedSummaryProvider revokedSelection = summaryProviderSelector.prepare(
                summaryConsentRepository.isConsented(user.getId()));
        assertThat(revokedSelection.cacheProvider()).isEqualTo("LOCAL");
        assertThat(revokedSelection.fallbackReason()).isEqualTo(SummaryFallbackReason.NO_CONSENT);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new JwtPrincipal(user.getId()), null, List.of()));
        var generatedAfterRevocation = summaryProviderSelector.generate(
                consentedSelection, summaryWindow(), SummaryLanguage.EN);
        assertThat(generatedAfterRevocation.generatedBy()).isEqualTo("LOCAL");
        assertThat(generatedAfterRevocation.fallbackReason()).isEqualTo(SummaryFallbackReason.NO_CONSENT);
        assertThat(FAKE_LLM_REQUESTS).hasValue(0);
        mockMvc.perform(get(SETTINGS_URI).header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.showPresence").value(false))
                .andExpect(jsonPath("$.showSeen").value(true))
                .andExpect(jsonPath("$.aiSummaryConsent").value(false));

        mockMvc.perform(patch(SETTINGS_URI)
                        .header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"showSeen\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.showPresence").value(false))
                .andExpect(jsonPath("$.showSeen").value(false))
                .andExpect(jsonPath("$.aiSummaryConsent").value(false));
        mockMvc.perform(get(SETTINGS_URI).header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.showSeen").value(false));

        mockMvc.perform(patch(SETTINGS_URI)
                        .header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
    }

    @Test
    public void emailNotificationsDefaultOffAndGateBroadcastRecipientQueries() throws Exception {
        String email = "optin-" + UUID.randomUUID() + "@example.test";
        user.changeEmail(email);
        user.verifyEmail(Instant.now());
        userRepository.saveAndFlush(user);

        mockMvc.perform(get(SETTINGS_URI).header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.emailNotifications").value(false));
        assertThat(userRepository.findActiveVerifiedEmailRecipients())
                .noneMatch(r -> r.userId().equals(user.getId()));
        long baselineCount = userRepository.countActiveVerifiedEmailRecipients();

        mockMvc.perform(patch(SETTINGS_URI)
                        .header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"emailNotifications\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.emailNotifications").value(true));
        assertThat(userRepository.findActiveVerifiedEmailRecipients())
                .anyMatch(r -> r.userId().equals(user.getId()));
        assertThat(userRepository.countActiveVerifiedEmailRecipients()).isEqualTo(baselineCount + 1);

        mockMvc.perform(patch(SETTINGS_URI)
                        .header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"emailNotifications\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.emailNotifications").value(false));
        assertThat(userRepository.findActiveVerifiedEmailRecipients())
                .noneMatch(r -> r.userId().equals(user.getId()));
        assertThat(userRepository.countActiveVerifiedEmailRecipients()).isEqualTo(baselineCount);
    }

    @Test
    public void quietHoursPushMuteAndPreferredLanguagePersistAndPropagateToEmailRecipients() throws Exception {
        String email = "locale-" + UUID.randomUUID() + "@example.test";
        user.changeEmail(email);
        user.verifyEmail(Instant.now());
        userRepository.saveAndFlush(user);

        String muteUntil = Instant.now().plus(java.time.Duration.ofHours(4)).toString();
        mockMvc.perform(patch(SETTINGS_URI)
                        .header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"emailNotifications\":true,\"quietHoursEnabled\":true,"
                                + "\"quietHoursStartMinute\":1380,\"quietHoursEndMinute\":420,"
                                + "\"quietHoursTimezone\":\"Asia/Ho_Chi_Minh\","
                                + "\"pushMutedUntil\":\"" + muteUntil + "\","
                                + "\"preferredLanguage\":\"ja\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.quietHoursEnabled").value(true))
                .andExpect(jsonPath("$.quietHoursStartMinute").value(1380))
                .andExpect(jsonPath("$.quietHoursEndMinute").value(420))
                .andExpect(jsonPath("$.quietHoursTimezone").value("Asia/Ho_Chi_Minh"))
                .andExpect(jsonPath("$.preferredLanguage").value("ja"));

        assertThat(userRepository.findActiveVerifiedEmailRecipients())
                .anyMatch(r -> r.userId().equals(user.getId()) && "ja".equals(r.preferredLanguage()));
        assertThat(userRepository.findPushSilenceConfigsByIdIn(List.of(user.getId())))
                .hasSize(1)
                .allSatisfy(cfg -> assertThat(cfg.quietHoursEnabled()).isTrue());

        String unsubscribeToken = emailUnsubscribeTokenService.createToken(user.getId());
        mockMvc.perform(get("/api/v1/mail/unsubscribe").param("token", unsubscribeToken))
                .andExpect(status().isOk());
        assertThat(userRepository.findActiveVerifiedEmailRecipients())
                .anyMatch(r -> r.userId().equals(user.getId()));

        mockMvc.perform(post("/api/v1/mail/unsubscribe").param("token", unsubscribeToken))
                .andExpect(status().isOk());
        assertThat(userRepository.findActiveVerifiedEmailRecipients())
                .noneMatch(r -> r.userId().equals(user.getId()));
    }

    @Test
    public void settingsRequireAuthenticationForGetAndPatch() throws Exception {
        mockMvc.perform(get(SETTINGS_URI))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(patch(SETTINGS_URI)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"aiSummaryConsent\":true}"))
                .andExpect(status().isUnauthorized());
    }

    private String bearer() {
        return "Bearer " + accessToken;
    }

    private SummaryWindow summaryWindow() {
        List<SummaryMessage> messages = new ArrayList<>();
        for (int sequence = 1; sequence <= 5; sequence++) {
            messages.add(new SummaryMessage(UUID.randomUUID(), sequence, user.getId(), user.getDisplayName(),
                    "Synthetic discussion item " + sequence, Instant.EPOCH, null));
        }
        return new SummaryWindow(UUID.randomUUID(), 0, 0, messages);
    }
}
