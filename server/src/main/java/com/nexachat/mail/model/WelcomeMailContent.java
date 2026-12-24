package com.nexachat.mail.model;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
/**
 * Subject, plain text, and responsive HTML of a first-time Google OAuth welcome email,
 * written in one language (Vietnamese or English) using NexaChat's Plum visual system.
 * Uses pure HTML/CSS with zero external images so Gmail/Outlook render cleanly right away.
 */
public record WelcomeMailContent(String subject, String text, String html) {

    private static final String APP_URL = "https://nexachat.io.vn";

    private static final String PLUM = "#733D66";
    private static final String PLUM_DARK = "#592850";
    private static final String PAGE = "#FFF7FC";
    private static final String SOFT_BOX = "#F8EAF5";
    private static final String BADGE_BG = "#F3E5F0";
    private static final String BORDER = "#EADCE7";
    private static final String INK = "#1D1B1E";
    private static final String MUTED = "#6B646A";
    private static final String FONT =
            "-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,'Helvetica Neue',Arial,sans-serif";

    private static final DateTimeFormatter VI_TIME =
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm 'UTC'").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter EN_TIME =
            DateTimeFormatter.ofPattern("MMM d, yyyy 'at' HH:mm 'UTC'", Locale.ENGLISH).withZone(ZoneOffset.UTC);

    private record FeatureItem(String title, String description) {
    }

    private record Copy(
            String lang,
            String subject,
            String preheader,
            String badge,
            String headingNamed,
            String headingGeneric,
            String intro,
            String emailLabel,
            String methodLabel,
            String methodValue,
            String createdLabel,
            String featuresHeading,
            FeatureItem[] features,
            String ctaLabel,
            String securityTitle,
            String securityBody,
            String footerBrand,
            String footerAuto
    ) {
    }

    private static final Copy VIETNAMESE = new Copy(
            "vi",
            "Chào mừng bạn đến với NexaChat",
            "Tài khoản NexaChat của bạn đã được tạo thành công bằng Google.",
            "Google OAuth · Đã xác minh",
            "Chào mừng %s đến với NexaChat!",
            "Chào mừng bạn đến với NexaChat!",
            "Tài khoản NexaChat của bạn vừa được tạo và xác minh tự động thông qua Đăng nhập bằng Google. Bạn có thể bắt đầu trò chuyện ngay trên điện thoại, web và máy tính.",
            "Email đăng nhập",
            "Phương thức",
            "Google OAuth (Đã xác minh)",
            "Thời gian tạo",
            "Bắt đầu nhanh với NexaChat",
            new FeatureItem[] {
                    new FeatureItem(
                            "Nhắn tin tức thời & nhóm",
                            "Nhắn tin riêng tư, lập nhóm và gửi ảnh, video, tài liệu đồng bộ trên mọi thiết bị."),
                    new FeatureItem(
                            "Gọi thoại & video trực tiếp",
                            "Kết nối rõ nét qua WebRTC cùng chia sẻ vị trí và tạo bình chọn ngay trong cuộc trò chuyện."),
                    new FeatureItem(
                            "Trợ lý AI & bảo mật tài khoản",
                            "Tóm tắt hội thoại thông minh, hỗ trợ tiếng Việt – tiếng Anh và quản lý quyền riêng tư trong Hồ sơ.")
            },
            "Mở NexaChat",
            "Không phải bạn thực hiện?",
            "Nếu bạn không tạo tài khoản NexaChat này bằng Google, hãy kiểm tra quyền truy cập ứng dụng bên thứ ba trong Tài khoản Google của bạn và xóa tài khoản trong cài đặt NexaChat.",
            "NexaChat · Nhắn tin nhanh và an toàn",
            "Email này được gửi tự động, vui lòng không trả lời."
    );

    private static final Copy ENGLISH = new Copy(
            "en",
            "Welcome to NexaChat",
            "Your NexaChat account has been created with Google.",
            "Google OAuth · Verified",
            "Welcome to NexaChat, %s!",
            "Welcome to NexaChat!",
            "Your NexaChat account was just created and verified with Sign in with Google. You are all set to chat across mobile, web, and desktop.",
            "Account email",
            "Sign-in method",
            "Google OAuth (Verified)",
            "Created",
            "What you can do right away",
            new FeatureItem[] {
                    new FeatureItem(
                            "Instant 1:1 & group messaging",
                            "Chat privately, organize group conversations, and share photos, videos, and files across devices."),
                    new FeatureItem(
                            "Direct voice & video calls",
                            "Connect clearly over WebRTC alongside live location sharing and in-chat polls."),
                    new FeatureItem(
                            "AI summaries & account security",
                            "Catch up quickly with smart conversation summaries, English–Vietnamese support, and full profile privacy controls.")
            },
            "Open NexaChat",
            "Didn't create this account?",
            "If you didn't sign up for NexaChat with Google, review third-party app access in your Google Account settings and delete the account in NexaChat settings.",
            "NexaChat · Fast, private messaging",
            "This message was sent automatically, please do not reply."
    );

