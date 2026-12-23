package com.nexachat.mail;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Subject, plain text, and responsive bilingual (VI + EN) HTML for important notices,
 * app updates, and security announcements using NexaChat's Plum visual system.
 * Uses pure HTML/CSS with zero external images so Gmail/Outlook render cleanly right away.
 */
public record AnnouncementMailContent(String subject, String text, String html) {

    private static final String DEFAULT_APP_URL = "https://nexachat.io.vn";

    private static final String PLUM = "#733D66";
    private static final String PLUM_DARK = "#592850";
    private static final String SECURITY_ACCENT = "#8C1D40";
    private static final String SECURITY_BG = "#FDF2F5";
    private static final String SECURITY_BORDER = "#F1CED8";
    private static final String PAGE = "#FFF7FC";
    private static final String SOFT_BOX = "#F8EAF5";
    private static final String BADGE_BG = "#F3E5F0";
    private static final String BORDER = "#EADCE7";
    private static final String INK = "#1D1B1E";
    private static final String MUTED = "#6B646A";
    private static final String FONT =
            "-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,'Helvetica Neue',Arial,sans-serif";

    private static final DateTimeFormatter UTC_TIME =
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm 'UTC'", Locale.ENGLISH).withZone(ZoneOffset.UTC);

    public static AnnouncementMailContent forAnnouncement(AnnouncementEmail email) {
        AnnouncementEmailCategory category = email.category() == null
                ? AnnouncementEmailCategory.IMPORTANT
                : email.category();
        String titleVi = sanitizeSingleLine(email.titleVi());
        String bodyVi = normalizeMultiline(email.bodyVi());
        String titleEn = sanitizeSingleLine(email.titleEn());
        String bodyEn = normalizeMultiline(email.bodyEn());
        String displayName = sanitizeSingleLine(email.displayName());
        String versionName = sanitizeSingleLine(email.appVersionName());
        String releaseNotes = normalizeMultiline(email.releaseNotes());
        String ctaUrl = safeHttpsUrl(email.downloadUrl());
        Instant publishedAt = email.publishedAt() == null ? Instant.now() : email.publishedAt();
        String formattedTime = UTC_TIME.format(publishedAt);

        String subject = buildSubject(category, titleVi, titleEn, versionName);
        boolean isUpdate = category == AnnouncementEmailCategory.APP_UPDATE;
        boolean hasUpdateCard = isUpdate && (!versionName.isEmpty() || !releaseNotes.isEmpty());
        boolean isSecurity = category == AnnouncementEmailCategory.SECURITY;

        String greeting = displayName.isEmpty()
                ? "Xin chào bạn / Hello,"
                : "Xin chào " + displayName + " / Hello " + displayName + ",";
        String ctaLabel = isUpdate && !ctaUrl.equals(DEFAULT_APP_URL)
                ? "Tải bản cập nhật / Download Update"
                : "Mở NexaChat / Open NexaChat";

        return new AnnouncementMailContent(
                subject,
                buildText(category, greeting, formattedTime, titleVi, bodyVi, titleEn, bodyEn,
                        versionName, releaseNotes, hasUpdateCard, isSecurity, ctaLabel, ctaUrl),
                buildHtml(category, subject, greeting, formattedTime, titleVi, bodyVi, titleEn, bodyEn,
                        versionName, releaseNotes, hasUpdateCard, isSecurity, ctaLabel, ctaUrl)
        );
    }

    private static String buildSubject(AnnouncementEmailCategory category,
                                       String titleVi,
                                       String titleEn,
                                       String versionName) {
        String headline = !titleVi.isEmpty() ? titleVi : titleEn;
        if (category == AnnouncementEmailCategory.APP_UPDATE && !versionName.isEmpty()
                && !headline.toLowerCase(Locale.ROOT).contains(versionName.toLowerCase(Locale.ROOT))) {
            return "[NexaChat] v" + versionName + " · " + headline;
        }
        return switch (category) {
            case SECURITY -> "[NexaChat · Bảo mật] " + headline;
            case APP_UPDATE -> "[NexaChat · Cập nhật] " + headline;
            case IMPORTANT -> "[NexaChat] " + headline;
        };
    }

