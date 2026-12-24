package com.nexachat.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.ResultActions;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
/**
 * Regression coverage for H-02 and M-01: a phone number must not leak through
 * conversation member payloads, the blocked list, contacts, public profiles or
 * search, and a block edge in either direction must close the add-contact path.
 */
public class PhonePrivacyBlockIT extends SecurityITBase {

    // ------------------------------------------------------------------ H-02

    @Test
    public void conversationMemberPayloadsNeverIncludePhone() throws Exception {
        String ownerPhone = nextPhone();
        String memberPhone = nextPhone();
        String spectatorPhone = nextPhone();
        Registered owner = register(ownerPhone);
        Registered member = register(memberPhone);
        Registered spectator = register(spectatorPhone);

        String groupBody = postJson("/api/v1/conversations/group",
                        Map.of("title", "Privacy group",
                                "memberIds", List.of(member.userId().toString(),
                                        spectator.userId().toString())),
                        owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        JsonNode group = objectMapper.readTree(groupBody);
        assertMemberPayloadsHaveNoPhone(group.get("members"));
        assertNoPhoneValue(groupBody, ownerPhone, memberPhone, spectatorPhone);
        UUID groupId = UUID.fromString(group.path("id").asText());

        // CONVERSATION_UPDATED payload: ConversationUpdatePayload.members (MemberResponse).
        String updateBody = patchWithAuth("/api/v1/conversations/" + groupId,
                        Map.of("title", "Privacy group renamed"), owner.accessToken())
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode update = objectMapper.readTree(updateBody);
        assertThat(update.path("change").asText()).isEqualTo("UPDATED");
        assertMemberPayloadsHaveNoPhone(update.get("members"));
        assertNoPhoneValue(updateBody, ownerPhone, memberPhone, spectatorPhone);

        // InboxEntry.members.
        String inboxBody = getWithAuth("/api/v1/conversations", owner.accessToken())
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode inboxGroup = findById(objectMapper.readTree(inboxBody), groupId);
        assertMemberPayloadsHaveNoPhone(inboxGroup.get("members"));
        assertNoPhoneValue(inboxGroup.toString(), ownerPhone, memberPhone, spectatorPhone);

        // ConversationResponse.members on the DIRECT open path.
        String directBody = postJson("/api/v1/conversations/direct",
                        Map.of("userId", member.userId().toString()), owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        JsonNode direct = objectMapper.readTree(directBody);
        assertThat(direct.path("type").asText()).isEqualTo("DIRECT");
        assertMemberPayloadsHaveNoPhone(direct.get("members"));
        assertNoPhoneValue(directBody, ownerPhone, memberPhone);
    }

    // ------------------------------------------------------------------ M-01

    @Test
    public void blockedListNeverIncludesPhone() throws Exception {
        String blockedPhone = nextPhone();
        Registered blocker = register(nextPhone());
        Registered blocked = register(blockedPhone);

        postJson("/api/v1/users/" + blocked.userId() + "/block", Map.of(), blocker.accessToken())
                .andExpect(status().isNoContent());

        String body = getWithAuth("/api/v1/users/blocked", blocker.accessToken())
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode page = objectMapper.readTree(body);
        assertThat(page.path("items").size()).isEqualTo(1);
        JsonNode item = page.path("items").get(0);
        assertThat(item.path("userId").asText()).isEqualTo(blocked.userId().toString());
        assertThat(item.has("phone")).as("BlockedUserView must not carry a phone field").isFalse();
        assertThat(body).doesNotContain(blockedPhone);
    }

    @Test
    public void contactAddIsRejectedOnBlockEdgeBothDirections() throws Exception {
        String targetPhone = nextPhone();
        Registered owner = register(nextPhone());
        Registered target = register(targetPhone);
        String targetEmail = "blocked-" + UUID.randomUUID() + "@example.com";
        verifyEmail(target.userId(), targetEmail);

        // Target blocked the caller: every add path looks exactly like an unknown account.
        postJson("/api/v1/users/" + owner.userId() + "/block", Map.of(), target.accessToken())
                .andExpect(status().isNoContent());

        postJson("/api/v1/contacts", Map.of("userId", target.userId().toString()), owner.accessToken())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("USER_NOT_FOUND"))
                .andExpect(jsonPath("$.error.message").value("User not found"));
        postJson("/api/v1/contacts", Map.of("phone", targetPhone), owner.accessToken())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("USER_NOT_FOUND"))
                .andExpect(jsonPath("$.error.message").value("No user registered with that phone number"));
        postJson("/api/v1/contacts", Map.of("email", targetEmail), owner.accessToken())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("USER_NOT_FOUND"))
                .andExpect(jsonPath("$.error.message").value("No user registered with that email address"));
        getWithAuth("/api/v1/contacts", owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        // After unblock, adding by ID succeeds but does not disclose the phone.
        deleteWithAuth("/api/v1/users/" + owner.userId() + "/block", target.accessToken())
                .andExpect(status().isNoContent());
        postJson("/api/v1/contacts", Map.of("userId", target.userId().toString()), owner.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.phone").doesNotExist());

        // Caller blocked the target: the add is refused with the same typed BLOCKED as direct-open.
        postJson("/api/v1/users/" + target.userId() + "/block", Map.of(), owner.accessToken())
                .andExpect(status().isNoContent());
        for (Map<String, Object> add : List.<Map<String, Object>>of(
                Map.of("userId", target.userId().toString()),
                Map.of("phone", targetPhone),
                Map.of("email", targetEmail))) {
            postJson("/api/v1/contacts", add, owner.accessToken())
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error.code").value("BLOCKED"));
        }
    }

    @Test
    public void uuidContactRequiresBothEdgesForPhoneAndRevokesOnRemoval() throws Exception {
        String ownerPhone = nextPhone();
        String targetPhone = nextPhone();
        Registered owner = register(ownerPhone);
        Registered target = register(targetPhone);
        String targetName = "Privacy" + UUID.randomUUID().toString().substring(0, 8);
        String avatar = "/api/v1/files/avatars/public.png";
        patchWithAuth("/api/v1/users/me", Map.of("displayName", targetName), target.accessToken())
                .andExpect(status().isOk());
        jdbcTemplate.update("UPDATE users SET avatar_url = ? WHERE id = ?", avatar, target.userId());

        postJson("/api/v1/contacts", Map.of("userId", target.userId()), owner.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.avatarUrl").value(avatar))
                .andExpect(jsonPath("$.phone").doesNotExist());
        getWithAuth("/api/v1/contacts", owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].avatarUrl").value(avatar))
                .andExpect(jsonPath("$[0].phone").doesNotExist());
        patchWithAuth("/api/v1/contacts/" + target.userId(), Map.of("aliasName", "Friend"), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.aliasName").value("Friend"))
                .andExpect(jsonPath("$.phone").doesNotExist());
        getWithAuth("/api/v1/users/" + target.userId(), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.avatarUrl").value(avatar))
                .andExpect(jsonPath("$.phone").doesNotExist());
        // Having an incoming contact alone must not suffice either.
        getWithAuth("/api/v1/users/" + owner.userId(), target.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phone").doesNotExist());

        postJson("/api/v1/contacts", Map.of("userId", owner.userId()), target.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.phone").value(ownerPhone));
        getWithAuth("/api/v1/contacts", owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].phone").value(targetPhone));
        patchWithAuth("/api/v1/contacts/" + target.userId(), Map.of("aliasName", "Bestie"), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phone").value(targetPhone));

        deleteWithAuth("/api/v1/contacts/" + owner.userId(), target.accessToken())
                .andExpect(status().isNoContent());
        getWithAuth("/api/v1/contacts", owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].aliasName").value("Bestie"))
                .andExpect(jsonPath("$[0].phone").doesNotExist());
        getWithAuth("/api/v1/users/search?q=" + targetName, owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(target.userId().toString()))
                .andExpect(jsonPath("$[0].phone").doesNotExist());
    }

    @Test
    public void blockEdgeHidesPhoneAcrossContactProfileAndSearchSurfaces() throws Exception {
        String targetPhone = nextPhone();
        String targetName = "PrivTarget" + UUID.randomUUID().toString().substring(0, 8);
        String targetEmail = "privtarget-" + UUID.randomUUID() + "@example.com";
        String avatar = "/api/v1/files/avatars/privacy-target.png";
        Registered owner = register(nextPhone());
        Registered target = register(targetPhone);
        patchWithAuth("/api/v1/users/me", Map.of("displayName", targetName), target.accessToken())
                .andExpect(status().isOk());
        verifyEmail(target.userId(), targetEmail);
        jdbcTemplate.update("UPDATE users SET avatar_url = ? WHERE id = ?", avatar, target.userId());

        // Establish mutual contact, so the block must override an otherwise visible phone.
        postJson("/api/v1/contacts", Map.of("userId", owner.userId()), target.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.phone").doesNotExist());
        postJson("/api/v1/contacts", Map.of("userId", target.userId().toString()), owner.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.phone").value(targetPhone));
        getWithAuth("/api/v1/users/" + target.userId(), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phone").value(targetPhone));

        postJson("/api/v1/users/" + target.userId() + "/block", Map.of(), owner.accessToken())
                .andExpect(status().isNoContent());

        // Contact list: the row stays, but phone and avatar are hidden.
        String contactsBody = getWithAuth("/api/v1/contacts", owner.accessToken())
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode contacts = objectMapper.readTree(contactsBody);
        assertThat(contacts.size()).isEqualTo(1);
        JsonNode contactRow = contacts.get(0);
        assertThat(contactRow.path("contactUserId").asText()).isEqualTo(target.userId().toString());
        assertHidden(contactRow, "phone");
        assertHidden(contactRow, "avatarUrl");
        assertThat(contactsBody).doesNotContain(targetPhone);

        // Alias update response follows the same shape.
        String aliasBody = patchWithAuth("/api/v1/contacts/" + target.userId(),
                        Map.of("aliasName", "Blocked target"), owner.accessToken())
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode aliasRow = objectMapper.readTree(aliasBody);
        assertThat(aliasRow.path("aliasName").asText()).isEqualTo("Blocked target");
        assertHidden(aliasRow, "phone");
        assertHidden(aliasRow, "avatarUrl");
        assertThat(aliasBody).doesNotContain(targetPhone);

        // Public profile: no phone or avatar even though the contact row remains.
        String profileBody = getWithAuth("/api/v1/users/" + target.userId(), owner.accessToken())
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode profile = objectMapper.readTree(profileBody);
        assertThat(profile.path("id").asText()).isEqualTo(target.userId().toString());
        assertHidden(profile, "phone");
        assertHidden(profile, "avatarUrl");
        assertThat(profileBody).doesNotContain(targetPhone);

        // Display-name search, email lookup and exact phone lookup all omit the number.
        assertSearchHidesPhone("q", targetName, owner.accessToken(), target.userId(), targetPhone);
        assertSearchHidesPhone("email", targetEmail, owner.accessToken(), target.userId(), targetPhone);
        assertSearchHidesPhone("phone", targetPhone, owner.accessToken(), target.userId(), targetPhone);
    }

    // --------------------------------------------------------------- helpers

    private static String nextPhone() {
        return ItPhoneRanges.nextPhone(PhonePrivacyBlockIT.class);
    }

    private void verifyEmail(UUID userId, String email) {
        jdbcTemplate.update("UPDATE users SET email = ?, email_verified_at = ? WHERE id = ?",
                email, Timestamp.from(Instant.now()), userId);
    }

    private ResultActions deleteWithAuth(String path, String accessToken) throws Exception {
        return mockMvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken));
    }

    private void assertSearchHidesPhone(String parameter, String value, String accessToken,
                                        UUID targetId, String targetPhone) throws Exception {
        String body = mockMvc.perform(get("/api/v1/users/search")
                        .param(parameter, value)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode results = objectMapper.readTree(body);
        assertThat(results.size()).as("search ?%s= returns one hit", parameter).isEqualTo(1);
        JsonNode hit = results.get(0);
        assertThat(hit.path("id").asText()).isEqualTo(targetId.toString());
        assertHidden(hit, "phone");
        assertHidden(hit, "avatarUrl");
        assertThat(body).doesNotContain(targetPhone);
    }

    /** Nullable DTOs may omit the field or serialize JSON null; neither may carry a value. */
    private static void assertHidden(JsonNode node, String field) {
        JsonNode value = node.path(field);
        assertThat(value.isMissingNode() || value.isNull())
                .as("%s must be omitted or null in %s", field, node)
                .isTrue();
    }

    private static void assertMemberPayloadsHaveNoPhone(JsonNode members) {
        assertThat(members).isNotNull();
        assertThat(members.isArray()).isTrue();
        assertThat(members.size()).isGreaterThan(0);
        for (JsonNode member : members) {
            assertThat(member.has("phone"))
                    .as("member payload must not carry phone: %s", member)
                    .isFalse();
        }
    }

    private static void assertNoPhoneValue(String body, String... phones) {
        for (String phone : phones) {
            assertThat(body).doesNotContain(phone);
        }
    }

    private static JsonNode findById(JsonNode array, UUID id) {
        for (JsonNode value : array) {
            if (id.toString().equals(value.path("id").asText())) {
                return value;
            }
        }
        throw new AssertionError("Expected conversation missing from caller inbox");
    }
}
