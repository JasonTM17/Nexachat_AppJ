package com.nexachat.notification.webpush;

import com.nexachat.auth.service.JwtService;
import com.nexachat.testutil.ItPhoneRanges;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("it")
public class WebPushFlowIT {

    @DynamicPropertySource
    public static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> env("IT_DB_URL", "jdbc:postgresql://localhost:5433/nexachat"));
        registry.add("spring.datasource.username", () -> env("IT_DB_USER", "nexachat"));
        registry.add("spring.datasource.password", () -> env("IT_DB_PASSWORD", "nexachat"));
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "2");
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
    private WebPushSubscriptionRepository subscriptionRepository;
    @Autowired
    private JwtService jwtService;

    private User user;
    private String accessToken;

    @BeforeEach
    void setUp() {
        user = userRepository.saveAndFlush(User.create(
                ItPhoneRanges.nextPhone(WebPushFlowIT.class), "x".repeat(60), "WebPush fixture"));
        accessToken = jwtService.generateAccessToken(user);
    }

    @AfterEach
    void tearDown() {
        if (user != null) {
            userRepository.deleteById(user.getId());
        }
    }

    @Test
    void subscribePersistsAndUnsubscribeRemovesOnRealPostgres() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair ua = kpg.generateKeyPair();
        String p256dh = WebPushCrypto.encodeBase64Url(
                WebPushCrypto.encodeUncompressedP256PublicKey((ECPublicKey) ua.getPublic()));
        String auth = WebPushCrypto.encodeBase64Url(new byte[16]);
        String endpoint = "https://fcm.googleapis.com/fcm/send/it-" + user.getId();

        mockMvc.perform(post("/api/v1/web-push/subscriptions")
                        .header("Authorization", "Bearer " + accessToken)
                        .header("User-Agent", "NexaChat-IT")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"endpoint\":\"" + endpoint + "\",\"p256dh\":\"" + p256dh + "\",\"auth\":\"" + auth + "\"}"))
                .andExpect(status().isNoContent());

        assertThat(subscriptionRepository.findByUserIdOrderByUpdatedAtDesc(user.getId()))
                .hasSize(1)
                .allSatisfy(sub -> assertThat(sub.getEndpoint()).isEqualTo(endpoint));

        mockMvc.perform(delete("/api/v1/web-push/subscriptions")
                        .header("Authorization", "Bearer " + accessToken)
                        .param("endpoint", endpoint))
                .andExpect(status().isNoContent());

        assertThat(subscriptionRepository.findByUserIdOrderByUpdatedAtDesc(user.getId())).isEmpty();
    }
}
