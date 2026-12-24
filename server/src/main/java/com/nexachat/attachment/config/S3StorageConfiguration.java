package com.nexachat.attachment.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.retries.StandardRetryStrategy;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
/** Creates the private, path-style client only when S3 storage is selected. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "nexachat.storage", name = "provider", havingValue = "s3")
@EnableConfigurationProperties(S3StorageProperties.class)
public class S3StorageConfiguration {

    /** Bounded retries: an object-store stall must not hold a request thread indefinitely. */
    private static final int MAX_ATTEMPTS = 3;

    @Bean(destroyMethod = "close")
    @Primary
    public S3Client s3StorageClient(S3StorageProperties properties) {
        return client(properties, MAX_ATTEMPTS);
    }

    // A timed-out COPY can finish after verification. A retry must be a new
    // finalize attempt with a different destination, never an SDK retry.
    @Bean(destroyMethod = "close")
    public S3Client s3CopyClient(S3StorageProperties properties) {
        return client(properties, 1);
    }

    private S3Client client(S3StorageProperties properties, int attempts) {
        return S3Client.builder()
                .endpointOverride(properties.endpointUri())
                .region(Region.of(properties.region()))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(
                        properties.accessKeyId(), properties.secretAccessKey())))
                .forcePathStyle(true)
                .httpClientBuilder(UrlConnectionHttpClient.builder()
                        .connectionTimeout(properties.connectionTimeout())
                        .socketTimeout(properties.socketTimeout()))
                .overrideConfiguration(ClientOverrideConfiguration.builder()
                        .apiCallTimeout(properties.apiCallTimeout())
                        .apiCallAttemptTimeout(properties.apiCallAttemptTimeout())
                        .retryStrategy(StandardRetryStrategy.builder().maxAttempts(attempts).build())
                        .build())
                .build();
    }

    @Bean(destroyMethod = "close")
    public S3Presigner s3StoragePresigner(S3StorageProperties properties) {
        return S3Presigner.builder()
                .endpointOverride(properties.endpointUri())
                .region(Region.of(properties.region()))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(
                        properties.accessKeyId(), properties.secretAccessKey())))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
                .build();
    }
}