    public static WelcomeMailContent forGoogleSignUp(
            String displayName,
            String email,
            Instant createdAt,
            Locale locale
    ) {
        boolean vietnamese = locale != null && "vi".equalsIgnoreCase(locale.getLanguage());
        Copy copy = vietnamese ? VIETNAMESE : ENGLISH;
        String cleanName = sanitizeDisplayName(displayName);
        String cleanEmail = email == null ? "" : email.trim();
        Instant timestamp = createdAt == null ? Instant.now() : createdAt;
        String formattedTime = (vietnamese ? VI_TIME : EN_TIME).format(timestamp);
        String heading = cleanName.isEmpty()
                ? copy.headingGeneric()
                : copy.headingNamed().formatted(cleanName);

        return new WelcomeMailContent(
                copy.subject(),
                text(copy, heading, cleanEmail, formattedTime),
                html(copy, heading, cleanEmail, formattedTime)
        );
    }

    private static String sanitizeDisplayName(String value) {
        if (value == null) {
            return "";
        }
        String collapsed = value.replaceAll("[\\r\\n\\t]+", " ").trim();
        return collapsed.replaceAll(" {2,}", " ");
    }

    private static String text(Copy copy, String heading, String email, String formattedTime) {
        StringBuilder sb = new StringBuilder();
        sb.append("NexaChat\n\n")
                .append(heading).append('\n')
                .append(copy.intro()).append("\n\n")
                .append(copy.emailLabel()).append(": ").append(email).append('\n')
                .append(copy.methodLabel()).append(": ").append(copy.methodValue()).append('\n')
                .append(copy.createdLabel()).append(": ").append(formattedTime).append("\n\n")
                .append(copy.featuresHeading()).append('\n');
        for (FeatureItem item : copy.features()) {
            sb.append("- ").append(item.title()).append(": ").append(item.description()).append('\n');
        }
        sb.append('\n')
                .append(copy.ctaLabel()).append(": ").append(APP_URL).append("\n\n")
                .append(copy.securityTitle()).append(' ').append(copy.securityBody()).append("\n\n")
                .append("--\n")
                .append(copy.footerBrand()).append('\n')
                .append(copy.footerAuto());
        return sb.toString();
    }

