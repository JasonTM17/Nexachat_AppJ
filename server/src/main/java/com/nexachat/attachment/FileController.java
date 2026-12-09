package com.nexachat.attachment;

import com.nexachat.common.MagicBytes;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.feed.FeedImageAccess;
import com.nexachat.message.MessageAttachment;
import com.nexachat.message.MessageAttachmentRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.HandlerMapping;

import java.net.URLConnection;
import java.util.concurrent.TimeUnit;

/**
 * Streams stored files through the API after the existing authorization checks.
 *
 * <p>The storage key is the request path after {@code /api/v1/files/}. It is
 * normalized and validated before any read, so a crafted key cannot address
 * a different object. A whole-object GET never re-reads stored bytes to sniff
 * the Content-Type: message attachments carry the MIME type persisted at
 * upload time (itself content-sniffed, never client-declared); when no
 * attachment metadata exists or it is null, the key's filename extension is
 * tried and {@code application/octet-stream} is the final fallback.</p>
 *
 * <p><b>Caching:</b> whole-object attachment GETs are immutable — the stored
 * bytes never change after upload — so they carry a strong ETag derived from
 * the attachment identity ({@code id} + {@code created_at}) and
 * {@code Cache-Control: private, max-age=86400, immutable}. A matching
 * {@code If-None-Match} (single tag, weak form, list, or {@code *}) is
 * answered with {@code 304 Not Modified} and no storage read at all. Keys
 * with no attachment row — avatars and other profile-public files — keep the
 * previous {@code no-store, private} behaviour.</p>
 *
 * <p><b>ISO-BMFF window (range requests only):</b> a brand-only sniff cannot
 * tell an audio-only voice note from a video because Android's
 * {@code MediaRecorder} writes a generic {@code isom}/{@code mp42} brand. The
 * sniffer therefore needs the {@code moov} box, which may sit at the end of
 * the file. The leading window is {@value #SNIFF_PREFIX_LENGTH} bytes; when
 * it holds an {@code ftyp} box whose kind is still undecided, a bounded
 * trailing window of {@value #SNIFF_SUFFIX_LENGTH} bytes is read through a
 * second handle so the body stream stays intact. Both windows are capped, so
 * a large file is never buffered whole. Range requests still need the size,
 * which only a leading read provides, so they keep this bounded sniff.</p>
 *
 * <p><b>Authorization (phase-09 fix):</b> before serving, the key is checked
 * against {@code message_attachments} via
 * {@link AttachmentService#assertStorageKeyReadable}: a key belonging to a
 * message attachment is served only to its owner or to a member of the bound
 * conversation (unbound uploads are owner-only). Keys with no attachment row —
 * avatars and other profile-public files — keep working for any authenticated
 * user, since they carry no membership concept.</p>
 *
 * <p><b>Range support:</b> the file is streamed through a {@link Resource},
 * never read whole into heap. A {@code Range: bytes=...} request is answered
 * with {@code 206 Partial Content} and the matching {@code Content-Range};
 * only the first range of a multi-range request is honoured (RFC 9110 allows
 * a server to ignore the rest). A missing range returns {@code 200} with
 * {@code Accept-Ranges: bytes}; an unsatisfiable or malformed range returns
 * {@code 416} with {@code Content-Range: bytes &#42;/size} and the standard
 * error envelope.</p>
 *
 * <p><b>Bounded upstream work:</b> the storage service is asked only for the
 * windows this class needs — a bounded leading sniff, an optional bounded
 * trailing sniff, and the exact response slice. A suffix or short range
 * request is therefore one small backend range read instead of a full-object
 * traversal. Every handle opened here is closed on the error paths and by the
 * resource when the response completes or the client disconnects.</p>
 */
@RestController
public class FileController {

    private static final String FILES_PREFIX = "/api/v1/files/";
    private static final int SNIFF_PREFIX_LENGTH = 64 * 1024;
    private static final int SNIFF_SUFFIX_LENGTH = 64 * 1024;

    private final StorageService storageService;
    private final AttachmentService attachmentService;
    private final MessageAttachmentRepository attachmentRepository;
    private FeedImageAccess feedImageAccess;

