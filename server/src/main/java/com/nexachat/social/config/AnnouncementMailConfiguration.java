package com.nexachat.social.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import java.util.concurrent.ThreadPoolExecutor;
/**
 * Dedicated bounded executor for paced announcement and release email
 * broadcasts.
 *
 * <p>Broadcasts walk every verified recipient at roughly one message per
 * {@code 550 ms}, so they must never share {@code otpMailTaskExecutor} with
 * time-sensitive OTP, verification, password-reset and welcome mail: one
 * long-running broadcast would otherwise occupy the single core thread and
 * fill the shared queue, silently dropping OTP delivery while callers still
 * receive {@code 202}.</p>
 */
@Configuration
public class AnnouncementMailConfiguration {

    public static final String EXECUTOR_BEAN = "announcementMailTaskExecutor";

    @Bean(name = EXECUTOR_BEAN)
    public TaskExecutor announcementMailTaskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        // One thread serializes broadcasts so paced sends never multiply against
        // the mail provider; a small bounded queue caps pending publishes and
        // rejects excess work explicitly instead of growing without bound.
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(16);
        executor.setThreadNamePrefix("announcement-mail-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(5);
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.initialize();
        return executor;
    }
}
