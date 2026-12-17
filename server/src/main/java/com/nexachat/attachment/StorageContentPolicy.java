package com.nexachat.attachment;

import com.nexachat.common.MagicBytes;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;

/** Shared key and content checks for every {@link StorageService} backend. */
public final class StorageContentPolicy {

    private static final int PRESIGN_SNIFF_PREFIX_BYTES = 64 * 1024;
    private static final int PRESIGN_SNIFF_SUFFIX_BYTES = 64 * 1024;
    private static final int MAX_MP4_MOOV_BYTES = 512 * 1024;
    private static final int MAX_MP4_STAGED_MOOV_BYTES = 2 * 1024 * 1024;
    private static final int MAX_MP4_TOP_LEVEL_BOX_HOPS = 64;

    private static final Map<String, String> MIME_TO_EXTENSION = Map.ofEntries(
            Map.entry("image/jpeg", ".jpg"),
            Map.entry("image/png", ".png"),
            Map.entry("image/webp", ".webp"),
            Map.entry("image/gif", ".gif"),
            Map.entry("video/mp4", ".mp4"),
            Map.entry("audio/mpeg", ".mp3"),
            Map.entry("audio/mp4", ".m4a"),
            Map.entry("audio/ogg", ".ogg"),
            Map.entry("application/pdf", ".pdf"),
            Map.entry("text/plain", ".txt"),
            Map.entry("text/csv", ".csv"),
            Map.entry("text/markdown", ".md"),
            Map.entry("application/zip", ".zip"),
            Map.entry("application/msword", ".doc"),
            Map.entry("application/vnd.openxmlformats-officedocument.wordprocessingml.document", ".docx"),
            Map.entry("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", ".xlsx"),
            Map.entry("application/vnd.openxmlformats-officedocument.presentationml.presentation", ".pptx")
    );

    private static final Set<String> TEXT_FALLBACK_MIMES =
            Set.of("text/plain", "text/markdown", "text/csv");

    private StorageContentPolicy() {
    }

    static String sniffMime(String contentTypeDeclared, byte[] bytes) {
        if (bytes == null) {
            return null;
        }
        String sniffed = MagicBytes.sniff(bytes);
        if (sniffed == null) {
            sniffed = sniffTextContent(contentTypeDeclared, bytes);
        }
        return sniffed != null && MagicBytes.ALLOWED_MIMES.contains(sniffed) ? sniffed : null;
    }

