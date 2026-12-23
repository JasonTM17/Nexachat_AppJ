package com.nexachat.bot.delivery;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Focused policy/configuration evidence for plan 03-08 Task 1: canonical HTTPS
 * URL validation (IDN, ports, no userinfo/query/fragment/IP/numeric/local
 * hosts), all-answer public DNS classification (IPv4 IANA special ranges,
 * IPv6 mapped/transition/Teredo/6to4/documentation/ULA/link-local/multicast),
 * mixed-answer rejection, frozen destination addresses, bounded DNS threads
 * that stay capped when a lookup ignores interruption, and validated bounded
 * delivery properties.
 */
class WebhookDestinationPolicyTest {

    private static final InetAddress PUBLIC_V4 = address("93.184.216.34");
    private static final InetAddress PUBLIC_V6 = address("2606:4700:4700::1111");

    private final List<AutoCloseable> closeables = new ArrayList<>();

    @AfterEach
    void tearDown() throws Exception {
        for (AutoCloseable closeable : closeables) {
            closeable.close();
        }
    }

    private static InetAddress address(String literal) {
        try {
            return InetAddress.getByName(literal);
        } catch (UnknownHostException ex) {
            throw new AssertionError("bad test literal " + literal, ex);
        }
    }

    private WebhookDestinationPolicy policyReturning(InetAddress... answers) {
        WebhookDestinationPolicy policy = new WebhookDestinationPolicy(host -> List.of(answers), 8);
        closeables.add(policy);
        return policy;
    }

    private WebhookDestinationPolicy rejectingLookupPolicy() {
        WebhookDestinationPolicy policy = new WebhookDestinationPolicy(host -> {
            throw new AssertionError("DNS lookup must not run for a rejected URL");
        }, 8);
        closeables.add(policy);
        return policy;
    }

