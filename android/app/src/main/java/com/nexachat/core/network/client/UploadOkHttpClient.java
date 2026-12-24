package com.nexachat.core.network.client;

import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import javax.inject.Qualifier;
/**
 * Marks the clean, high-timeout {@link okhttp3.OkHttpClient} dedicated to direct
 * S3/object-store presigned PUT uploads (no app Authorization headers leaked).
 */
@Qualifier
@Documented
@Retention(RetentionPolicy.RUNTIME)
public @interface UploadOkHttpClient {
}
