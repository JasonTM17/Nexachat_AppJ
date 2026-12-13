package com.nexachat.rag;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Last-resort check for provider-first answers: the reply must cite at least one
 * supplied message and may not invent numbers. Every maximal digit run in the
 * answer — the digits inside tokens like "9", "17:30", "20/12" or "1,5" — has to
 * occur as a digit run inside the cited message texts or the question itself.
 * "9" is not grounded by "9 giờ" being absent while "19" appears: runs are
 * compared as maximal sequences, so a run inside "1900" does not ground "19".
 *
 * <p>Three numeric shapes never carry information the model could invent:
 * anonymized sender labels such as "U2" are identifiers, not quantities, so
 * their digits are excluded; leading zeros are formatting ("09" and "9" name
 * the same value), so runs compare zero-stripped; and a zero-only run right
 * after a colon is clock padding ("9:00" restating "9 giờ"), so it is skipped.</p>
 */
final class RagProviderFirstGrounding {

    private static final Pattern DIGIT_RUN = Pattern.compile("\\d+");
    private static final Pattern SENDER_LABEL_TOKEN = Pattern.compile("\\b[Uu]\\d+\\b");

    private RagProviderFirstGrounding() {
    }

    static boolean grounded(RagLlmAnswer answer, Map<UUID, RagMessage> messages, String question) {
        if (answer == null || answer.citationIds().isEmpty()) {
            return false;
        }
        Set<String> groundedRuns = new HashSet<>();
        for (UUID citationId : answer.citationIds()) {
            RagMessage message = messages.get(citationId);
            if (message != null) {
                collectRuns(message.content(), groundedRuns);
            }
        }
        collectRuns(question, groundedRuns);
        String text = answer.answer() == null ? "" : answer.answer();
        String scrubbed = SENDER_LABEL_TOKEN.matcher(text).replaceAll(" ");
        Matcher matcher = DIGIT_RUN.matcher(scrubbed);
        while (matcher.find()) {
            String run = zeroStripped(matcher.group());
            if (isZero(run) && matcher.start() > 0 && scrubbed.charAt(matcher.start() - 1) == ':') {
                continue;
            }
            if (!groundedRuns.contains(run)) {
                return false;
            }
        }
        return true;
    }

    private static void collectRuns(String text, Set<String> runs) {
        if (text == null) {
            return;
        }
        Matcher matcher = DIGIT_RUN.matcher(text);
        while (matcher.find()) {
            runs.add(zeroStripped(matcher.group()));
        }
    }

    private static String zeroStripped(String run) {
        int leading = 0;
        while (leading < run.length() - 1 && run.charAt(leading) == '0') {
            leading++;
        }
        return run.substring(leading);
    }

    private static boolean isZero(String run) {
        for (int position = 0; position < run.length(); position++) {
            if (run.charAt(position) != '0') {
                return false;
            }
        }
        return true;
    }
}