    @Test
    void acceptsCanonicalPublicHttpsAndFreezesAnswers() {
        List<InetAddress> mutable = new ArrayList<>(List.of(PUBLIC_V4, PUBLIC_V6));
        WebhookDestinationPolicy policy = new WebhookDestinationPolicy(host -> mutable, 8);
        closeables.add(policy);

        WebhookDestinationPolicy.PinnedDestination destination =
                policy.resolve("https://Webhooks.Example.COM/hook");

        assertThat(destination.hostname()).isEqualTo("webhooks.example.com");
        assertThat(destination.port()).isEqualTo(443);
        assertThat(destination.canonicalUri().toString()).isEqualTo("https://webhooks.example.com/hook");
        assertThat(destination.addresses()).containsExactly(PUBLIC_V4, PUBLIC_V6);
        mutable.clear();
        assertThat(destination.addresses()).containsExactly(PUBLIC_V4, PUBLIC_V6);
        assertThatThrownBy(() -> destination.addresses().add(PUBLIC_V4))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void acceptsIdnHostnameAnd8443PortPreservingEscapedPath() {
        WebhookDestinationPolicy.PinnedDestination destination =
                policyReturning(PUBLIC_V4).resolve("https://bücher.example.com:8443/a%20b/hook");

        assertThat(destination.hostname()).isEqualTo("xn--bcher-kva.example.com");
        assertThat(destination.port()).isEqualTo(8443);
        assertThat(destination.canonicalUri().toString())
                .isEqualTo("https://xn--bcher-kva.example.com:8443/a%20b/hook");
    }

    @Test
    void resolvesQuerylessUrlWithImplicitRootPath() {
        WebhookDestinationPolicy.PinnedDestination destination =
                policyReturning(PUBLIC_V4).resolve("https://example.com");
        assertThat(destination.canonicalUri().toString()).isEqualTo("https://example.com/");
        assertThat(destination.port()).isEqualTo(443);
    }

    @Test
    void rejectsMalformedSchemeAndAuthority() {
        WebhookDestinationPolicy policy = rejectingLookupPolicy();

        assertRejected(policy, null, WebhookDestinationPolicy.CODE_INVALID_URL);
        assertRejected(policy, "", WebhookDestinationPolicy.CODE_INVALID_URL);
        assertRejected(policy, "https://example.com/" + "a".repeat(2050),
                WebhookDestinationPolicy.CODE_URL_TOO_LONG);
        assertRejected(policy, "http://example.com/hook", WebhookDestinationPolicy.CODE_INVALID_SCHEME);
        assertRejected(policy, "ftp://example.com/hook", WebhookDestinationPolicy.CODE_INVALID_SCHEME);
        assertRejected(policy, "https://user:pass@example.com/hook",
                WebhookDestinationPolicy.CODE_USERINFO_NOT_ALLOWED);
        assertRejected(policy, "https://example.com/hook?x=1", WebhookDestinationPolicy.CODE_QUERY_NOT_ALLOWED);
        assertRejected(policy, "https://example.com/hook?", WebhookDestinationPolicy.CODE_QUERY_NOT_ALLOWED);
        assertRejected(policy, "https://example.com/hook#frag",
                WebhookDestinationPolicy.CODE_FRAGMENT_NOT_ALLOWED);
        assertRejected(policy, "https://example.com/hook with space",
                WebhookDestinationPolicy.CODE_INVALID_URL);
        assertRejected(policy, "https://example.com/hook\\evil", WebhookDestinationPolicy.CODE_INVALID_URL);
        assertRejected(policy, "https:///hook", WebhookDestinationPolicy.CODE_INVALID_HOST);
        assertRejected(policy, "https://example.com:/hook", WebhookDestinationPolicy.CODE_INVALID_PORT);
        assertRejected(policy, "https://example.com:80/hook", WebhookDestinationPolicy.CODE_INVALID_PORT);
        assertRejected(policy, "https://example.com:8444/hook", WebhookDestinationPolicy.CODE_INVALID_PORT);
        assertRejected(policy, "https://example.com:0443/hook", WebhookDestinationPolicy.CODE_INVALID_PORT);
        assertRejected(policy, "https://example.com:abc/hook", WebhookDestinationPolicy.CODE_INVALID_PORT);
        assertRejected(policy, "https://example.com./hook", WebhookDestinationPolicy.CODE_INVALID_HOST);
        assertRejected(policy, "https://foo..example.com/hook", WebhookDestinationPolicy.CODE_INVALID_HOST);
        assertRejected(policy, "https://-bad.example.com/hook", WebhookDestinationPolicy.CODE_INVALID_HOST);
        assertRejected(policy, "https://bad-.example.com/hook", WebhookDestinationPolicy.CODE_INVALID_HOST);
        assertRejected(policy, "https://exa_mple.com/hook", WebhookDestinationPolicy.CODE_INVALID_HOST);
        assertRejected(policy, "https://example%2ecom/hook", WebhookDestinationPolicy.CODE_INVALID_HOST);
    }

    @Test
    void rejectsIpNumericAndLocalHosts() {
        WebhookDestinationPolicy policy = rejectingLookupPolicy();

        for (String host : List.of("127.0.0.1", "2130706433", "0x7f000001", "0x7f.0.0.1",
                "127.1", "0177.0.0.1", "192.168.1.10", "8.8.8.8", "example.123")) {
            assertRejected(policy, "https://" + host + "/hook", WebhookDestinationPolicy.CODE_IP_NOT_ALLOWED);
        }
        for (String url : List.of("https://[::1]/hook", "https://[2001:4860:4860::8888]/hook",
                "https://[::ffff:127.0.0.1]/hook")) {
            assertRejected(policy, url, WebhookDestinationPolicy.CODE_IP_NOT_ALLOWED);
        }
        for (String host : List.of("localhost", "foo.localhost", "foo.local", "foo.internal",
                "foo.test", "foo.example", "foo.invalid", "foo.home.arpa", "singlelabel")) {
            assertRejected(policy, "https://" + host + "/hook",
                    WebhookDestinationPolicy.CODE_LOCAL_HOST_NOT_ALLOWED);
        }
    }

    @Test
    void rejectsAnySpecialOrPrivateIpv4AnswerInMixedResolution() {
        String[] forbidden = {
                "0.1.2.3", "10.0.0.1", "100.64.0.1", "100.127.255.254", "127.0.0.1",
                "169.254.169.254", "172.16.0.1", "172.31.255.255", "192.0.0.1", "192.0.2.1",
                "192.31.196.1", "192.52.193.1", "192.88.99.1", "192.168.1.1", "192.175.48.1",
                "198.18.0.1", "198.19.255.255", "198.51.100.1", "203.0.113.1", "224.0.0.1",
                "240.0.0.1", "255.255.255.255"};
        for (String candidate : forbidden) {
            InetAddress bad = address(candidate);
            assertThat(WebhookDestinationPolicy.isPublicAddress(bad)).as(candidate).isFalse();
            WebhookDestinationPolicy policy = policyReturning(PUBLIC_V4, bad);
            assertRejected(policy, "https://webhook.example.com/hook",
                    WebhookDestinationPolicy.CODE_NON_PUBLIC_ADDRESS);
            WebhookDestinationPolicy reverse = policyReturning(bad, PUBLIC_V4);
            assertRejected(reverse, "https://webhook.example.com/hook",
                    WebhookDestinationPolicy.CODE_NON_PUBLIC_ADDRESS);
        }
    }

    @Test
    void acceptsPublicIpv4Answers() {
        for (String literal : List.of("1.1.1.1", "8.8.8.8", "93.184.216.34",
                "172.32.0.1", "100.128.0.1", "198.20.0.1", "203.0.114.1")) {
            assertThat(WebhookDestinationPolicy.isPublicAddress(address(literal))).as(literal).isTrue();
        }
        WebhookDestinationPolicy.PinnedDestination destination =
                policyReturning(address("8.8.8.8"), address("1.1.1.1"))
                        .resolve("https://webhook.example.com/hook");
        assertThat(destination.addresses()).hasSize(2);
    }

    @Test
    void rejectsAnySpecialMappedTransitionOrLocalIpv6Answer() {
        String[] forbidden = {
                "::", "::1", "::ffff:127.0.0.1", "::ffff:10.0.0.1", "64:ff9b::1", "100::1",
                "2001::1", "2001:0:4136:e378:8000:63bf:3fff:fdd2", "2001:10::1",
                "2001:db8::1", "2001:4:112::1", "2002::1", "2620:4f:8000::1",
                "3fff::1", "5f00::1", "fc00::1", "fd00::1", "fe80::1", "fec0::1", "ff02::1"};
        for (String candidate : forbidden) {
            InetAddress bad = address(candidate);
            assertThat(WebhookDestinationPolicy.isPublicAddress(bad)).as(candidate).isFalse();
            WebhookDestinationPolicy policy = policyReturning(PUBLIC_V6, bad);
            assertRejected(policy, "https://webhook.example.com/hook",
                    WebhookDestinationPolicy.CODE_NON_PUBLIC_ADDRESS);
        }
        for (String literal : List.of("2606:4700:4700::1111", "2001:4860:4860::8888",
                "2a00:1450:4001::1")) {
            assertThat(WebhookDestinationPolicy.isPublicAddress(address(literal))).as(literal).isTrue();
        }
    }

    @Test
    void rejectsEmptyOverLimitAndFailedDnsAnswers() {
        WebhookDestinationPolicy empty = new WebhookDestinationPolicy(host -> List.of(), 8);
        closeables.add(empty);
        assertRejected(empty, "https://webhook.example.com/hook", WebhookDestinationPolicy.CODE_DNS_FAILED);

        WebhookDestinationPolicy nullAnswers = new WebhookDestinationPolicy(host -> null, 8);
        closeables.add(nullAnswers);
        assertRejected(nullAnswers, "https://webhook.example.com/hook", WebhookDestinationPolicy.CODE_DNS_FAILED);

        List<InetAddress> nine = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            nine.add(address("8.8." + i + ".1"));
        }
        WebhookDestinationPolicy tooMany = new WebhookDestinationPolicy(host -> nine, 8);
        closeables.add(tooMany);
        assertRejected(tooMany, "https://webhook.example.com/hook",
                WebhookDestinationPolicy.CODE_DNS_ANSWER_LIMIT);

        WebhookDestinationPolicy unknown = new WebhookDestinationPolicy(host -> {
            throw new UnknownHostException("nope");
        }, 8);
        closeables.add(unknown);
        assertRejected(unknown, "https://webhook.example.com/hook", WebhookDestinationPolicy.CODE_DNS_FAILED);

        WebhookDestinationPolicy runtimeFailure = new WebhookDestinationPolicy(host -> {
            throw new IllegalStateException("boom");
        }, 8);
        closeables.add(runtimeFailure);
        assertRejected(runtimeFailure, "https://webhook.example.com/hook",
                WebhookDestinationPolicy.CODE_DNS_FAILED);

        WebhookDestinationPolicy withNullAnswer = new WebhookDestinationPolicy(
                host -> java.util.Arrays.asList(PUBLIC_V4, null), 8);
        closeables.add(withNullAnswer);
        assertRejected(withNullAnswer, "https://webhook.example.com/hook",
                WebhookDestinationPolicy.CODE_NON_PUBLIC_ADDRESS);
    }