    private static String buildText(AnnouncementEmailCategory category,
                                    String greeting,
                                    String formattedTime,
                                    String titleVi,
                                    String bodyVi,
                                    String titleEn,
                                    String bodyEn,
                                    String versionName,
                                    String releaseNotes,
                                    boolean hasUpdateCard,
                                    boolean isSecurity,
                                    String ctaLabel,
                                    String ctaUrl) {
        StringBuilder sb = new StringBuilder();
        sb.append("NexaChat · ").append(badgeLabel(category)).append('\n')
                .append(formattedTime).append("\n\n")
                .append(greeting).append("\n\n");
        if (!titleVi.isEmpty()) {
            sb.append(titleVi).append('\n');
        }
        if (!bodyVi.isEmpty()) {
            sb.append(bodyVi).append("\n\n");
        }
        if (hasUpdateCard) {
            sb.append("Chi tiết phiên bản / Release details:\n");
            if (!versionName.isEmpty()) {
                sb.append("Phiên bản / Version: ").append(versionName).append('\n');
            }
            if (!releaseNotes.isEmpty()) {
                sb.append(releaseNotes).append('\n');
            }
            sb.append('\n');
        }
        if (isSecurity) {
            sb.append("Lưu ý bảo mật / Security reminder: ")
                    .append("NexaChat không bao giờ yêu cầu mật khẩu hoặc mã OTP qua email. ")
                    .append("NexaChat will never ask for your password or OTP code by email.\n\n");
        }
        if (!titleEn.isEmpty() || !bodyEn.isEmpty()) {
            sb.append("---\nEnglish\n");
            if (!titleEn.isEmpty()) {
                sb.append(titleEn).append('\n');
            }
            if (!bodyEn.isEmpty()) {
                sb.append(bodyEn).append('\n');
            }
            sb.append('\n');
        }
        sb.append(ctaLabel).append(": ").append(ctaUrl).append("\n\n")
                .append("--\n")
                .append("NexaChat · Nhắn tin nhanh và an toàn / Fast, private messaging\n")
                .append("Email thông báo tự động, vui lòng không trả lời. / Automated notification, please do not reply.");
        return sb.toString();
    }

