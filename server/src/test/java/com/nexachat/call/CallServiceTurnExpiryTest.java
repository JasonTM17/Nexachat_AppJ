package com.nexachat.call;

import com.nexachat.auth.service.RateLimitService;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.message.service.CallSystemMessageWriter;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.ResponseEntity;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.call.config.CallIceConfig;
import com.nexachat.call.controller.CallRestController;
import com.nexachat.call.dto.CallOfferResponse;
import com.nexachat.call.model.CallSession;
import com.nexachat.call.model.CallSignal;
import com.nexachat.call.repository.CallRecordRepository;
import com.nexachat.call.service.CallRegistry;
import com.nexachat.call.service.CallService;
import com.nexachat.call.service.GroupCallLeaseService;
import com.nexachat.call.support.TurnCredentials;
/** B2-T1: Per-request TURN minting remains valid across T+25h clock skew with no-store headers. */
public class CallServiceTurnExpiryTest {

    @Test
    public void iceConfigAndOfferMintFreshTurnCredentialsAfterTwentyFiveHours() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-09T00:00:00Z"));
        UUID callId = UUID.randomUUID();
        UUID conversationId = UUID.randomUUID();
        UUID callerId = UUID.randomUUID();
        UUID calleeId = UUID.randomUUID();
        CallRegistry mockRegistry = mock(CallRegistry.class);
        CallSession ringing = CallSession.ringing(callId, conversationId, callerId, calleeId, clock.instant());
        CallSignal.Sdp sdp = new CallSignal.Sdp("offer", "v=0\r\n");
        when(mockRegistry.find(callId)).thenReturn(Optional.of(ringing));
        when(mockRegistry.findOffer(callId)).thenReturn(Optional.of(sdp));

        CallService service = new CallService(
                mockRegistry,
                mock(CallRecordRepository.class),
                mock(ConversationRepository.class),
                mock(ConversationMemberRepository.class),
                mock(RateLimitService.class),
                mock(CallSystemMessageWriter.class),
                mock(UserRepository.class),
                mock(ApplicationEventPublisher.class),
                "stun:stun.l.google.com:19302",
                "turn:turn.example.com:3478?transport=udp",
                "", "", "shared-turn-secret",
                3600L,
                clock,
                mock(UserBlockRepository.class),
                mock(GroupCallLeaseService.class));
        CallRestController controller = new CallRestController(service);

        CallIceConfig t0Config = service.iceConfig();
        long t0Expiry = parseExpiry(t0Config.iceServers().get(1).username());
        assertThat(t0Expiry).isEqualTo(clock.instant().getEpochSecond() + 3600L);
        assertThat(t0Config.ttlSeconds()).isEqualTo(3600);

        clock.advance(Duration.ofHours(25));

        ResponseEntity<CallIceConfig> iceResponse = controller.iceConfig(new com.nexachat.common.dto.JwtPrincipal(calleeId));
        assertThat(iceResponse.getHeaders().getCacheControl()).contains("no-store");
        CallIceConfig t25Config = iceResponse.getBody();
        assertThat(t25Config).isNotNull();
        CallIceConfig.IceServer turnAt25h = t25Config.iceServers().get(1);
        long t25Expiry = parseExpiry(turnAt25h.username());
        assertThat(t25Expiry).isEqualTo(clock.instant().getEpochSecond() + 3600L);
        assertThat(t25Expiry).isGreaterThan(clock.instant().getEpochSecond());
        assertThat(turnAt25h.credential())
                .isEqualTo(TurnCredentials.ephemeralCredential("shared-turn-secret", turnAt25h.username()));

        ResponseEntity<CallOfferResponse> offerResponse = controller.offer(
                new com.nexachat.common.dto.JwtPrincipal(calleeId), callId);
        assertThat(offerResponse.getHeaders().getCacheControl()).contains("no-store");
        assertThat(offerResponse.getBody()).isNotNull();
        CallIceConfig.IceServer offerTurn = offerResponse.getBody().iceConfig().iceServers().get(1);
        assertThat(parseExpiry(offerTurn.username())).isEqualTo(clock.instant().getEpochSecond() + 3600L);
    }

    private static long parseExpiry(String username) {
        return Long.parseLong(username.substring(0, username.indexOf(':')));
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant initial) {
            this.current = initial;
        }

        public void advance(Duration delta) {
            current = current.plus(delta);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
