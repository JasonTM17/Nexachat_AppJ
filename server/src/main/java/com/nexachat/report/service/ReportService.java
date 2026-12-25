package com.nexachat.report.service;

import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.feed.support.FeedReportTargets;
import com.nexachat.message.entity.Message;
import com.nexachat.message.repository.MessageRepository;
import com.nexachat.notes.service.NotesService;
import com.nexachat.report.dto.CreateReportRequest;
import com.nexachat.report.dto.ReportPageResponse;
import com.nexachat.report.dto.ReportResponse;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import com.nexachat.report.entity.Report;
import com.nexachat.report.repository.ReportRepository;
/**
 * Abuse reports (V38 safety): {@code POST /reports} and the paged
 * {@code GET /reports/mine} list.
 *
 * <p><b>Validation order:</b> rate limit → target authorization → open-report
 * dedupe → insert. A reporter must be able to see what they report: a USER
 * target must exist and be active, a MESSAGE target must sit in a
 * conversation the reporter belonged to when it was created (and a
 * peer-suppressed row reports as MESSAGE_NOT_FOUND to everyone but its
 * sender — the same "cannot see it" boundary as every other read model),
 * and a CONVERSATION target requires current membership.
 *
 * <p><b>Idempotency:</b> at most one OPEN report per (reporter, target) —
 * the partial unique index enforces it; a repeat submit returns the
 * existing row with {@code created=false} so client retries converge.
 */
@Service
public class ReportService {

    private static final Logger log = LoggerFactory.getLogger(ReportService.class);

    public static final int SUBMIT_LIMIT = 20;
    public static final Duration SUBMIT_WINDOW = Duration.ofHours(1);
    public static final int MAX_PAGE_LIMIT = 100;
    public static final int DEFAULT_PAGE_LIMIT = 50;
    public static final int SNAPSHOT_MAX = 500;

    private record Cursor(Instant createdAt, UUID id) {
    }

    /** Evidence copy for the report row; {@code body} null when there is none. */
    private record Snapshot(String body, boolean reporterProvided, UUID noteAuthorId,
                            Integer noteRevision) {

        private Snapshot(String body, boolean reporterProvided) {
            this(body, reporterProvided, null, null);
        }

        public static final Snapshot NONE = new Snapshot(null, false);
    }

    /** Outcome of {@link #submit}: the report plus whether this call created it. */
    public record Result(ReportResponse report, boolean created) {
    }

    private final ReportRepository reportRepository;
    private final UserRepository userRepository;
    private final MessageRepository messageRepository;
    private final ConversationRepository conversationRepository;
    private final ConversationMemberRepository memberRepository;
    private final RateLimitService rateLimitService;
    private final QuotaStore quotaStore;
    private final Clock clock;
    private final FeedReportTargets feedTargets;
    private final NotesService notes;
    private final ObjectProvider<PlatformTransactionManager> transactionManagers;

    public ReportService(ReportRepository reportRepository,
                         UserRepository userRepository,
                         MessageRepository messageRepository,
                         ConversationRepository conversationRepository,
                         ConversationMemberRepository memberRepository,
                         RateLimitService rateLimitService,
                         Clock clock) {
        this(reportRepository, userRepository, messageRepository, conversationRepository,
                memberRepository, rateLimitService, null, clock, null, null, null);
    }

    public ReportService(ReportRepository reportRepository,
                         UserRepository userRepository,
                         MessageRepository messageRepository,
                         ConversationRepository conversationRepository,
                         ConversationMemberRepository memberRepository,
                         RateLimitService rateLimitService,
                         Clock clock,
                         FeedReportTargets feedTargets, NotesService notes,
                         ObjectProvider<PlatformTransactionManager> transactionManagers) {
        this(reportRepository, userRepository, messageRepository, conversationRepository,
                memberRepository, rateLimitService, null, clock, feedTargets, notes, transactionManagers);
    }

    @Autowired
    public ReportService(ReportRepository reportRepository,
                         UserRepository userRepository,
                         MessageRepository messageRepository,
                         ConversationRepository conversationRepository,
                         ConversationMemberRepository memberRepository,
                         RateLimitService rateLimitService,
                         @Autowired(required = false) QuotaStore quotaStore,
                         Clock clock,
                         FeedReportTargets feedTargets, NotesService notes,
                         ObjectProvider<PlatformTransactionManager> transactionManagers) {
        this.reportRepository = reportRepository;
        this.userRepository = userRepository;
        this.messageRepository = messageRepository;
        this.conversationRepository = conversationRepository;
        this.memberRepository = memberRepository;
        this.rateLimitService = rateLimitService;
        this.quotaStore = quotaStore;
        this.clock = clock;
        this.feedTargets = feedTargets;
        this.notes = notes;
        this.transactionManagers = transactionManagers;
    }

