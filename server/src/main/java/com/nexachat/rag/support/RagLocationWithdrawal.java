package com.nexachat.rag.support;

import com.nexachat.summary.engine.support.Tokenizer;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.model.ScoredMessage;
/** A later eligible removal can invalidate a previously stated location. */
public final class RagLocationWithdrawal {

    private static final Pattern WHITESPACE = Pattern.compile("(?U)\\s+");
    private static final Pattern SENTENCE_END = Pattern.compile("(?U)(?<=[.!?…])\\s+|\\R");
    private static final Pattern PUNCTUATION_END = Pattern.compile("[.!]+$");
    private static final String ACTOR = "(?:mình|tôi|tớ|em|anh|chị|họ|chúng tôi|chúng mình) ";
    private static final String REMOVAL = "(?:(?:đã|vừa|mới) )?(?:mang|lấy|chuyển|dời|đưa) ";
    private static final Pattern REPLY_WITHDRAWAL = Pattern.compile(ACTOR + REMOVAL + "nó đi rồi"
            + "|(?:vị trí|chỗ) đó không còn đúng(?: nữa)?");

    private RagLocationWithdrawal() {
    }

    private static final Pattern UNSETTLED_DESTINATION = Pattern.compile("chưa rõ (?:chỗ cất|vị trí) mới");

    public static Set<UUID> withdrawn(String subject, List<ScoredMessage> evidence, List<RagMessage> recent,
                               AskDeadline deadline) {
        Pattern explicitWithdrawal = Pattern.compile(ACTOR + REMOVAL + Pattern.quote(normalize(subject))
                + " đi rồi");
        Set<UUID> withdrawn = new HashSet<>();
        for (RagMessage update : recent) {
            if (deadline != null) {
                deadline.check();
            }
            boolean namesSubject = false;
            boolean hasReplyWithdrawal = false;
            boolean unambiguousReply = update.replyToId() != null;
            for (String raw : SENTENCE_END.split(update.content().strip())) {
                String statement = PUNCTUATION_END.matcher(normalize(raw)).replaceFirst("");
                namesSubject |= explicitWithdrawal.matcher(statement).matches();
                boolean replyWithdrawal = REPLY_WITHDRAWAL.matcher(statement).matches();
                hasReplyWithdrawal |= replyWithdrawal;
                unambiguousReply &= replyWithdrawal || UNSETTLED_DESTINATION.matcher(statement).matches();
            }
            boolean retractsReply = hasReplyWithdrawal && unambiguousReply && evidence.stream()
                    .map(ScoredMessage::message)
                    .anyMatch(source -> source.id().equals(update.replyToId()) && changedAfter(update, source));
            if (!namesSubject && !retractsReply) {
                continue;
            }
            // Once bound to this subject, withdrawal affects every earlier location claim.
            // An older duplicate must not become authoritative just because it was not the reply parent.
            for (ScoredMessage candidate : evidence) {
                RagMessage source = candidate.message();
                if (changedAfter(update, source)) {
                    withdrawn.add(source.id());
                }
            }
        }
        return withdrawn;
    }

    private static boolean changedAfter(RagMessage update, RagMessage source) {
        if (update.id().equals(source.id())) {
            return false;
        }
        Instant sourceVersion = source.editedAt() == null ? source.createdAt() : source.editedAt();
        Instant updateVersion = update.editedAt() == null ? update.createdAt() : update.editedAt();
        int chronology = updateVersion.compareTo(sourceVersion);
        return chronology > 0 || chronology == 0 && update.seq() > source.seq();
    }

    private static String normalize(String text) {
        return WHITESPACE.matcher(Tokenizer.nfc(text).toLowerCase(Locale.ROOT).strip()).replaceAll(" ");
    }
}
