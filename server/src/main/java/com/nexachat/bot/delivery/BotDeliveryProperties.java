package com.nexachat.bot.delivery;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Bounded resource/deadline settings for secure outbound webhook delivery.
 *
 * <p>All caps are conservative defaults and are validated at startup: an
 * out-of-range value fails configuration instead of silently weakening a
 * bound. The optional deployment encryption key is a base64-encoded 32-byte
 * AES-GCM key ({@code NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY}); a blank key keeps
 * polling/replying usable and leaves webhook configuration fail-closed, while a
 * supplied malformed key fails startup. The key is never included in
 * {@link #toString()} output.</p>
 */
@ConfigurationProperties(prefix = "nexachat.bot.delivery")
public class BotDeliveryProperties {

    private Dns dns = new Dns();
    private Http http = new Http();
    private Worker worker = new Worker();
    private Encryption encryption = new Encryption();

    public Dns getDns() {
        return dns;
    }

    public void setDns(Dns dns) {
        this.dns = dns == null ? new Dns() : dns;
    }

    public Http getHttp() {
        return http;
    }

    public void setHttp(Http http) {
        this.http = http == null ? new Http() : http;
    }

    public Worker getWorker() {
        return worker;
    }

    public void setWorker(Worker worker) {
        this.worker = worker == null ? new Worker() : worker;
    }

    public Encryption getEncryption() {
        return encryption;
    }

    public void setEncryption(Encryption encryption) {
        this.encryption = encryption == null ? new Encryption() : encryption;
    }

    /** Validates every section; throws {@link IllegalArgumentException} on an unsafe value. */
    public BotDeliveryProperties validate() {
        getDns().validate();
        getHttp().validate();
        getWorker().validate();
        getEncryption().validate();
        return this;
    }

    @Override
    public String toString() {
        return "BotDeliveryProperties{dns=" + dns + ", http=" + http
                + ", worker=" + worker + ", encryption=" + encryption + '}';
    }

    /** Bounded DNS resolution: at most two cooperative threads, a bounded queue and a 2s deadline. */
    public static class Dns {
        private int threads = 2;
        private int queueCapacity = 16;
        private int timeoutMs = 2_000;
        private int maxAnswers = 8;

        public int getThreads() {
            return threads;
        }

        public void setThreads(int threads) {
            this.threads = threads;
        }

        public int getQueueCapacity() {
            return queueCapacity;
        }

        public void setQueueCapacity(int queueCapacity) {
            this.queueCapacity = queueCapacity;
        }

        public int getTimeoutMs() {
            return timeoutMs;
        }

        public void setTimeoutMs(int timeoutMs) {
            this.timeoutMs = timeoutMs;
        }

        public int getMaxAnswers() {
            return maxAnswers;
        }

        public void setMaxAnswers(int maxAnswers) {
            this.maxAnswers = maxAnswers;
        }

        void validate() {
            if (threads < 1 || threads > 2) {
                throw new IllegalArgumentException("nexachat.bot.delivery.dns.threads must be 1..2");
            }
            if (queueCapacity < 1 || queueCapacity > 64) {
                throw new IllegalArgumentException("nexachat.bot.delivery.dns.queue-capacity must be 1..64");
            }
            if (timeoutMs < 100 || timeoutMs > 5_000) {
                throw new IllegalArgumentException("nexachat.bot.delivery.dns.timeout-ms must be 100..5000");
            }
            if (maxAnswers < 1 || maxAnswers > 8) {
                throw new IllegalArgumentException("nexachat.bot.delivery.dns.max-answers must be 1..8");
            }
        }

        @Override
        public String toString() {
            return "Dns{threads=" + threads + ", queueCapacity=" + queueCapacity
                    + ", timeoutMs=" + timeoutMs + ", maxAnswers=" + maxAnswers + '}';
        }
    }

    /** Hard deadlines and byte/entry caps for one outbound HTTPS attempt. */
    public static class Http {
        private int poolTimeoutMs = 1_000;
        private int connectTimeoutMs = 2_000;
        private int tlsHandshakeTimeoutMs = 2_000;
        private int readTimeoutMs = 4_000;
        private int totalTimeoutMs = 10_000;
        private int globalConcurrency = 4;
        private int requestMaxBytes = 64 * 1024;
        private int responseMaxBytes = 4 * 1024;
        private int maxHeaderBytes = 16 * 1024;
        private int maxHeaderCount = 64;
        private int maxHeaderLineBytes = 8 * 1024;

        public int getPoolTimeoutMs() {
            return poolTimeoutMs;
        }

        public void setPoolTimeoutMs(int poolTimeoutMs) {
            this.poolTimeoutMs = poolTimeoutMs;
        }

        public int getConnectTimeoutMs() {
            return connectTimeoutMs;
        }

        public void setConnectTimeoutMs(int connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
        }

        public int getTlsHandshakeTimeoutMs() {
            return tlsHandshakeTimeoutMs;
        }

        public void setTlsHandshakeTimeoutMs(int tlsHandshakeTimeoutMs) {
            this.tlsHandshakeTimeoutMs = tlsHandshakeTimeoutMs;
        }

        public int getReadTimeoutMs() {
            return readTimeoutMs;
        }

        public void setReadTimeoutMs(int readTimeoutMs) {
            this.readTimeoutMs = readTimeoutMs;
        }

        public int getTotalTimeoutMs() {
            return totalTimeoutMs;
        }

        public void setTotalTimeoutMs(int totalTimeoutMs) {
            this.totalTimeoutMs = totalTimeoutMs;
        }

        public int getGlobalConcurrency() {
            return globalConcurrency;
        }

        public void setGlobalConcurrency(int globalConcurrency) {
            this.globalConcurrency = globalConcurrency;
        }

        public int getRequestMaxBytes() {
            return requestMaxBytes;
        }

        public void setRequestMaxBytes(int requestMaxBytes) {
            this.requestMaxBytes = requestMaxBytes;
        }

        public int getResponseMaxBytes() {
            return responseMaxBytes;
        }

        public void setResponseMaxBytes(int responseMaxBytes) {
            this.responseMaxBytes = responseMaxBytes;
        }

        public int getMaxHeaderBytes() {
            return maxHeaderBytes;
        }

        public void setMaxHeaderBytes(int maxHeaderBytes) {
            this.maxHeaderBytes = maxHeaderBytes;
        }

        public int getMaxHeaderCount() {
            return maxHeaderCount;
        }

        public void setMaxHeaderCount(int maxHeaderCount) {
            this.maxHeaderCount = maxHeaderCount;
        }

        public int getMaxHeaderLineBytes() {
            return maxHeaderLineBytes;
        }

        public void setMaxHeaderLineBytes(int maxHeaderLineBytes) {
            this.maxHeaderLineBytes = maxHeaderLineBytes;
        }

        void validate() {
            if (poolTimeoutMs < 50 || poolTimeoutMs > 5_000) {
                throw new IllegalArgumentException("nexachat.bot.delivery.http.pool-timeout-ms must be 50..5000");
            }
            if (connectTimeoutMs < 50 || connectTimeoutMs > 5_000) {
                throw new IllegalArgumentException("nexachat.bot.delivery.http.connect-timeout-ms must be 50..5000");
            }
            if (tlsHandshakeTimeoutMs < 50 || tlsHandshakeTimeoutMs > 5_000) {
                throw new IllegalArgumentException("nexachat.bot.delivery.http.tls-handshake-timeout-ms must be 50..5000");
            }
            if (readTimeoutMs < 50 || readTimeoutMs > 5_000) {
                throw new IllegalArgumentException("nexachat.bot.delivery.http.read-timeout-ms must be 50..5000");
            }
            if (totalTimeoutMs < 100 || totalTimeoutMs > 10_000) {
                throw new IllegalArgumentException("nexachat.bot.delivery.http.total-timeout-ms must be 100..10000");
            }
            if (globalConcurrency < 1 || globalConcurrency > 4) {
                throw new IllegalArgumentException("nexachat.bot.delivery.http.global-concurrency must be 1..4");
            }
            if (requestMaxBytes < 1 || requestMaxBytes > 64 * 1024) {
                throw new IllegalArgumentException("nexachat.bot.delivery.http.request-max-bytes must be 1..65536");
            }
            if (responseMaxBytes < 1 || responseMaxBytes > 4 * 1024) {
                throw new IllegalArgumentException("nexachat.bot.delivery.http.response-max-bytes must be 1..4096");
            }
            if (maxHeaderBytes < 512 || maxHeaderBytes > 16 * 1024) {
                throw new IllegalArgumentException("nexachat.bot.delivery.http.max-header-bytes must be 512..16384");
            }
            if (maxHeaderCount < 1 || maxHeaderCount > 64) {
                throw new IllegalArgumentException("nexachat.bot.delivery.http.max-header-count must be 1..64");
            }
            if (maxHeaderLineBytes < 128 || maxHeaderLineBytes > 16 * 1024) {
                throw new IllegalArgumentException("nexachat.bot.delivery.http.max-header-line-bytes must be 128..16384");
            }
        }

        @Override
        public String toString() {
            return "Http{poolTimeoutMs=" + poolTimeoutMs + ", connectTimeoutMs=" + connectTimeoutMs
                    + ", tlsHandshakeTimeoutMs=" + tlsHandshakeTimeoutMs
                    + ", readTimeoutMs=" + readTimeoutMs + ", totalTimeoutMs=" + totalTimeoutMs
                    + ", globalConcurrency=" + globalConcurrency
                    + ", requestMaxBytes=" + requestMaxBytes + ", responseMaxBytes=" + responseMaxBytes
                    + ", maxHeaderBytes=" + maxHeaderBytes + ", maxHeaderCount=" + maxHeaderCount
                    + ", maxHeaderLineBytes=" + maxHeaderLineBytes + '}';
        }
    }

    /** Durable worker retry/lease/retention bounds (used by the webhook worker). */
    public static class Worker {
        private int leaseSeconds = 30;
        private int retryMaxSeconds = 300;
        private int ttlHours = 24;
        private int cleanupLimit = 200;

        public int getLeaseSeconds() {
            return leaseSeconds;
        }

        public void setLeaseSeconds(int leaseSeconds) {
            this.leaseSeconds = leaseSeconds;
        }

        public int getRetryMaxSeconds() {
            return retryMaxSeconds;
        }

        public void setRetryMaxSeconds(int retryMaxSeconds) {
            this.retryMaxSeconds = retryMaxSeconds;
        }

        public int getTtlHours() {
            return ttlHours;
        }

        public void setTtlHours(int ttlHours) {
            this.ttlHours = ttlHours;
        }

        public int getCleanupLimit() {
            return cleanupLimit;
        }

        public void setCleanupLimit(int cleanupLimit) {
            this.cleanupLimit = cleanupLimit;
        }

        void validate() {
            if (leaseSeconds < 5 || leaseSeconds > 120) {
                throw new IllegalArgumentException("nexachat.bot.delivery.worker.lease-seconds must be 5..120");
            }
            if (retryMaxSeconds < 1 || retryMaxSeconds > 300) {
                throw new IllegalArgumentException("nexachat.bot.delivery.worker.retry-max-seconds must be 1..300");
            }
            if (ttlHours < 1 || ttlHours > 24) {
                throw new IllegalArgumentException("nexachat.bot.delivery.worker.ttl-hours must be 1..24");
            }
            if (cleanupLimit < 1 || cleanupLimit > 200) {
                throw new IllegalArgumentException("nexachat.bot.delivery.worker.cleanup-limit must be 1..200");
            }
        }

        @Override
        public String toString() {
            return "Worker{leaseSeconds=" + leaseSeconds + ", retryMaxSeconds=" + retryMaxSeconds
                    + ", ttlHours=" + ttlHours + ", cleanupLimit=" + cleanupLimit + '}';
        }
    }

    /** Stable deployment encryption key settings; never logs or prints the key material. */
    public static class Encryption {
        private String key = "";
        private int keyVersion = 1;

        public String getKey() {
            return key;
        }

        public void setKey(String key) {
            this.key = key == null ? "" : key.strip();
        }

        public int getKeyVersion() {
            return keyVersion;
        }

        public void setKeyVersion(int keyVersion) {
            this.keyVersion = keyVersion;
        }

        /** True when a key was supplied; false keeps webhook configuration fail-closed. */
        public boolean isConfigured() {
            return key != null && !key.isBlank();
        }

        /** Decoded 32-byte key, or empty when no key is configured. */
        public byte[] decodedKeyOrEmpty() {
            if (!isConfigured()) {
                return new byte[0];
            }
            return decode(key);
        }

        void validate() {
            if (keyVersion < 1) {
                throw new IllegalArgumentException("nexachat.bot.delivery.encryption.key-version must be positive");
            }
            if (isConfigured()) {
                decode(key);
            }
        }

        private static byte[] decode(String value) {
            byte[] decoded;
            try {
                decoded = Base64.getDecoder().decode(value.getBytes(StandardCharsets.US_ASCII));
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException(
                        "nexachat.bot.delivery.encryption.key must be valid base64");
            }
            if (decoded.length != 32) {
                throw new IllegalArgumentException(
                        "nexachat.bot.delivery.encryption.key must decode to exactly 32 bytes");
            }
            return decoded;
        }

        @Override
        public String toString() {
            return "Encryption{key=" + (isConfigured() ? "<redacted>" : "<empty>")
                    + ", keyVersion=" + keyVersion + '}';
        }
    }
}
