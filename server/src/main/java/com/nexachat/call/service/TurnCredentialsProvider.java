package com.nexachat.call.service;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import com.nexachat.call.config.CallIceConfig;
import com.nexachat.call.support.TurnCredentials;
/**
 * Mints fresh WebRTC ICE / TURN server configurations per request so ephemeral
 * coturn HMAC credentials never expire inside a long-lived JVM process.
 */
@Component
public class TurnCredentialsProvider {

    private final List<String> stunUrls;
    private final String turnUrls;
    private final String turnUsername;
    private final String turnCredential;
    private final String turnSharedSecret;
    private final long ttlSeconds;
    private final Clock clock;

    @Autowired
    public TurnCredentialsProvider(
            @Value("${nexachat.calls.ice-servers:stun:stun.l.google.com:19302}") String iceServers,
            @Value("${nexachat.calls.turn-urls:}") String turnUrls,
            @Value("${nexachat.calls.turn-username:}") String turnUsername,
            @Value("${nexachat.calls.turn-credential:}") String turnCredential,
            @Value("${nexachat.calls.turn-shared-secret:}") String turnSharedSecret,
            @Value("${nexachat.calls.ice-ttl-seconds:3600}") long ttlSeconds,
            ObjectProvider<Clock> clockProvider) {
        this(iceServers, turnUrls, turnUsername, turnCredential, turnSharedSecret,
                ttlSeconds, clockProvider.getIfAvailable(Clock::systemUTC));
    }

    public TurnCredentialsProvider(
            String iceServers,
            String turnUrls,
            String turnUsername,
            String turnCredential,
            String turnSharedSecret,
            long ttlSeconds,
            Clock clock) {
        List<String> urls = List.of((iceServers == null ? "" : iceServers).split(",")).stream()
                .map(String::trim)
                .filter(url -> !url.isEmpty())
                .toList();
        if (urls.isEmpty()) {
            throw new IllegalArgumentException("At least one ICE server URL is required");
        }
        this.stunUrls = List.copyOf(urls);
        this.turnUrls = turnUrls;
        this.turnUsername = turnUsername;
        this.turnCredential = turnCredential;
        this.turnSharedSecret = turnSharedSecret;
        this.ttlSeconds = Math.max(1L, ttlSeconds);
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    /** Returns an ICE configuration whose ephemeral TURN credentials start valid now. */
    public CallIceConfig currentIceConfig() {
        List<CallIceConfig.IceServer> servers = new ArrayList<>(2);
        servers.add(new CallIceConfig.IceServer(stunUrls));
        CallIceConfig.IceServer turnServer = TurnCredentials.turnServer(
                turnUrls, turnUsername, turnCredential, turnSharedSecret, ttlSeconds, clock);
        if (turnServer != null) {
            servers.add(turnServer);
        }
        int clampedTtl = (int) Math.min(Integer.MAX_VALUE, ttlSeconds);
        return new CallIceConfig(List.copyOf(servers), clampedTtl);
    }
}