    @Autowired
    public FileController(StorageService storageService, AttachmentService attachmentService,
                          MessageAttachmentRepository attachmentRepository) {
        this.storageService = storageService;
        this.attachmentService = attachmentService;
        this.attachmentRepository = attachmentRepository;
    }

    /**
     * Legacy two-argument constructor kept for existing tests that exercise
     * the controller without attachment metadata; it never receives a
     * repository, so whole-object GETs fall back to filename-extension MIME
     * resolution. Production wiring uses the three-argument constructor.
     */
    public FileController(StorageService storageService, AttachmentService attachmentService) {
        this(storageService, attachmentService, null);
    }

    /**
     * Optional so the attachment slice keeps working without the feed; when the
     * feed is present its images get the feed's own visibility rule.
     */
    @Autowired(required = false)
    public void setFeedImageAccess(FeedImageAccess feedImageAccess) {
        this.feedImageAccess = feedImageAccess;
    }

    @GetMapping("/api/v1/files/**")
    public ResponseEntity<?> serve(HttpServletRequest request,
                                   @AuthenticationPrincipal JwtPrincipal principal) {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        String storageKey = extractKey(request);
        // Member-check fires only for keys bound to a message attachment row.
        attachmentService.assertStorageKeyReadable(storageKey, principal.userId());
        // Feed images carry their own rule; other keys are unaffected.
        if (feedImageAccess != null) {
            feedImageAccess.assertStorageKeyReadable(storageKey, principal.userId());
        }

        String rangeHeader = request.getHeader(HttpHeaders.RANGE);
        if (rangeHeader != null && !rangeHeader.isBlank()) {
            return serveRange(storageKey, rangeHeader);
        }
        return serveWhole(storageKey, request.getHeader(HttpHeaders.IF_NONE_MATCH));
    }

