package com.nexachat.conversation;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.conversation.dto.InboxConversationRow;
import com.nexachat.conversation.dto.InboxEntry;
import com.nexachat.presence.service.PresenceService;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.conversation.controller.ConversationInboxController;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.InboxHydrationRepository;
import com.nexachat.conversation.service.InboxService;
/** Omitting limit defaults GET /api/v1/conversations to 50 with X-Next-Cursor while keeping array body. */
public class InboxServicePaginationTest {

    @Test
    public void omittingLimitDefaultsToFiftyWithNextCursorHeader() {
        ConversationMemberRepository members = mock(ConversationMemberRepository.class);
        InboxHydrationRepository hydration = mock(InboxHydrationRepository.class);
        PresenceService presence = mock(PresenceService.class);
        InboxService service = new InboxService(
                members, hydration, presence, Clock.fixed(Instant.parse("2026-12-09T00:00:00Z"), ZoneOffset.UTC));
        ConversationInboxController controller = new ConversationInboxController(service);

        UUID userId = UUID.randomUUID();
        List<InboxConversationRow> fiftyOneRows = new ArrayList<>(51);
        for (int i = 0; i < 51; i++) {
            fiftyOneRows.add(new InboxConversationRow(
                    UUID.randomUUID(), Conversation.Type.DIRECT, null, null, null,
                    100L - i, Instant.parse("2026-12-01T00:00:00Z"), 0L,
                    false, null, false, false, null));
        }
        when(members.findInboxConversationsPage(
                eq(userId), any(), any(), any(), any(), eq(false), eq(PageRequest.of(0, 51))))
                .thenReturn(fiftyOneRows);
        lenient().when(hydration.findMemberHydration(eq(userId), anyCollection())).thenReturn(List.of());
        lenient().when(hydration.findLastMessages(anyCollection())).thenReturn(List.of());
        lenient().when(presence.peerPresenceFromRows(anyCollection(), anyCollection())).thenReturn(Map.of());

        ResponseEntity<List<InboxEntry>> response = controller.inbox(
                new JwtPrincipal(userId), null, null, null, null);

        assertThat(response.getBody()).hasSize(50);
        assertThat(response.getHeaders().getFirst("X-Next-Cursor")).isNotBlank();
    }
}