    private static String buildHtml(AnnouncementEmailCategory category,
                                    String subject,
                                    String greeting,
                                    String formattedTime,
                                    String titleVi,
                                    String bodyVi,
                                    String titleEn,
                                    String bodyEn,
                                    String versionName,
                                    String releaseNotes,
                                    boolean hasUpdateCard,
                                    boolean isSecurity,
                                    String ctaLabel,
                                    String ctaUrl) {
        String accent = isSecurity ? SECURITY_ACCENT : PLUM;
        String badgeBg = isSecurity ? SECURITY_BG : BADGE_BG;
        String badgeBorder = isSecurity ? SECURITY_BORDER : BORDER;
        String badgeColor = isSecurity ? SECURITY_ACCENT : PLUM_DARK;
        String badge = badgeLabel(category);
        String preheader = !titleVi.isEmpty() ? titleVi : titleEn;

        StringBuilder optionalCards = new StringBuilder();
        if (hasUpdateCard) {
            optionalCards.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"")
                    .append(" style=\"background:").append(SOFT_BOX).append(";border:1px solid ").append(BORDER)
                    .append(";border-radius:16px;margin:0 0 22px;\"><tr><td style=\"padding:16px 18px;font-family:")
                    .append(FONT).append(";\">")
                    .append("<div style=\"font-size:12px;font-weight:700;text-transform:uppercase;letter-spacing:0.6px;color:")
                    .append(PLUM).append(";margin-bottom:6px;\">Chi tiết phiên bản · Release Details</div>");
            if (!versionName.isEmpty()) {
                optionalCards.append("<div style=\"font-size:14px;font-weight:700;color:").append(PLUM_DARK)
                        .append(";margin-bottom:6px;\">Phiên bản / Version: ").append(escape(versionName)).append("</div>");
            }
            if (!releaseNotes.isEmpty()) {
                optionalCards.append("<div style=\"font-size:13px;line-height:20px;color:").append(INK).append(";\">")
                        .append(escapeMultiline(releaseNotes)).append("</div>");
            }
            optionalCards.append("</td></tr></table>");
        }
        if (isSecurity) {
            optionalCards.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"")
                    .append(" style=\"background:").append(SECURITY_BG).append(";border:1px solid ").append(SECURITY_BORDER)
                    .append(";border-radius:16px;margin:0 0 22px;\"><tr><td style=\"padding:14px 18px;font-family:")
                    .append(FONT).append(";font-size:13px;line-height:20px;color:").append(INK).append(";\">")
                    .append("<strong style=\"color:").append(SECURITY_ACCENT).append(";\">Lưu ý bảo mật / Security reminder:</strong> ")
                    .append("NexaChat không bao giờ yêu cầu mật khẩu hoặc mã OTP qua email. ")
                    .append("NexaChat will never ask for your password or OTP code by email.")
                    .append("</td></tr></table>");
        }

        StringBuilder englishBlock = new StringBuilder();
        if (!titleEn.isEmpty() || !bodyEn.isEmpty()) {
            englishBlock.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"")
                    .append(" style=\"border-top:1px solid ").append(BORDER).append(";margin:0 0 24px;\">")
                    .append("<tr><td style=\"padding:20px 0 0;font-family:").append(FONT).append(";\">")
                    .append("<div style=\"font-size:11px;font-weight:700;text-transform:uppercase;letter-spacing:0.8px;color:")
                    .append(accent).append(";margin-bottom:8px;\">English</div>");
            if (!titleEn.isEmpty()) {
                englishBlock.append("<h2 style=\"margin:0 0 8px;font-size:17px;line-height:24px;font-weight:700;color:")
                        .append(INK).append(";\">").append(escape(titleEn)).append("</h2>");
            }
            if (!bodyEn.isEmpty()) {
                englishBlock.append("<p style=\"margin:0;font-size:14px;line-height:22px;color:").append(MUTED).append(";\">")
                        .append(escapeMultiline(bodyEn)).append("</p>");
            }
            englishBlock.append("</td></tr></table>");
        }

        return "<!doctype html>"
                + "<html lang=\"vi\"><head>"
                + "<meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<meta name=\"color-scheme\" content=\"light\">"
                + "<meta name=\"supported-color-schemes\" content=\"light\">"
                + "<title>" + escape(subject) + "</title></head>"
                + "<body style=\"margin:0;padding:0;background:" + PAGE + ";\">"
                + "<div style=\"display:none;max-height:0;overflow:hidden;opacity:0;color:transparent;mso-hide:all;\">"
                + escape(preheader) + "</div>"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\""
                + " style=\"background:" + PAGE + ";\"><tr><td align=\"center\" style=\"padding:32px 16px;\">"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\""
                + " style=\"max-width:560px;\">"
                // Top brand bar + category badge
                + "<tr><td style=\"padding:0 4px 16px;\">"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>"
                + "<td align=\"left\" style=\"font-family:" + FONT + ";font-size:21px;font-weight:700;letter-spacing:-0.3px;color:" + PLUM + ";\">NexaChat</td>"
                + "<td align=\"right\" style=\"font-family:" + FONT + ";\">"
                + "<span style=\"display:inline-block;padding:5px 11px;border-radius:999px;background:" + badgeBg
                + ";border:1px solid " + badgeBorder + ";font-size:11px;font-weight:600;color:" + badgeColor + ";\">"
                + escape(badge) + "</span></td>"
                + "</tr></table></td></tr>"
                // Main card
                + "<tr><td style=\"background:#FFFFFF;border:1px solid " + BORDER + ";border-radius:24px;overflow:hidden;\">"
                + "<div style=\"height:4px;background:" + accent + ";font-size:0;line-height:0;\">&nbsp;</div>"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\">"
                + "<tr><td style=\"padding:30px 28px 28px;font-family:" + FONT + ";color:" + INK + ";\">"
                + "<div style=\"font-size:13px;line-height:19px;color:" + MUTED + ";margin:0 0 4px;\">" + escape(greeting) + "</div>"
                + "<div style=\"font-size:12px;line-height:18px;color:" + MUTED + ";margin:0 0 20px;\">" + escape(formattedTime) + "</div>"
                + (titleVi.isEmpty() ? ""
                : "<h1 style=\"margin:0 0 12px;font-size:22px;line-height:29px;font-weight:700;letter-spacing:-0.3px;color:" + INK + ";\">"
                + escape(titleVi) + "</h1>")
                + (bodyVi.isEmpty() ? ""
                : "<p style=\"margin:0 0 22px;font-size:15px;line-height:24px;color:" + INK + ";\">"
                + escapeMultiline(bodyVi) + "</p>")
                + optionalCards
                + englishBlock
                // Bulletproof CTA button
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" style=\"margin:0 0 8px;\">"
                + "<tr><td align=\"center\">"
                + "<a href=\"" + escape(ctaUrl) + "\" target=\"_blank\" rel=\"noopener noreferrer\""
                + " style=\"display:inline-block;padding:13px 32px;background:" + accent + ";border-radius:12px;"
                + "font-family:" + FONT + ";font-size:15px;font-weight:600;line-height:20px;color:#FFFFFF;text-decoration:none;\">"
                + escape(ctaLabel) + "</a>"
                + "</td></tr></table>"
                + "</td></tr></table>"
                + "</td></tr>"
                // Footer
                + "<tr><td style=\"padding:18px 8px 0;font-family:" + FONT + ";font-size:12px;line-height:18px;color:" + MUTED + ";text-align:center;\">"
                + "<div style=\"font-weight:600;color:" + PLUM + ";margin-bottom:3px;\">NexaChat · Nhắn tin nhanh và an toàn / Fast, private messaging</div>"
                + "<div>Email thông báo tự động, vui lòng không trả lời. / Automated notification, please do not reply.</div>"
                + "</td></tr>"
                + "</table></td></tr></table></body></html>";
    }

    private static String badgeLabel(AnnouncementEmailCategory category) {
        return switch (category) {
            case APP_UPDATE -> "Cập nhật ứng dụng · App Update";
            case SECURITY -> "Thông báo bảo mật · Security Alert";
            case IMPORTANT -> "Thông báo quan trọng · Important Notice";
        };
    }

    static String safeHttpsUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_APP_URL;
        }
        String trimmed = raw.trim();
        if (!trimmed.startsWith("https://")) {
            return DEFAULT_APP_URL;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (Character.isWhitespace(c) || c == '"' || c == '\'' || c == '<' || c == '>') {
                return DEFAULT_APP_URL;
            }
        }
        return trimmed;
    }

    private static String sanitizeSingleLine(String value) {
        if (value == null) {
            return "";
        }
        String collapsed = value.replaceAll("[\\r\\n\\t]+", " ").trim();
        return collapsed.replaceAll(" {2,}", " ");
    }

    private static String normalizeMultiline(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\r\n", "\n").replace('\r', '\n').trim();
    }

    private static String escapeMultiline(String value) {
        return escape(value).replace("\n", "<br>");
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
