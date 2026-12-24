package com.nexachat.rag.support;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.nexachat.rag.model.RagContextItem;
import com.nexachat.rag.model.RagMessage;
/**
 * Rewrites unambiguous member display names in an ask question to the anonymized sender
 * labels of the prompt context. Provider prompts expose only labels such as U1/U2, so a
 * member whose name is written out ("Minh Khoa đã nhận những việc gì?") otherwise looks
 * like a stranger to the model and a correct question becomes an abstention. The
 * provider still answers with the label, which AskService resolves back to the visible
 * display name after validation.
 */
public final class RagMemberLabels {

    private RagMemberLabels() {
    }

    public static String rewriteMentions(
            String question, List<RagContextItem> context, Map<UUID, RagMessage> messages) {
        if (question == null || question.isBlank() || context == null || context.isEmpty()
                || messages == null || messages.isEmpty()) {
            return question;
        }
        Map<String, String> labelByName = new LinkedHashMap<>();
        Set<String> ambiguous = new HashSet<>();
        for (RagContextItem item : context) {
            if (item == null || item.senderLabel() == null || item.senderLabel().isBlank()) {
                continue;
            }
            for (UUID messageId : item.messageIds()) {
                RagMessage message = messages.get(messageId);
                if (message == null) {
                    continue;
                }
                String name = message.senderName();
                if (name == null || name.isBlank()) {
                    break;
                }
                String previous = labelByName.putIfAbsent(name, item.senderLabel());
                if (previous != null && !previous.equals(item.senderLabel())) {
                    ambiguous.add(name);
                }
                break;
            }
        }
        ambiguous.forEach(labelByName::remove);
        if (labelByName.isEmpty()) {
            return question;
        }
        List<String> names = new ArrayList<>(labelByName.keySet());
        names.sort(Comparator.comparingInt(String::length).reversed());
        String rewritten = question;
        for (String name : names) {
            Pattern mention = Pattern.compile(
                    "(?<![\\p{L}\\p{M}])" + Pattern.quote(name) + "(?![\\p{L}\\p{M}])",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            Matcher matcher = mention.matcher(rewritten);
            StringBuffer labelled = new StringBuffer();
            while (matcher.find()) {
                matcher.appendReplacement(labelled, Matcher.quoteReplacement(labelByName.get(name)));
            }
            matcher.appendTail(labelled);
            rewritten = labelled.toString();
        }
        return rewritten;
    }
}