    private static String html(Copy copy, String heading, String email, String formattedTime) {
        StringBuilder featureRows = new StringBuilder();
        for (int i = 0; i < copy.features().length; i++) {
            FeatureItem item = copy.features()[i];
            String bottomPad = i < copy.features().length - 1 ? "padding:0 0 14px;" : "padding:0;";
            featureRows.append("<tr>")
                    .append("<td valign=\"top\" width=\"24\" style=\"").append(bottomPad).append("padding-top:2px;\">")
                    .append("<div style=\"width:10px;height:10px;border-radius:5px;background:").append(PLUM).append(";font-size:0;line-height:0;\">&nbsp;</div>")
                    .append("</td>")
                    .append("<td valign=\"top\" style=\"").append(bottomPad).append("font-family:").append(FONT).append(";\">")
                    .append("<div style=\"font-size:14px;line-height:20px;font-weight:600;color:").append(INK).append(";\">")
                    .append(escape(item.title())).append("</div>")
                    .append("<div style=\"font-size:13px;line-height:19px;color:").append(MUTED).append(";margin-top:2px;\">")
                    .append(escape(item.description())).append("</div>")
                    .append("</td></tr>");
        }

        return "<!doctype html>"
                + "<html lang=\"" + copy.lang() + "\"><head>"
                + "<meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<meta name=\"color-scheme\" content=\"light\">"
                + "<meta name=\"supported-color-schemes\" content=\"light\">"
                + "<title>" + escape(copy.subject()) + "</title></head>"
                + "<body style=\"margin:0;padding:0;background:" + PAGE + ";\">"
                + "<div style=\"display:none;max-height:0;overflow:hidden;opacity:0;color:transparent;mso-hide:all;\">"
                + escape(copy.preheader()) + "</div>"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\""
                + " style=\"background:" + PAGE + ";\"><tr><td align=\"center\" style=\"padding:32px 16px;\">"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\""
                + " style=\"max-width:520px;\">"
                // Top brand bar + verified pill
                + "<tr><td style=\"padding:0 4px 16px;\">"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>"
                + "<td align=\"left\" style=\"font-family:" + FONT + ";font-size:21px;font-weight:700;letter-spacing:-0.3px;color:" + PLUM + ";\">NexaChat</td>"
                + "<td align=\"right\" style=\"font-family:" + FONT + ";\">"
                + "<span style=\"display:inline-block;padding:5px 11px;border-radius:999px;background:" + BADGE_BG + ";border:1px solid " + BORDER + ";font-size:11px;font-weight:600;color:" + PLUM_DARK + ";\">"
                + escape(copy.badge()) + "</span></td>"
                + "</tr></table></td></tr>"
                // Main card
                + "<tr><td style=\"background:#FFFFFF;border:1px solid " + BORDER + ";border-radius:24px;overflow:hidden;\">"
                // Subtle plum top accent bar
                + "<div style=\"height:4px;background:" + PLUM + ";font-size:0;line-height:0;\">&nbsp;</div>"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\">"
                + "<tr><td style=\"padding:30px 28px 28px;font-family:" + FONT + ";color:" + INK + ";\">"
                + "<h1 style=\"margin:0 0 12px;font-size:23px;line-height:30px;font-weight:700;letter-spacing:-0.3px;color:" + INK + ";\">"
                + escape(heading) + "</h1>"
                + "<p style=\"margin:0 0 22px;font-size:15px;line-height:23px;color:" + INK + ";\">"
                + escape(copy.intro()) + "</p>"
                // Account summary box
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\""
                + " style=\"background:" + SOFT_BOX + ";border:1px solid " + BORDER + ";border-radius:16px;margin:0 0 24px;\">"
                + "<tr><td style=\"padding:16px 18px;\">"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" style=\"font-family:" + FONT + ";font-size:13px;line-height:20px;\">"
                + "<tr><td style=\"color:" + MUTED + ";padding:0 12px 8px 0;white-space:nowrap;\">" + escape(copy.emailLabel()) + "</td>"
                + "<td align=\"right\" style=\"color:" + PLUM_DARK + ";font-weight:600;padding:0 0 8px;word-break:break-all;\">" + escape(email) + "</td></tr>"
                + "<tr><td style=\"color:" + MUTED + ";padding:0 12px 8px 0;white-space:nowrap;\">" + escape(copy.methodLabel()) + "</td>"
                + "<td align=\"right\" style=\"color:" + INK + ";font-weight:600;padding:0 0 8px;\">" + escape(copy.methodValue()) + "</td></tr>"
                + "<tr><td style=\"color:" + MUTED + ";padding:0 12px 0 0;white-space:nowrap;\">" + escape(copy.createdLabel()) + "</td>"
                + "<td align=\"right\" style=\"color:" + INK + ";padding:0;\">" + escape(formattedTime) + "</td></tr>"
                + "</table></td></tr></table>"
                // Feature highlights
                + "<div style=\"margin:0 0 12px;font-size:13px;font-weight:700;text-transform:uppercase;letter-spacing:0.6px;color:" + PLUM + ";\">"
                + escape(copy.featuresHeading()) + "</div>"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" style=\"margin:0 0 26px;\">"
                + featureRows
                + "</table>"
                // Bulletproof CTA button
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" style=\"margin:0 0 24px;\">"
                + "<tr><td align=\"center\">"
                + "<a href=\"" + APP_URL + "\" target=\"_blank\" rel=\"noopener noreferrer\""
                + " style=\"display:inline-block;padding:13px 32px;background:" + PLUM + ";border-radius:12px;"
                + "font-family:" + FONT + ";font-size:15px;font-weight:600;line-height:20px;color:#FFFFFF;text-decoration:none;\">"
                + escape(copy.ctaLabel()) + "</a>"
                + "</td></tr></table>"
                // Security notice
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\""
                + " style=\"border-top:1px solid " + BORDER + ";\">"
                + "<tr><td style=\"padding:18px 0 0;font-size:12px;line-height:19px;color:" + MUTED + ";\">"
                + "<strong style=\"color:" + INK + ";\">" + escape(copy.securityTitle()) + "</strong> "
                + escape(copy.securityBody())
                + "</td></tr></table>"
                + "</td></tr></table>"
                + "</td></tr>"
                // Footer
                + "<tr><td style=\"padding:18px 8px 0;font-family:" + FONT + ";font-size:12px;line-height:18px;color:" + MUTED + ";text-align:center;\">"
                + "<div style=\"font-weight:600;color:" + PLUM + ";margin-bottom:3px;\">" + escape(copy.footerBrand()) + "</div>"
                + "<div>" + escape(copy.footerAuto()) + "</div>"
                + "</td></tr>"
                + "</table></td></tr></table></body></html>";
    }

    private static String escape(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(value.length() + 8);
        for (int index = 0; index < value.length(); index++) {
            char c = value.charAt(index);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }
}