    @Test
    void deduplicatesIdenticalAnswersButStillRejectsMixedAnswerSets() {
        WebhookDestinationPolicy.PinnedDestination destination =
                policyReturning(PUBLIC_V4, PUBLIC_V4, PUBLIC_V6).resolve("https://webhook.example.com/hook");
        assertThat(destination.addresses()).containsExactly(PUBLIC_V4, PUBLIC_V6);

        WebhookDestinationPolicy mixed = policyReturning(PUBLIC_V4, PUBLIC_V4, address("10.1.2.3"));
        assertRejected(mixed, "https://webhook.example.com/hook",
                WebhookDestinationPolicy.CODE_NON_PUBLIC_ADDRESS);
    }

    @Test
    void pinnedDestinationStaysFrozenAcrossLaterDnsRebinding() {
        AtomicInteger calls = new AtomicInteger();
        WebhookDestinationPolicy policy = new WebhookDestinationPolicy(host -> {
            if (calls.incrementAndGet() == 1) {
                return List.of(PUBLIC_V4);
            }
            return List.of(address("10.0.0.5"));
        }, 8);
        closeables.add(policy);

        WebhookDestinationPolicy.PinnedDestination first = policy.resolve("https://webhook.example.com/hook");
        assertThat(first.addresses()).containsExactly(PUBLIC_V4);
        assertRejected(policy, "https://webhook.example.com/hook",
                WebhookDestinationPolicy.CODE_NON_PUBLIC_ADDRESS);
        assertThat(first.addresses()).containsExactly(PUBLIC_V4);
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void rejectsTamperedPinnedDestinationConstruction() {
        assertThatThrownBy(() -> new WebhookDestinationPolicy.PinnedDestination(
                java.net.URI.create("https://webhook.example.com/hook"),
                "webhook.example.com", 443, List.of(address("10.0.0.1"))))
                .isInstanceOf(WebhookDestinationPolicy.InvalidDestinationException.class)
                .satisfies(ex -> assertThat(((WebhookDestinationPolicy.InvalidDestinationException) ex).code())
                        .isEqualTo(WebhookDestinationPolicy.CODE_NON_PUBLIC_ADDRESS));
    }

    @Test
    void boundedDnsExecutorKeepsThreadsCappedWhenLookupIgnoresInterrupt() throws Exception {
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        Set<String> rawThreads = java.util.concurrent.ConcurrentHashMap.newKeySet();
        AtomicInteger rawCalls = new AtomicInteger();
        WebhookDestinationPolicy.BoundedDnsLookup dns =
                new WebhookDestinationPolicy.BoundedDnsLookup(hostname -> {
                    rawCalls.incrementAndGet();
                    rawThreads.add(Thread.currentThread().getName());
                    started.countDown();
                    boolean done = false;
                    while (!done) {
                        try {
                            done = release.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException ignored) {
                            // Deliberately ignore interruption, like a stuck resolver call.
                        }
                    }
                    return List.of(PUBLIC_V4);
                }, 2, 2, 100);
        try {
            java.util.concurrent.ExecutorService callers = java.util.concurrent.Executors.newFixedThreadPool(2);
            try {
                java.util.concurrent.Future<?> first = callers.submit(() -> assertDnsTimeout(dns));
                java.util.concurrent.Future<?> second = callers.submit(() -> assertDnsTimeout(dns));
                assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
                // Both worker threads are stuck ignoring interrupts; queued/cancelled
                // lookups still time out or fail capacity, never spawn replacement threads.
                assertDnsTimeout(dns);
                assertDnsTimeout(dns);
                assertThatThrownBy(() -> dns.resolve("webhook.example.com"))
                        .isInstanceOf(WebhookDestinationPolicy.DnsLookupException.class)
                        .satisfies(ex -> assertThat(((WebhookDestinationPolicy.DnsLookupException) ex).code())
                                .isEqualTo(WebhookDestinationPolicy.CODE_DNS_CAPACITY));
                assertThat(rawCalls.get()).isLessThanOrEqualTo(2);
                assertThat(rawThreads.size()).isLessThanOrEqualTo(2);
                assertThat(dns.threadCount()).isLessThanOrEqualTo(2);
                assertThat(dns.queuedCount()).isLessThanOrEqualTo(2);
                release.countDown();
                first.get(2, TimeUnit.SECONDS);
                second.get(2, TimeUnit.SECONDS);
                assertThat(dns.threadCount()).isLessThanOrEqualTo(2);
                assertThat(rawThreads).allMatch(name -> name.startsWith("bot-webhook-dns-"));
            } finally {
                callers.shutdownNow();
            }
        } finally {
            release.countDown();
            dns.close();
        }
    }

    private static void assertDnsTimeout(WebhookDestinationPolicy.BoundedDnsLookup dns) {
        assertThatThrownBy(() -> dns.resolve("webhook.example.com"))
                .isInstanceOf(WebhookDestinationPolicy.DnsLookupException.class)
                .satisfies(ex -> assertThat(((WebhookDestinationPolicy.DnsLookupException) ex).code())
                        .isIn(WebhookDestinationPolicy.CODE_DNS_TIMEOUT,
                                WebhookDestinationPolicy.CODE_DNS_CAPACITY));
    }

    @Test
    void propertiesDefaultsAreBoundedAndValidated() {
        BotDeliveryProperties properties = new BotDeliveryProperties().validate();
        assertThat(properties.getDns().getThreads()).isEqualTo(2);
        assertThat(properties.getDns().getTimeoutMs()).isEqualTo(2000);
        assertThat(properties.getDns().getMaxAnswers()).isEqualTo(8);
        assertThat(properties.getHttp().getPoolTimeoutMs()).isEqualTo(1000);
        assertThat(properties.getHttp().getConnectTimeoutMs()).isEqualTo(2000);
        assertThat(properties.getHttp().getTotalTimeoutMs()).isEqualTo(10000);
        assertThat(properties.getHttp().getGlobalConcurrency()).isEqualTo(4);
        assertThat(properties.getHttp().getRequestMaxBytes()).isEqualTo(65536);
        assertThat(properties.getHttp().getResponseMaxBytes()).isEqualTo(4096);
        assertThat(properties.getHttp().getMaxHeaderBytes()).isEqualTo(16384);
        assertThat(properties.getHttp().getMaxHeaderCount()).isEqualTo(64);
        assertThat(properties.getEncryption().isConfigured()).isFalse();
        assertThat(properties.getEncryption().decodedKeyOrEmpty()).isEmpty();

        BotDeliveryProperties badDnsThreads = new BotDeliveryProperties();
        badDnsThreads.getDns().setThreads(3);
        assertThatThrownBy(badDnsThreads::validate).isInstanceOf(IllegalArgumentException.class);

        BotDeliveryProperties badAnswers = new BotDeliveryProperties();
        badAnswers.getDns().setMaxAnswers(9);
        assertThatThrownBy(badAnswers::validate).isInstanceOf(IllegalArgumentException.class);

        BotDeliveryProperties badTotal = new BotDeliveryProperties();
        badTotal.getHttp().setTotalTimeoutMs(10001);
        assertThatThrownBy(badTotal::validate).isInstanceOf(IllegalArgumentException.class);

        BotDeliveryProperties badConcurrency = new BotDeliveryProperties();
        badConcurrency.getHttp().setGlobalConcurrency(5);
        assertThatThrownBy(badConcurrency::validate).isInstanceOf(IllegalArgumentException.class);

        BotDeliveryProperties badResponse = new BotDeliveryProperties();
        badResponse.getHttp().setResponseMaxBytes(4097);
        assertThatThrownBy(badResponse::validate).isInstanceOf(IllegalArgumentException.class);

        BotDeliveryProperties badHeaders = new BotDeliveryProperties();
        badHeaders.getHttp().setMaxHeaderCount(65);
        assertThatThrownBy(badHeaders::validate).isInstanceOf(IllegalArgumentException.class);

        BotDeliveryProperties badLease = new BotDeliveryProperties();
        badLease.getWorker().setLeaseSeconds(121);
        assertThatThrownBy(badLease::validate).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void encryptionKeyValidationAcceptsOnly32ByteBase64AndNeverPrintsKey() {
        byte[] keyBytes = new byte[32];
        for (int i = 0; i < keyBytes.length; i++) {
            keyBytes[i] = (byte) (i + 1);
        }
        String encoded = Base64.getEncoder().encodeToString(keyBytes);

        BotDeliveryProperties properties = new BotDeliveryProperties();
        properties.getEncryption().setKey(encoded);
        properties.validate();
        assertThat(properties.getEncryption().isConfigured()).isTrue();
        assertThat(properties.getEncryption().decodedKeyOrEmpty()).isEqualTo(keyBytes);
        assertThat(properties.toString()).doesNotContain(encoded);
        assertThat(properties.getEncryption().toString()).doesNotContain(encoded);

        BotDeliveryProperties malformed = new BotDeliveryProperties();
        malformed.getEncryption().setKey("not-base64!!");
        assertThatThrownBy(malformed::validate).isInstanceOf(IllegalArgumentException.class)
                .hasMessageNotContaining("not-base64!!");

        BotDeliveryProperties wrongLength = new BotDeliveryProperties();
        wrongLength.getEncryption().setKey(Base64.getEncoder().encodeToString(new byte[31]));
        assertThatThrownBy(wrongLength::validate).isInstanceOf(IllegalArgumentException.class);

        BotDeliveryProperties badVersion = new BotDeliveryProperties();
        badVersion.getEncryption().setKeyVersion(0);
        assertThatThrownBy(badVersion::validate).isInstanceOf(IllegalArgumentException.class);
    }

    private static void assertRejected(WebhookDestinationPolicy policy, String url, String expectedCode) {
        assertThatThrownBy(() -> policy.resolve(url))
                .isInstanceOf(WebhookDestinationPolicy.InvalidDestinationException.class)
                .satisfies(ex -> assertThat(((WebhookDestinationPolicy.InvalidDestinationException) ex).code())
                        .as("code for %s", url)
                        .isEqualTo(expectedCode));
    }

    @Test
    void lookupFailureCodesAreDistinctAndBounded() {
        WebhookDestinationPolicy timeout = new WebhookDestinationPolicy(host -> {
            throw new WebhookDestinationPolicy.DnsLookupException(
                    WebhookDestinationPolicy.CODE_DNS_TIMEOUT, "DNS lookup timed out");
        }, 8);
        closeables.add(timeout);
        assertRejected(timeout, "https://webhook.example.com/hook", WebhookDestinationPolicy.CODE_DNS_TIMEOUT);
        assertThat(WebhookDestinationPolicy.CODE_DNS_TIMEOUT)
                .isNotEqualTo(WebhookDestinationPolicy.CODE_DNS_CAPACITY);
    }

    @Test
    void publicAddressTableMatchesConservativeDispositions() {
        assertThat(WebhookDestinationPolicy.isPublicAddress(null)).isFalse();
        assertThat(WebhookDestinationPolicy.isPublicAddress(PUBLIC_V4)).isTrue();
        assertThat(WebhookDestinationPolicy.isPublicAddress(PUBLIC_V6)).isTrue();
        assertThat(List.of("172.16.0.1", "100.64.0.1", "2002::1", "2001:db8::1")
                        .stream()
                        .map(WebhookDestinationPolicyTest::address)
                        .filter(WebhookDestinationPolicy::isPublicAddress)
                        .collect(Collectors.toList()))
                .isEmpty();
    }
}
