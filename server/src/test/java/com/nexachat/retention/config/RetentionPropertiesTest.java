package com.nexachat.retention.config;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import java.util.Map;
import java.util.Set;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.retention.service.RetentionJobRunner;
public class RetentionPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
            .withUserConfiguration(PropertiesConfiguration.class);

    @Test
    public void retentionIsOptInAndDryRunIsTheDefault() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            RetentionProperties properties = context.getBean(RetentionProperties.class);
            assertThat(properties.isEnabled()).isFalse();
            assertThat(properties.isDryRun()).isTrue();
            assertThat(properties.getBatchSize()).isBetween(1, 500);
            for (RetentionJobRunner.Job job : RetentionJobRunner.Job.values()) {
                assertThat(properties.isJobEnabled(job)).as(job.id()).isFalse();
            }
        });
    }

    @Test
    public void invalidBatchSizeFailsApplicationStartupValidation() {
        runner.withPropertyValues("nexachat.retention.batch-size=0")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    public void invalidRetentionAgeFailsApplicationStartupValidation() {
        runner.withPropertyValues("nexachat.retention.jobs.call-records.retention-days=0")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    public void invalidBatchSizeFromComposeStyleEnvironmentVariableFailsValidation() {
        var source = new SystemEnvironmentPropertySource(
                "systemEnvironment", Map.of("NEXACHAT_RETENTION_BATCH_SIZE", "0"));
        Binder binder = new Binder(ConfigurationPropertySources.from(source));
        RetentionProperties properties = binder
                .bind("nexachat.retention", Bindable.of(RetentionProperties.class))
                .get();
        Set<ConstraintViolation<RetentionProperties>> violations = Validation
                .buildDefaultValidatorFactory()
                .getValidator()
                .validate(properties);
        assertThat(violations).isNotEmpty();
    }

    @Test
    public void presignedUploadsRejectZeroGraceEvenWhenCleanupIsEnabled() {
        runner.withPropertyValues(
                "nexachat.retention.jobs.presigned-uploads.enabled=true",
                "nexachat.retention.jobs.presigned-uploads.grace-hours=0")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void translationRetentionPropertiesBindTogglesAndLimitWindows() {
        runner.withPropertyValues(
                "nexachat.retention.jobs.translation-cache.enabled=true",
                "nexachat.retention.jobs.translation-limits.enabled=true",
                "nexachat.retention.jobs.translation-limits.minute-retention-days=2",
                "nexachat.retention.jobs.translation-limits.day-retention-days=5")
                .run(context -> {
                    RetentionProperties props = context.getBean(RetentionProperties.class);
                    assertThat(props.isJobEnabled(RetentionJobRunner.Job.TRANSLATION_CACHE)).isTrue();
                    assertThat(props.isJobEnabled(RetentionJobRunner.Job.TRANSLATION_LIMITS)).isTrue();
                    assertThat(props.getJobs().getTranslationLimits().getMinuteRetentionDays()).isEqualTo(2);
                    assertThat(props.getJobs().getTranslationLimits().getDayRetentionDays()).isEqualTo(5);
                });
    }

    @Test
    public void presignedUploadsPropertiesBindGraceHoursAndJobToggle() {
        runner.withPropertyValues(
                "nexachat.retention.jobs.presigned-uploads.enabled=true",
                "nexachat.retention.jobs.presigned-uploads.grace-hours=3")
                .run(context -> {
                    RetentionProperties props = context.getBean(RetentionProperties.class);
                    assertThat(props.getJobs().getPresignedUploads().isEnabled()).isTrue();
                    assertThat(props.getJobs().getPresignedUploads().getGraceHours()).isEqualTo(3);
                });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(RetentionProperties.class)
    public static class PropertiesConfiguration {
    }
}
