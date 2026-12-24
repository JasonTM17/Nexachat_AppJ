package com.nexachat.call.config;

import java.util.List;
/**
 * ICE server settings handed to clients with each call offer. TURN entries may
 * carry authenticated {@code username}/{@code credential}; STUN entries leave
 * both null and older clients keep parsing them exactly as before.
 */
public record CallIceConfig(List<IceServer> iceServers, int ttlSeconds) {

    public record IceServer(List<String> urls, String username, String credential) {

        /** Unauthenticated (STUN-style) server; username and credential stay null. */
        public IceServer(List<String> urls) {
            this(urls, null, null);
        }
    }
}