    /**
     * Streams the whole object through one backend read. The Content-Type
     * comes from the persisted attachment metadata (with the key's filename
     * extension and {@code application/octet-stream} as fallbacks), so no
     * sniff prefix is ever read and the serving stream is handed to the
     * response unopened.
     */
    private ResponseEntity<?> serveWhole(String storageKey, String ifNoneMatch) {
        MessageAttachment attachment = findAttachment(storageKey);
        String etag = attachment == null ? null : etagOf(attachment);
        if (etag != null && ifNoneMatchMatches(ifNoneMatch, etag)) {
            return notModified(etag);
        }
        StorageService.StreamHandle handle = storageService.open(storageKey);
        try {
            String contentType = storedContentType(attachment, storageKey);
            long size = handle.sizeBytes();
            ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType(contentType))
                    .header("X-Content-Type-Options", "nosniff")
                    .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                    .header(HttpHeaders.ACCEPT_RANGES, ByteRanges.BYTES_UNIT);
            if (etag != null) {
                builder.eTag(etag)
                        .cacheControl(CacheControl.maxAge(1, TimeUnit.DAYS)
                                .cachePrivate()
                                .immutable());
            } else {
                builder.cacheControl(CacheControl.noStore().cachePrivate());
            }
            return builder.contentLength(size)
                    .body(new SizedInputStreamResource(handle.content(), size));
        } catch (RuntimeException exception) {
            // The response never took ownership of the stream, so the handle
            // must not leak when building the entity fails mid-flight.
            try {
                handle.close();
            } catch (Exception suppressed) {
                exception.addSuppressed(suppressed);
            }
            throw exception;
        }
    }

    /**
     * {@code 304 Not Modified} for a matching {@code If-None-Match}: the ETag
     * and the caching policy are repeated, the body is absent, and storage is
     * never opened.
     */
    private static ResponseEntity<Void> notModified(String etag) {
        return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                .eTag(etag)
                .cacheControl(CacheControl.maxAge(1, TimeUnit.DAYS)
                        .cachePrivate()
                        .immutable())
                .build();
    }

    /** Attachment metadata for the key, or {@code null} when there is no row. */
    private MessageAttachment findAttachment(String storageKey) {
        if (attachmentRepository == null) {
            return null;
        }
        return attachmentRepository.findByStorageKey(storageKey).orElse(null);
    }

    /**
     * Strong entity tag from the immutable attachment identity. Stored bytes
     * never change after upload, so {@code id} + {@code created_at} identify
     * the representation for its whole lifetime.
     */
    private static String etagOf(MessageAttachment attachment) {
        // Legacy rows without a creation timestamp still never change bytes,
        // so the id alone identifies the representation.
        if (attachment.getCreatedAt() == null) {
            return "\"" + attachment.getId() + "\"";
        }
        return "\"" + attachment.getId() + "-" + attachment.getCreatedAt().toEpochMilli() + "\"";
    }

    /**
     * RFC 9110 {@code If-None-Match}: a comma-separated list, a {@code W/}
     * weak prefix (compared as if strong, as GET allows), or {@code *} all
     * count as a match for the current representation.
     */
    private static boolean ifNoneMatchMatches(String ifNoneMatch, String etag) {
        if (ifNoneMatch == null || ifNoneMatch.isBlank()) {
            return false;
        }
        for (String candidate : ifNoneMatch.split(",")) {
            String tag = candidate.trim();
            if (tag.startsWith("W/")) {
                tag = tag.substring(2).trim();
            }
            if ("*".equals(tag) || tag.equals(etag)) {
                return true;
            }
        }
        return false;
    }

    /** Persisted media type, then key extension, then octet-stream. */
    private static String storedContentType(MessageAttachment attachment, String storageKey) {
        String stored = attachment == null ? null : attachment.getMimeType();
        if (stored != null && !stored.isBlank()) {
            return stored;
        }
        String guessed = URLConnection.guessContentTypeFromName(storageKey);
        return guessed == null ? MediaType.APPLICATION_OCTET_STREAM_VALUE : guessed;
    }

    /**
     * Serves one byte range. The size and the sniff window come from a single
     * bounded leading read, and the body is one exact backend range read, so
     * the skipped bytes never cross the network.
     */
    private ResponseEntity<?> serveRange(String storageKey, String rangeHeader) {
        StorageService.PrefixRead prefix = storageService.readPrefix(storageKey, SNIFF_PREFIX_LENGTH);
        long size = prefix.sizeBytes();
        ByteRanges.ByteRange range = ByteRanges.parse(rangeHeader, size);
        byte[] suffix = sniffSuffix(storageKey, size, prefix.bytes());
        String contentType = contentType(prefix.bytes(), suffix);
        long start = range.start();
        long end = range.end();
        long count = range.count();
        StorageService.StreamHandle handle = storageService.openRange(storageKey, start, count);
        return ResponseEntity.status(HttpStatus.PARTIAL_CONTENT)
                .contentType(MediaType.parseMediaType(contentType))
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .header(HttpHeaders.ACCEPT_RANGES, ByteRanges.BYTES_UNIT)
                .header(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + size)
                .cacheControl(CacheControl.noStore().cachePrivate())
                .contentLength(count)
                // The resource carries exactly the requested bytes, so the
                // converter writes the slice without buffering the file.
                .body(new SizedInputStreamResource(handle.content(), count));
    }

    private byte[] sniffSuffix(String storageKey, long size, byte[] prefix) {
        if (!MagicBytes.isIsoBmffUndetermined(prefix) || size <= prefix.length) {
            return null;
        }
        return storageService.readSuffix(storageKey, size, SNIFF_SUFFIX_LENGTH);
    }

    private static String contentType(byte[] prefix, byte[] suffix) {
        String contentType = MagicBytes.sniff(prefix, suffix);
        return contentType == null ? MediaType.APPLICATION_OCTET_STREAM_VALUE : contentType;
    }

    private static String extractKey(HttpServletRequest request) {
        String path = null;
        Object mapped = request.getAttribute(HandlerMapping.PATH_WITHIN_HANDLER_MAPPING_ATTRIBUTE);
        if (mapped instanceof String value) {
            path = value;
        }
        if (path == null) {
            path = request.getRequestURI();
            String contextPath = request.getContextPath();
            if (contextPath != null && !contextPath.isEmpty() && path.startsWith(contextPath)) {
                path = path.substring(contextPath.length());
            }
        }
        if (path == null || !path.startsWith(FILES_PREFIX)) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        }
        String key = path.substring(FILES_PREFIX.length());
        if (key.isBlank() || key.contains("..") || key.contains("\\")) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        }
        return key;
    }
}
