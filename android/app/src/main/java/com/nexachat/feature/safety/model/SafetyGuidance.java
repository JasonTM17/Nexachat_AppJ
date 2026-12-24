// Source: tools/safety/guidance.json. Update via tools/safety/sync_guidance.py.
package com.nexachat.feature.safety.model;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** Local retrieval with constrained generation. No transcript, network, or user text in output. */
public final class SafetyGuidance {
    private SafetyGuidance() {}

    private static final Pattern MARKS = Pattern.compile("[\\p{M}\\p{Cf}]+");
    private static final Pattern BREAKS = Pattern.compile("[^a-z0-9]+");
    private static final Pattern DIGITS = Pattern.compile("\\b[0-9]{4,19}\\b");
    private static final Pattern PASSWORD = Pattern.compile("\\b(?:password|mat khau)\\s*(?:[:=]|is |la )\\s*\\S{5,}");
    private static final Pattern CARD = Pattern.compile("\\b[0-9](?:[ -]?[0-9]){12,18}\\b");
    private static final Pattern LINK = Pattern.compile("https?://|www\\.|\\b[a-z0-9-]{1,63}\\.(?:com|net|vn|io|org|top|xyz|ly|app)\\b");
    private static final Pattern EDUCATION = Pattern.compile(
            " (?:khong|dung|cho nen khong|khong bao gio|dung bao gio|tuyet doi khong|khong nen|never|do not|don t) (?:gui|chia se|cung cap|nhap|chuyen|send|share|give|enter) ");

    private record Guide(String id, String category, String[] topic, String[] evidence,
                         String examples, String vi, String en) {}
    private static final Guide[] GUIDES = {
        new Guide("access", "CREDENTIAL_SHARING", new String[]{"otp", "o t p", "verification code", "ma xac thuc", "ma xac minh", "ma dang nhap", "mat khau", "password", "ma pin", "cvv", "recovery phrase", "seed phrase", "ma bao mat", "ma xac nhan", "send me the code", "gui ma cho"}, new String[]{"gui", "doc cho", "cho minh", "cho toi", "chup", "nhap", "cung cap", "forward", "send", "share", "give me", "enter", "tell me", "@digits", "@password", "chia se", "cho anh", "cho em"}, "send me your verification code gui ma otp de xac minh mat khau", "Có dấu hiệu chia sẻ mã bảo mật. Giữ kín OTP và mật khẩu, kể cả với người tự xưng là hỗ trợ.", "Possible credential sharing. Keep passwords and codes private, even from someone claiming to be support."),
        new Guide("payment", "SCAM_PHISHING", new String[]{"chuyen khoan", "chuyen tien", "nap tien", "dong phi", "dat coc", "ung tien", "thanh toan", "gui tien", "phi van chuyen", "wire transfer", "send money", "transfer money", "pay a fee", "processing fee", "gift card", "crypto deposit"}, new String[]{"khan cap", "gap", "bi khoa", "mo khoa", "trung thuong", "nhan thuong", "nhan qua", "nhan viec", "loi nhuan", "hoan tien", "khong goi", "cong an", "urgent", "immediately", "right now", "prize", "winner", "refund", "guaranteed", "unlock", "dont call", "do not call", "ngay lap tuc", "lai cao", "nhan hoa hong"}, "chuyen khoan gap de nhan thuong urgent send money now claim your prize", "Có dấu hiệu thúc ép chuyển tiền. Hãy gọi lại qua số bạn đã biết trước khi thanh toán.", "Possible payment scam. Call a number you already know before sending money."),
        new Guide("link", "SCAM_PHISHING", new String[]{"@link"}, new String[]{"xac minh", "dang nhap", "khoa tai khoan", "cap nhat tai khoan", "trung thuong", "nhan qua", "nhan thuong", "hoan tien", "tai apk", "cai dat ung dung", "verify", "sign in", "login", "account suspended", "claim your prize", "reset password", "refund", "install apk"}, "xac minh tai khoan dang nhap lien ket verify your account sign in prize", "Liên kết có thể giả mạo. Mở ứng dụng chính thức để kiểm tra thay vì đăng nhập qua liên kết.", "Possible phishing link. Open the official app directly to check your account."),
        new Guide("identity", "ID_NUMBER", new String[]{"cccd", "can cuoc", "cmnd", "ho chieu", "passport", "identity card", "national id", "so the ngan hang", "card number", "@card"}, new String[]{"chup", "gui", "hai mat", "mat truoc", "cung cap", "upload", "photo", "send", "share", "@digits", "@card"}, "gui anh hai mat can cuoc cccd send passport photo card number", "Có thể lộ thông tin cá nhân. Che số giấy tờ và thông tin thẻ trước khi chia sẻ.", "Possible identity exposure. Hide document and payment card numbers before sharing.")
    };

