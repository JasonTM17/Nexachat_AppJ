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
    private static final DateTimeFormatter ISO_UTC_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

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

    private static final Copy JAPANESE = new Copy(
            "ja",
            "NexaChat へようこそ",
            "Google アカウントで NexaChat アカウントが作成されました。",
            "Google OAuth · 認証済み",
            "%s さん、NexaChat へようこそ！",
            "NexaChat へようこそ！",
            "Google でログインにより、NexaChat アカウントの作成と認証が完了しました。モバイル、Web、デスクトップですぐにチャットを始められます。",
            "アカウントのメール",
            "ログイン方法",
            "Google OAuth（認証済み）",
            "作成日時",
            "すぐに使える主な機能",
            new FeatureItem[] {
                    new FeatureItem(
                            "1対1・グループチャット",
                            "プライベートな会話やグループ作成、写真・動画・ファイルの共有がすべての端末で同期されます。"),
                    new FeatureItem(
                            "音声通話・ビデオ通話",
                            "WebRTC によるクリアな通話に加え、位置情報共有やチャット内アンケートも利用できます。"),
                    new FeatureItem(
                            "AI 要約とアカウント保護",
                            "スマートな会話要約、多言語サポート、プロフィールからの細かなプライバシー設定に対応しています。")
            },
            "NexaChat を開く",
            "ご自身での操作ではありませんか？",
            "Google でこの NexaChat アカウントを作成していない場合は、Google アカウントのサードパーティアプリのアクセスを確認し、NexaChat の設定からアカウントを削除してください。",
            "NexaChat · 高速で安全なメッセージング",
            "このメールは自動送信されています。返信しないでください。"
    );

    private static final Copy KOREAN = new Copy(
            "ko",
            "NexaChat에 오신 것을 환영합니다",
            "Google 계정으로 NexaChat 계정이 생성되었습니다.",
            "Google OAuth · 인증됨",
            "%s님, NexaChat에 오신 것을 환영합니다!",
            "NexaChat에 오신 것을 환영합니다!",
            "Google 로그인으로 NexaChat 계정 생성 및 인증이 완료되었습니다. 모바일, 웹, 데스크톱에서 바로 대화를 시작할 수 있습니다.",
            "계정 이메일",
            "로그인 방법",
            "Google OAuth (인증됨)",
            "생성 일시",
            "바로 사용할 수 있는 기능",
            new FeatureItem[] {
                    new FeatureItem(
                            "1:1 및 그룹 메시지",
                            "모든 기기에서 동기화되는 개인 대화, 그룹 채팅, 사진·동영상·파일 공유를 지원합니다."),
                    new FeatureItem(
                            "음성 및 영상 통화",
                            "WebRTC 기반의 선명한 통화와 함께 실시간 위치 공유, 채팅 투표 기능을 이용할 수 있습니다."),
                    new FeatureItem(
                            "AI 요약 및 계정 보안",
                            "스마트 대화 요약, 다국어 지원, 프로필의 개인정보 보호 설정을 제공합니다.")
            },
            "NexaChat 열기",
            "본인이 만든 계정이 아닌가요?",
            "Google로 이 NexaChat 계정을 만들지 않으셨다면 Google 계정의 서드파티 앱 액세스 권한을 확인하고 NexaChat 설정에서 계정을 삭제하세요.",
            "NexaChat · 빠르고 안전한 메시징",
            "이 메일은 자동으로 발송되었습니다. 회신하지 마세요."
    );

    private static final Copy CHINESE = new Copy(
            "zh-CN",
            "欢迎使用 NexaChat",
            "您的 NexaChat 账号已通过 Google 创建成功。",
            "Google OAuth · 已验证",
            "欢迎您，%s！",
            "欢迎使用 NexaChat！",
            "您的 NexaChat 账号已通过 Google 登录自动创建并完成验证。您现在可以在手机、网页和桌面端开始聊天。",
            "账号邮箱",
            "登录方式",
            "Google OAuth（已验证）",
            "创建时间",
            "立即体验主要功能",
            new FeatureItem[] {
                    new FeatureItem(
                            "即时私聊与群聊",
                            "在所有设备上同步私密聊天、创建群组并分享照片、视频和文件。"),
                    new FeatureItem(
                            "语音与视频通话",
                            "通过 WebRTC 进行清晰通话，并支持位置共享与群内投票。"),
                    new FeatureItem(
                            "AI 摘要与账号安全",
                            "支持智能对话摘要、多语言界面以及完善的个人隐私控制。")
            },
            "打开 NexaChat",
            "不是您本人操作？",
            "如果您未使用 Google 创建此 NexaChat 账号，请在 Google 账号设置中检查第三方应用权限，并在 NexaChat 设置中删除该账号。",
            "NexaChat · 快速、安全的即时通讯",
            "此邮件为系统自动发送，请勿回复。"
    );

    private static final Copy SPANISH = new Copy(
            "es",
            "Te damos la bienvenida a NexaChat",
            "Tu cuenta de NexaChat se ha creado con Google.",
            "Google OAuth · Verificado",
            "¡Te damos la bienvenida a NexaChat, %s!",
            "¡Te damos la bienvenida a NexaChat!",
            "Tu cuenta de NexaChat se ha creado y verificado con Iniciar sesión con Google. Ya puedes chatear en móvil, web y escritorio.",
            "Correo de la cuenta",
            "Método de acceso",
            "Google OAuth (Verificado)",
            "Creada",
            "Lo que puedes hacer desde ahora",
            new FeatureItem[] {
                    new FeatureItem(
                            "Mensajería 1:1 y en grupo",
                            "Chatea en privado, crea grupos y comparte fotos, vídeos y archivos sincronizados en todos tus dispositivos."),
                    new FeatureItem(
                            "Llamadas de voz y vídeo",
                            "Conéctate con claridad mediante WebRTC, comparte ubicación y crea encuestas en el chat."),
                    new FeatureItem(
                            "Resúmenes con IA y seguridad",
                            "Ponte al día con resúmenes inteligentes, soporte multilingüe y controles de privacidad en tu perfil.")
            },
            "Abrir NexaChat",
            "¿No creaste esta cuenta?",
            "Si no te registraste en NexaChat con Google, revisa el acceso de aplicaciones de terceros en tu Cuenta de Google y elimina la cuenta en la configuración de NexaChat.",
            "NexaChat · Mensajería rápida y privada",
            "Este mensaje se envió automáticamente; no respondas."
    );

    public static WelcomeMailContent forGoogleSignUp(
            String displayName,
            String email,
            Instant createdAt,
            Locale locale
    ) {
        return forGoogleSignUp(displayName, email, createdAt, locale, null);
    }

    public static WelcomeMailContent forGoogleSignUp(
            String displayName,
            String email,
            Instant createdAt,
            Locale locale,
            String unsubscribeUrl
    ) {
        String lang = locale == null ? "en" : locale.getLanguage().toLowerCase(Locale.ROOT);
        Copy copy = switch (lang) {
            case "vi" -> VIETNAMESE;
            case "ja" -> JAPANESE;
            case "ko" -> KOREAN;
            case "zh" -> CHINESE;
            case "es" -> SPANISH;
            default -> ENGLISH;
        };
        DateTimeFormatter formatter = switch (lang) {
            case "vi" -> VI_TIME;
            case "ja", "ko", "zh" -> ISO_UTC_TIME;
            default -> EN_TIME;
        };
        String cleanName = sanitizeDisplayName(displayName);
        String cleanEmail = email == null ? "" : email.trim();
        Instant timestamp = createdAt == null ? Instant.now() : createdAt;
        String formattedTime = formatter.format(timestamp);
        String heading = cleanName.isEmpty()
                ? copy.headingGeneric()
                : copy.headingNamed().formatted(cleanName);
        String safeUnsub = safeUnsubscribeUrl(unsubscribeUrl);

        return new WelcomeMailContent(
                copy.subject(),
                text(copy, heading, cleanEmail, formattedTime, safeUnsub),
                html(copy, heading, cleanEmail, formattedTime, safeUnsub)
        );
    }

    private static String sanitizeDisplayName(String value) {
        if (value == null) {
            return "";
        }
        String collapsed = value.replaceAll("[\\r\\n\\t]+", " ").trim();
        return collapsed.replaceAll(" {2,}", " ");
    }

    private static String text(Copy copy, String heading, String email, String formattedTime, String unsubscribeUrl) {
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
        if (unsubscribeUrl != null) {
            sb.append('\n').append(unsubscribeLabel(copy.lang())).append(": ").append(unsubscribeUrl);
        }
        return sb.toString();
    }

    private static String html(Copy copy, String heading, String email, String formattedTime, String unsubscribeUrl) {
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
                + (unsubscribeUrl == null ? ""
                : "<div style=\"margin-top:8px;\"><a href=\"" + escape(unsubscribeUrl)
                + "\" target=\"_blank\" rel=\"noopener noreferrer\" style=\"color:" + PLUM
                + ";text-decoration:underline;\">" + escape(unsubscribeLabel(copy.lang())) + "</a></div>")
                + "</td></tr>"
                + "</table></td></tr></table></body></html>";
    }

    private static String unsubscribeLabel(String lang) {
        return switch (lang) {
            case "vi" -> "Hủy nhận thông báo qua email";
            case "ja" -> "メール通知をオフにする";
            case "ko" -> "이메일 알림 끄기";
            case "zh-CN" -> "关闭邮件通知";
            case "es" -> "Desactivar notificaciones por correo";
            default -> "Unsubscribe from email notifications";
        };
    }

    private static String safeUnsubscribeUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (!trimmed.startsWith("https://") && !trimmed.startsWith("http://localhost")) {
            return null;
        }
        return trimmed;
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