    static StillImage inspectStillImage(Path source) {
        try {
            if (source == null || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
                throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Invalid staged image");
            }
            long size = Files.size(source);
            if (size > StorageService.MAX_FILE_SIZE_BYTES) {
                throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
            }
            try (InputStream input = Files.newInputStream(source)) {
                String mime = MagicBytes.sniff(input);
                if (mime == null || !StorageService.STILL_IMAGE_MIME_TYPES.contains(mime)) {
                    throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
                }
                return new StillImage(size, mime);
            }
        } catch (IOException | UncheckedIOException failure) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to read staged image");
        }
    }

    record StillImage(long sizeBytes, String mimeType) {}

    public record StagedMp4Video(long sizeBytes, Integer durationMs) {}

    public static StagedMp4Video inspectMp4File(Path source, long maxBytes) {
        try {
            if (source == null || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
                throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Invalid staged video");
            }
            long size = Files.size(source);
            if (size <= 0L) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Video file is empty");
            }
            if (size > maxBytes) {
                throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
            }
            if (size < 12L) {
                throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
            }
            try (SeekableByteChannel channel = Files.newByteChannel(source, StandardOpenOption.READ)) {
                byte[] lead = readChannelRange(channel, 0L, 12);
                if (lead == null || lead.length < 12
                        || lead[4] != 'f' || lead[5] != 't' || lead[6] != 'y' || lead[7] != 'p') {
                    throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
                }
                long offset = 0L;
                boolean hasVideo = false;
                boolean hasDuplicateMoov = false;
                boolean fragmented = false;
                boolean hasMedia = false;
                OptionalLong rawDuration = OptionalLong.empty();
                int boxes = 0;
                for (; boxes < MAX_MP4_TOP_LEVEL_BOX_HOPS && offset + 8L <= size; boxes++) {
                    int win = (int) Math.min(16L, size - offset);
                    byte[] header = readChannelRange(channel, offset, win);
                    MagicBytes.TopLevelBox box = MagicBytes.parseTopLevelBoxHeader(header, size, offset);
                    if (box == null) {
                        throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
                    }
                    String type = box.type();
                    if ("moof".equals(type)) {
                        fragmented = true;
                    } else if ("mdat".equals(type) && box.totalSize() > box.headerSize()) {
                        hasMedia = true;
                    } else if ("moov".equals(type)) {
                        if (hasVideo) {
                            hasDuplicateMoov = true;
                        } else {
                            long payloadLen = box.totalSize() - box.headerSize();
                            if (payloadLen <= 0L || payloadLen > MAX_MP4_STAGED_MOOV_BYTES) {
                                throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
                            }
                            byte[] moovPayload = readChannelRange(channel, offset + box.headerSize(), (int) payloadLen);
                            if (moovPayload == null || moovPayload.length != (int) payloadLen
                                    || !MagicBytes.hasMoovVideoTrack(moovPayload)) {
                                throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
                            }
                            hasVideo = true;
                            if (!fragmented) {
                                rawDuration = MagicBytes.mp4MoovVideoDurationMs(moovPayload);
                            }
                        }
                    }
                    offset += box.totalSize();
                }
                boolean completeScan = offset == size;
                if (!hasVideo || (!completeScan && boxes < MAX_MP4_TOP_LEVEL_BOX_HOPS)) {
                    throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
                }
                Integer durationMs = (!fragmented && !hasDuplicateMoov && hasMedia && completeScan)
                        ? boxedDuration(rawDuration)
                        : null;
                return new StagedMp4Video(size, durationMs);
            }
        } catch (IOException | UncheckedIOException failure) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to verify uploaded video");
        }
    }

    private static byte[] readChannelRange(SeekableByteChannel channel, long offset, int length) throws IOException {
        channel.position(offset);
        ByteBuffer buffer = ByteBuffer.allocate(length);
        while (buffer.hasRemaining()) {
            if (channel.read(buffer) < 0) {
                break;
            }
        }
        return buffer.hasRemaining() ? null : buffer.array();
    }

    static String newStorageKey(String subdir, String mimeType) {
        return safeSubdir(subdir) + "/" + UUID.randomUUID() + extensionFor(mimeType);
    }

    /**
     * Deterministic server-owned key for a finalized presigned upload. Deriving
     * it from the upload id keeps finalize replay idempotent without an extra
     * mapping table, while the presigned write credential only ever covered
     * the separate staging key returned by {@link #newStorageKey}.
     */
    public static String finalStorageKey(String subdir, UUID uploadId, String mimeType) {
        if (uploadId == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "uploadId is required");
        }
        return safeSubdir(subdir) + "/" + uploadId + extensionFor(mimeType);
    }

    static String safeSubdir(String subdir) {
        if (subdir == null || subdir.isBlank()
                || subdir.contains("..")
                || subdir.contains("/")
                || subdir.contains("\\")
                || !subdir.matches("[A-Za-z0-9._-]+")) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid storage subdirectory");
        }
        return subdir;
    }

    static boolean isSafeStorageKey(String storageKey) {
        return storageKey != null && !storageKey.isBlank()
                && !storageKey.contains("..")
                && !storageKey.contains("\\");
    }

    static boolean isCanonicalStorageKey(String storageKey) {
        if (!isSafeStorageKey(storageKey) || storageKey.startsWith("/")) {
            return false;
        }
        for (String segment : storageKey.split("/", -1)) {
            if (segment.isEmpty() || ".".equals(segment)) {
                return false;
            }
        }
        return true;
    }

    static String extensionFor(String mimeType) {
        return MIME_TO_EXTENSION.getOrDefault(mimeType, ".bin");
    }

    public static boolean isPresignMimeAllowed(String mimeType) {
        return mimeType != null && MIME_TO_EXTENSION.containsKey(mimeType);
    }

    private static String sniffTextContent(String contentTypeDeclared, byte[] bytes) {
        return sniffTextContent(contentTypeDeclared, bytes, false);
    }

    private static String sniffTextContent(String contentTypeDeclared, byte[] bytes, boolean truncated) {
        if (contentTypeDeclared == null || !TEXT_FALLBACK_MIMES.contains(contentTypeDeclared)) {
            return null;
        }
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        if (truncated) {
            // Bounded prefix reads may split a trailing multi-byte UTF-8 sequence across chunks.
            CoderResult result = decoder.decode(
                    ByteBuffer.wrap(bytes), CharBuffer.allocate(bytes.length), false);
            if (result.isError()) {
                return null;
            }
        } else {
            try {
                decoder.decode(ByteBuffer.wrap(bytes));
            } catch (CharacterCodingException ex) {
                return null;
            }
        }
        if (looksLikeActiveMarkup(bytes)) {
            return null;
        }
        return contentTypeDeclared;
    }

    /** Verified metadata extracted from a direct-to-storage presigned upload without whole-file heap buffering. */
    public record VerifiedStoredUpload(long sizeBytes, String sniffedMimeType, Integer videoDurationMs) {
    }

    /**
     * Verifies an object previously written via presigned PUT using bounded metadata/range reads.
     * Deletes the stored object on validation rejection so unverified payloads never linger.
     */
    public static VerifiedStoredUpload verifyPresignedUpload(
            StorageService storageService,
            String storageKey,
            String declaredMime,
            long maxBytes,
            boolean requireMp4VideoTrack,
            Set<String> allowedMimes) {
        StorageService.ObjectMetadata head = storageService.headObject(storageKey);
        long size = head.contentLength();
        if (size <= 0L) {
            storageService.deleteIfExists(storageKey);
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Uploaded file is empty");
        }
        if (size > maxBytes) {
            storageService.deleteIfExists(storageKey);
            throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
        }
        try {
            StorageService.PrefixRead prefixRead = storageService.readPrefix(storageKey, PRESIGN_SNIFF_PREFIX_BYTES);
            byte[] prefix = prefixRead.bytes();
            long actualSize = prefixRead.sizeBytes() > 0L ? prefixRead.sizeBytes() : size;
            if (actualSize > maxBytes) {
                throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
            }
            byte[] suffix = (MagicBytes.isIsoBmffUndetermined(prefix) && actualSize > prefix.length)
                    ? storageService.readSuffix(storageKey, actualSize, PRESIGN_SNIFF_SUFFIX_BYTES)
                    : null;
            String sniffed = MagicBytes.sniff(prefix, suffix);
            if (sniffed == null) {
                sniffed = sniffTextContent(declaredMime, prefix, actualSize > prefix.length);
            }
            Integer videoDurationMs = null;
            if (requireMp4VideoTrack) {
                Mp4Inspection mp4 = inspectMp4Bounded(storageService, storageKey, actualSize, prefix);
                if (!mp4.hasVideoTrack) {
                    throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
                }
                sniffed = "video/mp4";
                videoDurationMs = mp4.durationMs;
            } else if ("video/mp4".equals(sniffed) || "audio/mp4".equals(sniffed)) {
                Mp4Inspection mp4 = inspectMp4Bounded(storageService, storageKey, actualSize, prefix);
                videoDurationMs = mp4.durationMs;
            }
            if (sniffed == null || !allowedMimes.contains(sniffed)) {
                throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
            }
            return new VerifiedStoredUpload(actualSize, sniffed, videoDurationMs);
        } catch (ApiException failure) {
            if (failure.getCode() == ApiErrorCode.MIME_NOT_ALLOWED
                    || failure.getCode() == ApiErrorCode.FILE_TOO_LARGE
                    || failure.getCode() == ApiErrorCode.VALIDATION_FAILED) {
                storageService.deleteIfExists(storageKey);
            }
            throw failure;
        }
    }

    private record Mp4Inspection(boolean hasVideoTrack, Integer durationMs) {
    }

    private static Mp4Inspection inspectMp4Bounded(
            StorageService storageService,
            String storageKey,
            long totalSize,
            byte[] prefix) {
        if (MagicBytes.hasMp4VideoTrack(prefix)) {
            OptionalLong dur = MagicBytes.mp4VideoDurationMs(prefix);
            return new Mp4Inspection(true, boxedDuration(dur));
        }
        long offset = 0L;
        for (int hop = 0; hop < MAX_MP4_TOP_LEVEL_BOX_HOPS && offset + 8 <= totalSize; hop++) {
            byte[] header;
            if (offset + 16 <= prefix.length) {
                header = java.util.Arrays.copyOfRange(prefix, (int) offset, (int) (offset + 16));
            } else {
                int toRead = (int) Math.min(16L, totalSize - offset);
                try (StorageService.StreamHandle handle = storageService.openRange(storageKey, offset, toRead)) {
                    header = handle.content().readNBytes(toRead);
                } catch (IOException io) {
                    return new Mp4Inspection(false, null);
                }
            }
            MagicBytes.TopLevelBox box = MagicBytes.parseTopLevelBoxHeader(header, totalSize, offset);
            if (box == null) {
                return new Mp4Inspection(false, null);
            }
            if ("moov".equals(box.type())) {
                long payloadLen = box.totalSize() - box.headerSize();
                if (payloadLen <= 0 || payloadLen > MAX_MP4_MOOV_BYTES) {
                    return new Mp4Inspection(false, null);
                }
                long payloadStart = offset + box.headerSize();
                byte[] moovPayload;
                if (payloadStart + payloadLen <= prefix.length) {
                    moovPayload = java.util.Arrays.copyOfRange(
                            prefix, (int) payloadStart, (int) (payloadStart + payloadLen));
                } else {
                    try (StorageService.StreamHandle handle = storageService.openRange(
                            storageKey, payloadStart, payloadLen)) {
                        moovPayload = handle.content().readNBytes((int) payloadLen);
                    } catch (IOException io) {
                        return new Mp4Inspection(false, null);
                    }
                }
                boolean hasVideo = MagicBytes.hasMoovVideoTrack(moovPayload);
                Integer duration = hasVideo
                        ? boxedDuration(MagicBytes.mp4MoovVideoDurationMs(moovPayload))
                        : null;
                return new Mp4Inspection(hasVideo, duration);
            }
            offset += box.totalSize();
        }
        return new Mp4Inspection(false, null);
    }

    private static Integer boxedDuration(OptionalLong duration) {
        if (duration.isEmpty()) {
            return null;
        }
        long ms = duration.getAsLong();
        return ms > 0 && ms <= Integer.MAX_VALUE ? (int) ms : null;
    }

    private static boolean looksLikeActiveMarkup(byte[] bytes) {
        int start = 0;
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            start = 3;
        }
        while (start < bytes.length) {
            byte current = bytes[start];
            if (current != ' ' && current != '\n' && current != '\r' && current != '\t') {
                break;
            }
            start++;
        }
        int length = Math.min(bytes.length - start, 16);
        if (length <= 0) {
            return false;
        }
        String head = new String(bytes, start, length, StandardCharsets.UTF_8)
                .toLowerCase(java.util.Locale.ROOT);
        return head.startsWith("<!doctype")
                || head.startsWith("<html")
                || head.startsWith("<svg")
                || head.startsWith("<script")
                || head.startsWith("<xhtml")
                || head.startsWith("<?xml");
    }
}
