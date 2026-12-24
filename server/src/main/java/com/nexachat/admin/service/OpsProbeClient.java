package com.nexachat.admin.service;

import java.time.Instant;
/**
 * Narrow outbound boundary for the Ops/Release dashboard: one bounded GET and
 * one TLS certificate expiry probe. Injected so tests can supply deterministic
 * peers without touching the network.
 */
public interface OpsProbeClient {

    /** Marker for transport-level failures (DNS, connect, TLS, timeout). */
    int UNREACHABLE = -1;

    record HttpResult(int status, String body) {
        public boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    /**
     * @param status {@code OK} or a short error code ({@code TLS_ERROR},
     *               {@code UNREACHABLE}, {@code NOT_HTTPS})
     */
    record CertificateInfo(String status, Instant notAfter) {
    }

    HttpResult get(String url);

    CertificateInfo certificate(String url);
}
