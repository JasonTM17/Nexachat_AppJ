package com.nexachat.attachment.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Request and response DTOs for 2-step S3 presigned media uploads (Phase 7). */
public final class PresignUploadDto {

    private PresignUploadDto() {
    }

    public record PresignAttachmentRequest(
            @Size(max = 255) String originalName,
            @NotBlank @Size(max = 80) String mimeType,
            @Min(1) @Max(25L * 1024L * 1024L) long sizeBytes,
            @Min(0) @Max(16384) Integer width,
            @Min(0) @Max(16384) Integer height,
            @Min(0) Integer duration,
            @Size(max = 64) String blurHash
    ) {
    }

    public record PresignFeedMediaRequest(
            @NotBlank @Size(max = 80) String mimeType,
            @Min(1) @Max(25L * 1024L * 1024L) long sizeBytes,
            @Min(0) @Max(16384) Integer width,
            @Min(0) @Max(16384) Integer height
    ) {
    }

    public record FinalizeUploadRequest(
            @NotBlank String uploadToken
    ) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PresignUploadResponse(
            boolean directUploadSupported,
            UUID uploadId,
            String uploadUrl,
            String method,
            Map<String, String> requiredHeaders,
            String uploadToken,
            Instant expiresAt
    ) {
        public static PresignUploadResponse unsupported() {
            return new PresignUploadResponse(false, null, null, null, null, null, null);
        }

        public static PresignUploadResponse direct(UUID uploadId,
                                                   String uploadUrl,
                                                   Map<String, String> requiredHeaders,
                                                   String uploadToken,
                                                   Instant expiresAt) {
            return new PresignUploadResponse(true, uploadId, uploadUrl, "PUT",
                    requiredHeaders, uploadToken, expiresAt);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record FeedMediaFinalizeResponse(
            UUID mediaId,
            UUID imageId,
            UUID videoId,
            String url,
            Integer width,
            Integer height,
            String mimeType
    ) {
        public static FeedMediaFinalizeResponse forImage(UUID id, String url,
                                                         Integer width, Integer height,
                                                         String mimeType) {
            return new FeedMediaFinalizeResponse(id, id, null, url, width, height, mimeType);
        }

        public static FeedMediaFinalizeResponse forVideo(UUID id, String url, String mimeType) {
            return new FeedMediaFinalizeResponse(id, null, id, url, null, null, mimeType);
        }
    }
}