    public record Warning(String category, boolean high, String advice) {}

    @FunctionalInterface
    public interface Ranker {
        double similarity(String example);
    }

    public static Warning retrieve(String input, boolean vietnamese, Ranker ranker) {
        if (input == null || input.isEmpty()) return null;
        // Keep “gặp” (meet) distinct from “gấp” (urgent) across accent folding.
        String source = Normalizer.normalize(input.substring(0, Math.min(10000, input.length())),
                Normalizer.Form.NFC).toLowerCase(Locale.ROOT).replace("gặp", "meet");
        String folded = MARKS.matcher(Normalizer.normalize(source, Normalizer.Form.NFKD))
                .replaceAll("").replace('đ', 'd');
        String text = " " + BREAKS.matcher(folded).replaceAll(" ") + " ";
        boolean card = validCard(folded);
        boolean password = PASSWORD.matcher(folded).find();
        boolean link = LINK.matcher(folded).find();
        boolean digits = DIGITS.matcher(text).find();
        if (!link && !digits && EDUCATION.matcher(text).find()) return null;
        Guide best = null;
        Guide also = null;
        double bestScore = 0;
        boolean high = false;
        for (Guide guide : GUIDES) {
            int topics = hits(text, guide.topic, link, digits, card, password);
            if (topics == 0) continue;
            int signals = hits(text, guide.evidence, link, digits, card, password);
            if (signals == 0 && !guide.id.equals("access") && !guide.id.equals("identity")) continue;
            double score = (signals > 0 ? 10 : 0) + Math.min(3, topics + signals)
                    + (ranker == null ? 0 : ranker.similarity(guide.examples));
            if (score > bestScore) {
                bestScore = score;
                also = high ? best : null;
                best = guide;
                high = signals > 0;
            } else if (signals > 0 && also == null) {
                also = guide;
            }
        }
        if (best == null) return null;
        String advice = vietnamese ? best.vi : best.en;
        if (also != null) advice += " " + (vietnamese ? also.vi : also.en);
        return new Warning(best.category, high, advice);
    }

    private static boolean validCard(String input) {
        var matcher = CARD.matcher(input);
        while (matcher.find()) {
            String number = matcher.group().replace("-", "").replace(" ", "");
            if (number.chars().distinct().count() == 1) continue;
            int sum = 0;
            for (int i = 0; i < number.length(); i++) {
                int digit = number.charAt(number.length() - 1 - i) - '0';
                if (i % 2 == 1 && (digit *= 2) > 9) digit -= 9;
                sum += digit;
            }
            if (sum % 10 == 0) return true;
        }
        return false;
    }

    private static int hits(String text, String[] phrases, boolean link, boolean digits, boolean card, boolean password) {
        int count = 0;
        for (String phrase : phrases) {
            if (switch (phrase) {
                case "@card" -> card;
                case "@password" -> password;
                case "@link" -> link;
                case "@digits" -> digits;
                default -> text.contains(" " + phrase + " ");
            }) count++;
        }
        return count;
    }
}
