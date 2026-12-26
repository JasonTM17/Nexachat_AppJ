package com.nexachat.attachment.controller;

import com.nexachat.common.util.MagicBytes;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.feed.support.FeedImageAccess;
import com.nexachat.feed.service.FeedImageService;
import com.nexachat.message.dto.AttachmentServingRow;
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
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import com.nexachat.attachment.service.AttachmentService;
import com.nexachat.attachment.service.AvatarVariantService;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.attachment.support.AvatarUrlPolicy;
import com.nexachat.attachment.support.ByteRanges;
import com.nexachat.attachment.support.MediaResponseHelper;
import com.nexachat.attachment.support.SizedInputStreamResource;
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
 * {@code Cache-Control: private, max-age=604800, immutable}. Server-generated
 * avatar keys ({@code avatars/<uuid>.<ext>} per {@link AvatarUrlPolicy}) are
 * immutable too — a replacement upload stores a new UUID key and deletes the
 * old one — so they carry a strong ETag derived from the storage key and the
 * same cache policy. A matching {@code If-None-Match} (single tag, weak form,
 * list, or {@code *}) is answered with {@code 304 Not Modified} and no storage
 * read at all. Other keys with no attachment row — hand-placed or legacy
 * {@code avatars/} names and other profile-public files — keep the previous
 * {@code no-store, private} behaviour; disappearing attachments stay
 * {@code no-store} without an ETag.</p>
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
 * <p><b>Authorization (phase-09 fix, fail-closed):</b> before serving, the key is checked
 * against {@code message_attachments} via
 * {@link AttachmentService#assertStorageKeyReadable}: a key belonging to a
 * message attachment is served only to its owner or to a member of the bound
 * conversation (unbound uploads are owner-only). The serving path fails closed on
 * any key that has no row in its own table: only {@code avatars/} keys bypass the
 * row checks (they carry no membership concept), an {@code attachments/} key
 * without an attachment row and a {@code feed/} key without a {@code public_images}
 * row (or rejected by {@link FeedImageAccess}) answer {@code FILE_NOT_FOUND}, and
 * every other prefix is unrecognized and fails closed too.</p>
 *
 * <p>Prefixes are gated to their own namespace so no request queries a table
 * that cannot hold its key: the {@code message_attachments} lookup runs only
 * for {@code attachments/} keys and non-server-generated {@code avatars/} keys
 * (a server-generated avatar key can never have an attachment row, and a
 * {@code feed/} key has its own rule), while {@link FeedImageAccess} runs only
 * for {@code feed/} keys. Hand-placed {@code avatars/} keys and unknown
 * prefixes keep their previous fail-closed behaviour.</p>
 *
 * <p><b>Avatar thumbnails:</b> {@code GET /api/v1/files/avatars/<uuid>.<ext>?w=96|160|320}
 * serves an on-demand resized JPEG for server-generated avatar keys after the
 * same authentication, key validation and authorization checks. The optional
 * {@code w} query parameter is allowlisted ({@link AvatarVariantService});
 * absent or blank keeps the full-size response, and any other value fails with
 * {@code VALIDATION_FAILED}. Variant responses carry a strong variant ETag and
 * the same {@code private, max-age=604800, immutable} cache policy: an explicit
 * matching {@code If-None-Match} tag is answered {@code 304} before storage is
 * opened, while a wildcard {@code *} is only honored after the variant was
 * rendered or found in cache. WebP, corrupt, unsupported, narrow and legacy
 * sources transparently fall back to the existing full-size response; Range
 * requests, disappearing attachments and non-avatar keys keep their existing
 * behaviour.</p>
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
    /** Immutable media (attachments, server-generated avatars, variants) cache for 7 days. */
    private static final CacheControl IMMUTABLE_MEDIA_CACHE =
            CacheControl.maxAge(7, TimeUnit.DAYS).cachePrivate().immutable();

    private final StorageService storageService;
    private final AttachmentService attachmentService;
    private final AvatarVariantService avatarVariantService;
    private FeedImageAccess feedImageAccess;
    private FeedImageService feedImageService;

    /** Test-friendly constructor using a private default variant service. */
    public FileController(StorageService storageService, AttachmentService attachmentService) {
        this(storageService, attachmentService, new AvatarVariantService());
    }

    @Autowired
    public FileController(StorageService storageService, AttachmentService attachmentService,
                          AvatarVariantService avatarVariantService) {
        this.storageService = storageService;
        this.attachmentService = attachmentService;
        this.avatarVariantService = avatarVariantService;
    }

    /**
     * Optional so the attachment slice keeps working without the feed; when the
     * feed is present its images get the feed's own visibility rule.
     */
    @Autowired(required = false)
    public void setFeedImageAccess(FeedImageAccess feedImageAccess) {
        this.feedImageAccess = feedImageAccess;
    }

    /**
     * Optional feed service used to fail closed on raw {@code feed/} keys: the
     * key must map to a {@code public_images} row or it is not servable here.
     */
    @Autowired(required = false)
    public void setFeedImageService(FeedImageService feedImageService) {
        this.feedImageService = feedImageService;
    }

    @GetMapping("/api/v1/files/**")
    public ResponseEntity<?> serve(HttpServletRequest request,
                                   @AuthenticationPrincipal JwtPrincipal principal) {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        String storageKey = extractKey(request);
        // Note media has its own visibility-checked routes (/api/v1/notes/{id}/image);
        // never expose raw notes/* keys on the generic files endpoint.
        if (storageKey.startsWith("notes/")) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Not authorized to access this file");
        }
        // Fail closed on unknown prefixes: only avatars are profile-public. An
        // attachments/ key needs a message_attachments row that passed the authZ
        // check, and a feed/ key needs a public_images row that passed the feed
        // rule — a key with no row in its own table is never served raw.
        boolean avatarsKey = storageKey.startsWith("avatars/");
        boolean attachmentsKey = storageKey.startsWith("attachments/");
        boolean feedKey = storageKey.startsWith("feed/");
        if (!avatarsKey && !attachmentsKey && !feedKey) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        }
        // Member-check fires only for keys bound to a message attachment row.
        // Storage keys are minted per namespace, so only attachments/ (and
        // hand-placed, non-policy avatars/ keys kept fail-closed) can map to a
        // message_attachments row; server-generated avatar keys hit no table
        // here at all, and feed/ keys are governed by FeedImageAccess below.
        boolean serverGeneratedAvatarKey =
                avatarsKey && AvatarUrlPolicy.isServerGeneratedAvatarStorageKey(storageKey);
        AttachmentServingRow attachment = null;
        if (!feedKey && !serverGeneratedAvatarKey) {
            attachment = attachmentService
                    .assertStorageKeyReadable(storageKey, principal.userId())
                    .orElse(null);
        }
        if (attachmentsKey && attachment == null) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        }
        // Feed images carry their own rule; other keys are unaffected.
        if (feedKey && feedImageAccess != null) {
            feedImageAccess.assertStorageKeyReadable(storageKey, principal.userId());
        }
        if (feedKey && (feedImageService == null || !feedImageService.hasFeedImageRow(storageKey))) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        }

        // Validate the optional thumbnail width only after the existing
        // authentication, key, attachment and feed checks have run, and only
        // for avatar paths so other file routes keep their exact contract.
        Integer variantWidth = avatarsKey
                ? AvatarVariantService.parseWidth(request.getParameter("w"))
                : null;
        String rangeHeader = request.getHeader(HttpHeaders.RANGE);
        if (rangeHeader != null && !rangeHeader.isBlank()) {
            return serveRange(storageKey, attachment, rangeHeader);
        }
        if (variantWidth != null && attachment == null) {
            ResponseEntity<?> variant = serveAvatarVariant(
                    storageKey, variantWidth, request.getHeader(HttpHeaders.IF_NONE_MATCH));
            if (variant != null) {
                return variant;
            }
        }
        return serveWhole(storageKey, attachment, request.getHeader(HttpHeaders.IF_NONE_MATCH));
    }

    /**
     * Resized JPEG avatar response for a server-generated avatar key. An
     * explicit matching variant validator (weak or strong) is answered 304
     * before any storage access; a wildcard {@code *} is only honored after
     * the variant was actually rendered or found in cache. Unsupported,
     * corrupt, narrow or legacy sources return {@code null} so the caller
     * falls through to the existing full-size response.
     */
    private ResponseEntity<?> serveAvatarVariant(String storageKey, int width, String ifNoneMatch) {
        if (!AvatarVariantService.supportsVariantKey(storageKey)) {
            return null;
        }
        String etag = AvatarVariantService.variantEtag(storageKey, width);
        if (MediaResponseHelper.ifNoneMatchExactMatches(ifNoneMatch, etag)) {
            return notModified(etag);
        }
        Optional<byte[]> variant = avatarVariantService.getOrRender(storageKey, width,
                () -> renderAvatarVariant(storageKey, width));
        if (variant.isEmpty()) {
            return null;
        }
        if (MediaResponseHelper.ifNoneMatchMatches(ifNoneMatch, etag)) {
            return notModified(etag);
        }
        byte[] bytes = variant.get();
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_JPEG)
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .eTag(etag)
                .cacheControl(IMMUTABLE_MEDIA_CACHE)
                .contentLength(bytes.length)
                .body(new SizedInputStreamResource(new ByteArrayInputStream(bytes), bytes.length));
    }

    /**
     * Reads one bounded copy of the immutable avatar key and renders the
     * variant; returns empty so the controller serves the full-size original.
     */
    private Optional<byte[]> renderAvatarVariant(String storageKey, int width) {
        byte[] original;
        try (StorageService.StreamHandle handle = storageService.open(storageKey)) {
            if (handle == null || handle.sizeBytes() < 0
                    || handle.sizeBytes() > StorageService.MAX_FILE_SIZE_BYTES) {
                return Optional.empty();
            }
            original = readBoundedBytes(handle.content());
            if (original == null) {
                return Optional.empty();
            }
        } catch (IOException failure) {
            return Optional.empty();
        }
        return avatarVariantService.encodeVariant(
                original, storedContentType(null, storageKey), width);
    }

    private static byte[] readBoundedBytes(InputStream input) throws IOException {
        if (input == null) {
            return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16 * 1024];
        long total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > StorageService.MAX_FILE_SIZE_BYTES) {
                return null;
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    /**
     * Streams the whole object through one backend read. The Content-Type
     * comes from the persisted attachment metadata (with the key's filename
     * extension and {@code application/octet-stream} as fallbacks), so no
     * sniff prefix is ever read and the serving stream is handed to the
     * response unopened.
     */
    private ResponseEntity<?> serveWhole(String storageKey, AttachmentServingRow attachment, String ifNoneMatch) {
        boolean disappearing = attachment != null && attachment.disappearing();
        String etag = serveEtag(storageKey, attachment, disappearing);
        if (etag != null && MediaResponseHelper.ifNoneMatchMatches(ifNoneMatch, etag)) {
            return notModified(etag);
        }
        StorageService.StreamHandle handle = storageService.open(storageKey);
        return MediaResponseHelper.respondSafely(handle, h -> {
            String contentType = storedContentType(attachment, storageKey);
            long size = h.sizeBytes();
            ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType(contentType))
                    .header("X-Content-Type-Options", "nosniff")
                    .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                    .header(HttpHeaders.ACCEPT_RANGES, ByteRanges.BYTES_UNIT);
            if (etag != null) {
                builder.eTag(etag)
                        .cacheControl(IMMUTABLE_MEDIA_CACHE);
            } else {
                builder.cacheControl(CacheControl.noStore().cachePrivate());
            }
            return builder.contentLength(size)
                    .body(new SizedInputStreamResource(h.content(), size));
        });
    }

    /**
     * {@code 304 Not Modified} for a matching {@code If-None-Match}: the ETag
     * and the caching policy are repeated, the body is absent, and storage is
     * never opened.
     */
    private static ResponseEntity<Void> notModified(String etag) {
        return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                .eTag(etag)
                .cacheControl(IMMUTABLE_MEDIA_CACHE)
                .build();
    }


    /**
     * Strong ETag for the whole-object representation: the immutable
     * attachment identity when a row exists, otherwise the immutable
     * server-generated avatar key. Disappearing attachments and keys outside
     * the avatar policy stay uncached without an ETag.
     */
    private static String serveEtag(String storageKey, AttachmentServingRow attachment, boolean disappearing) {
        if (disappearing) {
            return null;
        }
        if (attachment != null) {
            return etagOf(attachment);
        }
        if (AvatarUrlPolicy.isServerGeneratedAvatarStorageKey(storageKey)) {
            return MediaResponseHelper.strongEtagForStorageKey(storageKey);
        }
        return null;
    }

    /**
     * Strong entity tag from the immutable attachment identity. Stored bytes
     * never change after upload, so {@code id} + {@code created_at} identify
     * the representation for its whole lifetime.
     */
    private static String etagOf(AttachmentServingRow attachment) {
        return MediaResponseHelper.strongEtag(attachment.id(), attachment.createdAt());
    }

    private static boolean ifNoneMatchMatches(String ifNoneMatch, String etag) {
        return MediaResponseHelper.ifNoneMatchMatches(ifNoneMatch, etag);
    }

    /** Persisted media type, then key extension, then octet-stream. */
    private static String storedContentType(AttachmentServingRow attachment, String storageKey) {
        String stored = attachment == null ? null : attachment.mimeType();
        return MediaResponseHelper.resolveMimeType(stored, storageKey);
    }

    /**
     * Serves one byte range. Uses persisted DB attachment size and MIME directly when
     * present ({@code <= 1} storage range call, 0 prefix/suffix sniffs), falling back to a
     * bounded leading sniff otherwise; wraps the returned {@link StorageService.StreamHandle}
     * in {@link MediaResponseHelper#respondSafely} so header formatting errors never leak streams.
     */
    private ResponseEntity<?> serveRange(String storageKey, AttachmentServingRow attachment, String rangeHeader) {
        long size;
        String contentType;
        if (attachment != null
                && attachment.sizeBytes() > 0
                && attachment.mimeType() != null
                && !attachment.mimeType().isBlank()) {
            size = attachment.sizeBytes();
            contentType = attachment.mimeType();
        } else {
            StorageService.PrefixRead prefix = storageService.readPrefix(storageKey, SNIFF_PREFIX_LENGTH);
            size = prefix.sizeBytes();
            byte[] suffix = sniffSuffix(storageKey, size, prefix.bytes());
            contentType = contentType(prefix.bytes(), suffix);
        }
        ByteRanges.ByteRange range = ByteRanges.parse(rangeHeader, size);
        long start = range.start();
        long end = range.end();
        long count = range.count();
        StorageService.StreamHandle handle = storageService.openRange(storageKey, start, count);
        return MediaResponseHelper.respondSafely(handle, h -> ResponseEntity.status(HttpStatus.PARTIAL_CONTENT)
                .contentType(MediaType.parseMediaType(contentType))
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .header(HttpHeaders.ACCEPT_RANGES, ByteRanges.BYTES_UNIT)
                .header(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + size)
                .cacheControl(CacheControl.noStore().cachePrivate())
                .contentLength(count)
                // The resource carries exactly the requested bytes, so the
                // converter writes the slice without buffering the file.
                .body(new SizedInputStreamResource(h.content(), count)));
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
