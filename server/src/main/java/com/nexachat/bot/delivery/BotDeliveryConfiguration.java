package com.nexachat.bot.delivery;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bounded executor/configuration wiring for secure webhook delivery.
 *
 * <p>Creates the validated delivery properties, the destination policy (which
 * owns the bounded two-thread DNS executor) and bounded single-thread daemon
 * schedulers for transport watchdogs and the durable worker tick. No
 * production switch permits private destinations, ambient proxies, TLS
 * trust-all or shared connection pools; synthetic HTTPS/DNS seams exist only
 * as package-private constructors used by tests.</p>
 */
@Configuration(proxyBeanMethods = false)
public class BotDeliveryConfiguration {

    @Bean
    public BotDeliveryProperties botDeliveryProperties(Environment environment) {
        Binder binder = Binder.get(environment);
        var result = binder.bind("nexachat.bot.delivery", BotDeliveryProperties.class);
        BotDeliveryProperties properties = result.isBound() ? result.get() : new BotDeliveryProperties();
        String envKey = environment.getProperty("NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY");
        if (envKey != null && !envKey.isBlank()) {
            properties.getEncryption().setKey(envKey);
        }
        return properties.validate();
    }

    @Bean(destroyMethod = "close")
    public WebhookDestinationPolicy webhookDestinationPolicy(BotDeliveryProperties properties) {
        return new WebhookDestinationPolicy(properties);
    }

    @Bean(name = "botWebhookTransportScheduler", destroyMethod = "shutdownNow")
    public ScheduledExecutorService botWebhookTransportScheduler() {
        return singleDaemonScheduler("bot-webhook-transport-watchdog");
    }

    /**
     * Bounded scheduler used by the durable webhook worker. Conditional so
     * deployments may disable the worker without touching polling/replies.
     */
    @Bean(name = "botWebhookWorkerScheduler", destroyMethod = "shutdownNow")
    @ConditionalOnProperty(prefix = "nexachat.bot.delivery.worker", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public ScheduledExecutorService botWebhookWorkerScheduler() {
        return singleDaemonScheduler("bot-webhook-worker");
    }

    static ScheduledExecutorService singleDaemonScheduler(String namePrefix) {
        AtomicInteger counter = new AtomicInteger();
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, namePrefix + "-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        return Executors.newSingleThreadScheduledExecutor(factory);
    }
}
