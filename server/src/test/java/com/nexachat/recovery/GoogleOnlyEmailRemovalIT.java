package com.nexachat.recovery;

import com.nexachat.auth.service.JwtService;
import com.nexachat.testutil.ItPhoneRanges;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import java.time.Instant;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("it")
public class GoogleOnlyEmailRemovalIT {
    @Container
    public static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:16-alpine")
            .withImagePullPolicy(image -> false);

    @DynamicPropertySource
    public static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DB::getJdbcUrl);
        registry.add("spring.datasource.username", DB::getUsername);
        registry.add("spring.datasource.password", DB::getPassword);
    }

    @Autowired public MockMvc mvc;
    @Autowired public UserRepository users;
    @Autowired public JwtService jwt;
    @Autowired public org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;

    @Test
    public void googleOnlyAccountKeepsItsLastAnchorAndReturnsConflict() throws Exception {
        User user = users.saveAndFlush(User.createGoogleOnly("Google user", email(), Instant.now()));
        mvc.perform(delete("/api/v1/users/me/email").accept("application/json")
                        .header("Authorization", "Bearer " + jwt.generateAccessToken(user)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("LAST_SIGN_IN_METHOD"));
        User persisted = users.findById(user.getId()).orElseThrow();
        assertThat(persisted.getEmail()).isEqualTo(user.getEmail());
        assertThat(persisted.hasVerifiedEmail()).isTrue();
    }

    @Test
    public void emailOnlyPasswordAccountKeepsItsLastSignInAnchor() throws Exception {
        User user = User.create(null, "test-hash", "Email only user");
        user.changeEmail(email());
        user.verifyEmail(Instant.now());
        user = users.saveAndFlush(user);

        mvc.perform(delete("/api/v1/users/me/email").accept("application/json")
                        .header("Authorization", "Bearer " + jwt.generateAccessToken(user)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("LAST_SIGN_IN_METHOD"));
        User persisted = users.findById(user.getId()).orElseThrow();
        assertThat(persisted.getEmail()).isEqualTo(user.getEmail());
        assertThat(persisted.hasVerifiedEmail()).isTrue();
    }

    @Test
    public void phoneAnchoredAccountsCanRemoveEmail() throws Exception {
        User user = User.create(
                ItPhoneRanges.nextPhone(GoogleOnlyEmailRemovalIT.class),
                passwordEncoder.encode("secret-pass-1"),
                "Anchored user");
        user.changeEmail(email());
        user.verifyEmail(Instant.now());
        user = users.saveAndFlush(user);
        mvc.perform(delete("/api/v1/users/me/email").accept("application/json")
                        .header("Authorization", "Bearer " + jwt.generateAccessToken(user))
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"secret-pass-1\"}"))
                .andExpect(status().isNoContent());
        User persisted = users.findById(user.getId()).orElseThrow();
        assertThat(persisted.getEmail()).isNull();
        assertThat(persisted.hasVerifiedEmail()).isFalse();
    }

    @Test
    public void passwordlessAccountWithBothPhoneAndVerifiedEmailCanRemoveEmailOrPhoneWithEmptyBody() throws Exception {
        String phone = ItPhoneRanges.nextPhone(GoogleOnlyEmailRemovalIT.class);
        User emailRemovalUser = User.createGoogleOnly("Google + Phone user", email(), Instant.now());
        emailRemovalUser.changePhone(phone);
        emailRemovalUser = users.saveAndFlush(emailRemovalUser);

        mvc.perform(delete("/api/v1/users/me/email").accept("application/json")
                        .header("Authorization", "Bearer " + jwt.generateAccessToken(emailRemovalUser)))
                .andExpect(status().isNoContent());
        User afterEmailRemoval = users.findById(emailRemovalUser.getId()).orElseThrow();
        assertThat(afterEmailRemoval.getEmail()).isNull();
        assertThat(afterEmailRemoval.hasVerifiedEmail()).isFalse();
        assertThat(afterEmailRemoval.getPhone()).isEqualTo(phone);

        String secondPhone = ItPhoneRanges.nextPhone(GoogleOnlyEmailRemovalIT.class);
        String secondEmail = email();
        User phoneRemovalUser = User.createGoogleOnly("Google + Phone user 2", secondEmail, Instant.now());
        phoneRemovalUser.changePhone(secondPhone);
        phoneRemovalUser = users.saveAndFlush(phoneRemovalUser);

        mvc.perform(delete("/api/v1/users/me/phone").accept("application/json")
                        .header("Authorization", "Bearer " + jwt.generateAccessToken(phoneRemovalUser)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phone").value((Object) null));
        User afterPhoneRemoval = users.findById(phoneRemovalUser.getId()).orElseThrow();
        assertThat(afterPhoneRemoval.getPhone()).isNull();
        assertThat(afterPhoneRemoval.getEmail()).isEqualTo(secondEmail);
        assertThat(afterPhoneRemoval.hasVerifiedEmail()).isTrue();
    }

    private static String email() {
        return UUID.randomUUID() + "@example.test";
    }
}
