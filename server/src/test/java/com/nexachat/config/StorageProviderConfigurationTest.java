package com.nexachat.config;

import com.nexachat.attachment.config.AzureBlobStorageProperties;
import com.nexachat.attachment.service.AzureBlobStorageService;
import com.nexachat.attachment.config.S3StorageConfiguration;
import com.nexachat.attachment.config.S3StorageProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.assertThat;
public class StorageProviderConfigurationTest {

    @Test
    public void createsS3ClientWhenProviderSettingsArePresent() {
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues(
                        "nexachat.storage.provider=s3",
                        "nexachat.storage.s3.endpoint=https://account.r2.cloudflarestorage.com",
                        "nexachat.storage.s3.region=auto",
                        "nexachat.storage.s3.bucket=nexachat-test",
                        "nexachat.storage.s3.access-key-id=test-access-key",
                        "nexachat.storage.s3.secret-access-key=test-secret-key")
                .withUserConfiguration(StorageProviderConfiguration.class, S3StorageConfiguration.class,
                        com.nexachat.attachment.service.S3StorageService.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasBean("s3CopyClient");
                    assertThat(context).hasSingleBean(com.nexachat.attachment.service.S3StorageService.class);
                    assertThat(context).hasBean("s3StorageClient");
                    assertThat(context.getBean(S3StorageProperties.class).toString())
                            .doesNotContain("test-secret-key");
                });
    }

    @Test
    public void rejectsAnUnsupportedStorageProviderAtStartup() {
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues("nexachat.storage.provider=cloud")
                .withUserConfiguration(StorageProviderConfiguration.class)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("NEXACHAT_STORAGE_PROVIDER must be 'local', 's3', or 'azure'");
                });
    }

    @Test
    public void createsAzureBlobServiceWhenProviderSettingsArePresent() {
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues(
                        "nexachat.storage.provider=azure",
                        "nexachat.storage.azure.account-name=testacct",
                        "nexachat.storage.azure.account-key=dGVzdC1rZXk=",
                        "nexachat.storage.azure.container=nexachat-uploads")
                .withUserConfiguration(StorageProviderConfiguration.class, AzureBlobStorageService.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasBean("azureBlobStorageService");
                    assertThat(context.getBean(AzureBlobStorageProperties.class).toString())
                            .doesNotContain("dGVzdC1rZXk=");
                });
    }

    @Test
    public void failsFastWithSettingNamesWhenAzureConfigurationIsIncomplete() {
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues(
                        "nexachat.storage.provider=azure",
                        "nexachat.storage.azure.account-name=",
                        "nexachat.storage.azure.account-key=",
                        "nexachat.storage.azure.container=")
                .withUserConfiguration(StorageProviderConfiguration.class, AzureBlobStorageService.class)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("NEXACHAT_STORAGE_AZURE_ACCOUNT_NAME")
                            .hasStackTraceContaining("NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY")
                            .hasStackTraceContaining("NEXACHAT_STORAGE_AZURE_CONTAINER");
                });
    }

    @Test
    public void failsFastWithSettingNamesWhenS3ConfigurationIsIncomplete() {
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues(
                        "nexachat.storage.provider=s3",
                        "nexachat.storage.s3.endpoint=",
                        "nexachat.storage.s3.bucket=",
                        "nexachat.storage.s3.access-key-id=",
                        "nexachat.storage.s3.secret-access-key=")
                .withUserConfiguration(StorageProviderConfiguration.class, S3StorageConfiguration.class)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("NEXACHAT_STORAGE_S3_ENDPOINT")
                            .hasStackTraceContaining("NEXACHAT_STORAGE_S3_BUCKET")
                            .hasStackTraceContaining("NEXACHAT_STORAGE_S3_ACCESS_KEY_ID")
                            .hasStackTraceContaining("NEXACHAT_STORAGE_S3_SECRET_ACCESS_KEY");
                    assertThat(context.getStartupFailure().toString()).doesNotContain("test-secret");
                });
    }
}