    /**
     * Note submissions hold the visibility locks through the write. For
     * existing target types the insert's transaction rolls back before the
     * dedupe re-read on a concurrent duplicate.
     */
    public Result submit(UUID userId, CreateReportRequest request) {
        // Run cheap non-DB syntactic guards before consuming quota; keep DB
        // target existence checks after quota to prevent unthrottled probing.
        String details = normalizeOptional(request.details());
        if (request.targetType() == Report.TargetType.NOTE && request.expectedNoteVersion() == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "expectedNoteVersion is required for Note reports");
        }
        if (request.targetType() == Report.TargetType.USER && userId.equals(request.targetId())) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Cannot report yourself");
        }
        RateLimitService.Consumption consumption = quotaStore != null
                ? quotaStore.tryConsume("report:submit:" + userId, SUBMIT_LIMIT, SUBMIT_WINDOW)
                : rateLimitService.tryConsume("report:submit:" + userId, SUBMIT_LIMIT, SUBMIT_WINDOW);
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Too many reports",
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }

        if (request.targetType() == Report.TargetType.NOTE) {
            Integer[] resolvedRevision = new Integer[1];
            try {
                return new TransactionTemplate(transactionManagers.getObject()).execute(status -> {
                    NotesService.ReportTarget target = notes.reportTarget(userId, request.targetId(), request.expectedNoteVersion());
                    resolvedRevision[0] = target.revision();
                    return saveOnce(userId, request, details, new Snapshot(target.text(), false,
                            target.authorId(), target.revision()));
                });
            } catch (DataIntegrityViolationException concurrentDuplicate) {
                if (resolvedRevision[0] == null) {
                    throw concurrentDuplicate;
                }
                return reportRepository.findOpenNote(userId, request.targetId(), resolvedRevision[0])
                        .map(report -> new Result(ReportResponse.from(report), false))
                        .orElseThrow(() -> concurrentDuplicate);
            }
        }

        Snapshot snapshot = switch (request.targetType()) {
            case USER -> {
                User target = userRepository.findById(request.targetId())
                        .filter(u -> u.getDeletedAt() == null)
                        .orElseThrow(() -> ApiException.of(
                                ApiErrorCode.USER_NOT_FOUND, "User not found"));
                yield Snapshot.NONE;
            }
            case MESSAGE -> messageSnapshot(validateMessageTarget(userId, request.targetId()), request);
            case CONVERSATION -> {
                if (!conversationRepository.existsById(request.targetId())) {
                    throw ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND,
                            "Conversation not found");
                }
                if (!memberRepository.existsByConversation_IdAndUser_Id(
                        request.targetId(), userId)) {
                    throw ApiException.of(ApiErrorCode.NOT_MEMBER,
                            "Not a member of this conversation");
                }
                yield Snapshot.NONE;
            }
            case POST -> feedPostSnapshot(feedTargets == null ? Optional.empty()
                    : feedTargets.visiblePostBody(userId, request.targetId()));
            case COMMENT -> feedSnapshot(feedTargets == null ? Optional.empty()
                    : feedTargets.visibleCommentBody(userId, request.targetId()),
                    ApiErrorCode.COMMENT_NOT_FOUND);
            case NOTE -> throw new IllegalStateException("Note reports require their visibility transaction");
        };

        try {
            return saveOnce(userId, request, details, snapshot);
        } catch (DataIntegrityViolationException concurrentDuplicate) {
            // The partial unique index refused the row; the winning report is a valid retry result.
            return reportRepository.findOpen(userId, request.targetType(), request.targetId())
                    .map(report -> new Result(ReportResponse.from(report), false))
                    .orElseThrow(() -> concurrentDuplicate);
        }
    }

    private Result saveOnce(UUID userId, CreateReportRequest request, String normalizedDetails,
                            Snapshot snapshot) {
        Optional<Report> open = snapshot.noteRevision() == null
                ? reportRepository.findOpen(userId, request.targetType(), request.targetId())
                : reportRepository.findOpenNote(userId, request.targetId(), snapshot.noteRevision());
        if (open.isPresent()) {
            return new Result(ReportResponse.from(open.get()), false);
        }

        Report report = reportRepository.saveAndFlush(Report.create(
                userRepository.getReferenceById(userId), request.targetType(),
                request.targetId(), request.reason(), normalizedDetails, snapshot.body(),
                snapshot.reporterProvided(), clock.instant(), snapshot.noteAuthorId(),
                snapshot.noteRevision()));
        log.info("Report {} filed by {} on {} {}", report.getId(), userId,
                request.targetType(), request.targetId());
        return new Result(ReportResponse.from(report), true);
    }

    /** The reporter must have been able to read the message when it arrived, and it must not have expired. */
    private Message validateMessageTarget(UUID userId, UUID messageId) {
        Message message = messageRepository.findById(messageId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.MESSAGE_NOT_FOUND, "Message not found"));
        if (message.isPeerSuppressed() && !message.getSender().getId().equals(userId)) {
            throw ApiException.of(ApiErrorCode.MESSAGE_NOT_FOUND, "Message not found");
        }
        if (message.getExpiresAt() != null && !message.getExpiresAt().isAfter(clock.instant())) {
            throw ApiException.of(ApiErrorCode.MESSAGE_NOT_FOUND, "Message not found");
        }
        if (!memberRepository.existsAdmittedAt(
                message.getConversation().getId(), userId, message.getCreatedAt())) {
            throw ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a member of this conversation");
        }
        return message;
    }

    /**
     * Evidence copy for a message target. A server-readable message is copied
     * from the row itself — the reporter's own snapshot field is ignored so it
     * cannot be forged; an E2EE one can only carry what the reporter typed.
     */
    private static Snapshot messageSnapshot(Message message, CreateReportRequest request) {
        if (message.getEncryption() == null) {
            return new Snapshot(truncate(message.getContent()), false);
        }
        if (request.messageSnapshot() != null && request.messageSnapshot().indexOf('\0') >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "messageSnapshot must not contain NUL bytes");
        }
        String provided = truncate(request.messageSnapshot());
        return new Snapshot(provided, provided != null);
    }

    /**
     * Evidence copy for a feed target. The body is always server-readable, so
     * it is copied from the row; a target the reporter cannot see is reported
     * as missing, the same boundary every feed read applies.
     */
    private static Snapshot feedSnapshot(Optional<String> body, ApiErrorCode notFound) {
        return new Snapshot(truncate(body.orElseThrow(() -> ApiException.of(notFound))), false);
    }

    private static Snapshot feedPostSnapshot(Optional<FeedReportTargets.PostBody> post) {
        FeedReportTargets.PostBody body = post.orElseThrow(() -> ApiException.of(ApiErrorCode.POST_NOT_FOUND));
        return new Snapshot(truncate(body.value()), false);
    }

    /** Newest-first keyset page of the reporter's own filings. */
    @Transactional(readOnly = true)
    public ReportPageResponse listMine(UUID userId, Integer limit, String cursorToken) {
        int pageSize = normalizeLimit(limit);
        Cursor cursor = cursorToken == null ? null : decodeCursor(cursorToken);
        List<Report> rows = cursor == null
                ? reportRepository.findMinePageFirst(userId, PageRequest.of(0, pageSize + 1))
                : reportRepository.findMinePageAfter(userId, cursor.createdAt(), cursor.id(),
                        PageRequest.of(0, pageSize + 1));
        boolean hasMore = rows.size() > pageSize;
        List<Report> page = hasMore ? rows.subList(0, pageSize) : rows;
        String nextCursor = hasMore && !page.isEmpty()
                ? encodeCursor(page.get(page.size() - 1))
                : null;
        return new ReportPageResponse(
                page.stream().map(ReportResponse::from).toList(), nextCursor);
    }

    private static String truncate(String content) {
        if (content == null || content.length() <= SNAPSHOT_MAX) {
            return content;
        }
        String snapshot = content.substring(0, SNAPSHOT_MAX);
        // A raw char cut can split a UTF-16 surrogate pair (the 500th unit
        // landing on an emoji's high surrogate) — drop the dangling half so
        // the stored snapshot stays valid encodable text.
        if (Character.isHighSurrogate(snapshot.charAt(snapshot.length() - 1))) {
            snapshot = snapshot.substring(0, snapshot.length() - 1);
        }
        return snapshot;
    }

    private static String normalizeOptional(String value) {
        if (value == null) {
            return null;
        }
        if (value.indexOf('\0') >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "details must not contain NUL bytes");
        }
        return value.isBlank() ? null : value;
    }

    private static int normalizeLimit(Integer limit) {
        if (limit == null) {
            return DEFAULT_PAGE_LIMIT;
        }
        return limit < 1 ? 1 : Math.min(limit, MAX_PAGE_LIMIT);
    }

    private static String encodeCursor(Report report) {
        String value = "v1|" + report.getCreatedAt() + "|" + report.getId();
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static Cursor decodeCursor(String token) {
        try {
            String value = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
            String[] fields = value.split("\\|", -1);
            if (fields.length != 3 || !"v1".equals(fields[0])) {
                throw new IllegalArgumentException("invalid cursor version");
            }
            return new Cursor(Instant.parse(fields[1]), UUID.fromString(fields[2]));
        } catch (RuntimeException ex) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid reports cursor");
        }
    }
}
