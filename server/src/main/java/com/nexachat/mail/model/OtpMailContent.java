package com.nexachat.mail.model;

import com.nexachat.recovery.model.OtpPurpose;
import java.util.Locale;
/**
 * Subject, plain text and HTML of a security-code message, written in one language.
 * The message carries the code and nothing else to act on: no links, no images.
 */
public record OtpMailContent(String subject, String text, String html) {

    public static final int EXPIRY_MINUTES = 10;

    private static final String PLUM = "#733D66";
    private static final String PLUM_DARK = "#592850";
    private static final String PAGE = "#FFF7FC";
    private static final String CODE_BOX = "#F8EAF5";
    private static final String BORDER = "#EADCE7";
    private static final String INK = "#1D1B1E";
    private static final String MUTED = "#6B646A";
    private static final String FONT =
            "-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,'Helvetica Neue',Arial,sans-serif";
    private static final String MONO = "'SF Mono',SFMono-Regular,Menlo,Consolas,'Liberation Mono',monospace";

    /** Wording for one purpose in one language. */
    private record Copy(String subject, String heading, String intro, String ignore) {
    }

    /** Wording shared by every purpose in one language. */
    private record Shared(String lang, String codeLabel, String expires, String neverShare,
                          String footer, String preheader) {
    }

    public static OtpMailContent forCode(OtpPurpose purpose, String code, Locale locale) {
        String lang = resolveLanguage(locale);
        Copy copy = switch (lang) {
            case "vi" -> vietnamese(purpose);
            case "ja" -> japanese(purpose);
            case "ko" -> korean(purpose);
            case "zh" -> chinese(purpose);
            case "es" -> spanish(purpose);
            default -> english(purpose);
        };
        Shared shared = switch (lang) {
            case "vi" -> VIETNAMESE;
            case "ja" -> JAPANESE;
            case "ko" -> KOREAN;
            case "zh" -> CHINESE;
            case "es" -> SPANISH;
            default -> ENGLISH;
        };
        String preheader = shared.preheader().formatted(code, EXPIRY_MINUTES);
        String expires = shared.expires().formatted(EXPIRY_MINUTES);
        return new OtpMailContent(copy.subject(),
                text(copy, shared, code, expires),
                html(copy, shared, code, expires, preheader));
    }

    private static String resolveLanguage(Locale locale) {
        if (locale == null) {
            return "en";
        }
        return switch (locale.getLanguage().toLowerCase(Locale.ROOT)) {
            case "vi" -> "vi";
            case "ja" -> "ja";
            case "ko" -> "ko";
            case "zh" -> "zh";
            case "es" -> "es";
            default -> "en";
        };
    }

    private static final Shared ENGLISH = new Shared("en", "Your code",
            "It expires in %d minutes.",
            "Never share this code. NexaChat will never ask you for it.",
            "This message was sent automatically, please do not reply.",
            "Your code is %s. It expires in %d minutes.");

    private static final Shared VIETNAMESE = new Shared("vi", "Mã của bạn",
            "Mã có hiệu lực trong %d phút.",
            "Không chia sẻ mã này với bất kỳ ai. NexaChat sẽ không bao giờ hỏi mã của bạn.",
            "Email này được gửi tự động, vui lòng không trả lời.",
            "Mã của bạn là %s. Mã có hiệu lực trong %d phút.");

    private static final Shared JAPANESE = new Shared("ja", "確認コード",
            "有効期限は %d 分です。",
            "このコードは誰にも共有しないでください。NexaChat からコードをお尋ねすることはありません。",
            "このメールは自動送信されています。返信しないでください。",
            "確認コードは %s です。有効期限は %d 分です。");

    private static final Shared KOREAN = new Shared("ko", "인증 코드",
            "%d분 후에 만료됩니다.",
            "이 코드는 절대 다른 사람과 공유하지 마세요. NexaChat은 코드를 요청하지 않습니다.",
            "이 메일은 자동으로 발송되었습니다. 회신하지 마세요.",
            "인증 코드는 %s이며 %d분 후에 만료됩니다.");

    private static final Shared CHINESE = new Shared("zh-CN", "您的验证码",
            "验证码将在 %d 分钟后过期。",
            "请勿向任何人透露此验证码。NexaChat 绝不会向您索要此验证码。",
            "此邮件为系统自动发送，请勿回复。",
            "您的验证码是 %s，将在 %d 分钟后过期。");

    private static final Shared SPANISH = new Shared("es", "Tu código",
            "Caduca en %d minutos.",
            "Nunca compartas este código. NexaChat nunca te lo pedirá.",
            "Este mensaje se envió automáticamente; no respondas.",
            "Tu código es %s. Caduca en %d minutos.");

    private static Copy english(OtpPurpose purpose) {
        return switch (purpose) {
            case REGISTER_EMAIL -> new Copy("Your NexaChat sign-up code",
                    "Confirm your email",
                    "Enter this code in NexaChat to finish creating your account.",
                    "If you did not try to create an account, you can ignore this email.");
            case VERIFY_EMAIL -> new Copy("Verify your NexaChat recovery email",
                    "Verify your recovery email",
                    "Enter this code in NexaChat to use this address as your recovery email.",
                    "If you did not ask for this, you can ignore this email.");
            case RESET_PASSWORD -> new Copy("Your NexaChat password reset code",
                    "Reset your password",
                    "Enter this code in NexaChat to choose a new password.",
                    "If you did not ask to reset your password, you can ignore this email. Your password stays the same.");
            case DELETE_ACCOUNT -> new Copy("Confirm deleting your NexaChat account",
                    "Confirm account deletion",
                    "Enter this code in NexaChat to permanently delete your account and its data.",
                    "If you did not ask to delete your account, do not share this code and change your password.");
        };
    }

    private static Copy vietnamese(OtpPurpose purpose) {
        return switch (purpose) {
            case REGISTER_EMAIL -> new Copy("Mã đăng ký NexaChat của bạn",
                    "Xác nhận email của bạn",
                    "Nhập mã này trong NexaChat để hoàn tất việc tạo tài khoản.",
                    "Nếu bạn không tạo tài khoản, hãy bỏ qua email này.");
            case VERIFY_EMAIL -> new Copy("Xác minh email khôi phục NexaChat",
                    "Xác minh email khôi phục",
                    "Nhập mã này trong NexaChat để dùng địa chỉ này làm email khôi phục.",
                    "Nếu bạn không yêu cầu, hãy bỏ qua email này.");
            case RESET_PASSWORD -> new Copy("Mã đặt lại mật khẩu NexaChat",
                    "Đặt lại mật khẩu",
                    "Nhập mã này trong NexaChat để chọn mật khẩu mới.",
                    "Nếu bạn không yêu cầu đặt lại mật khẩu, hãy bỏ qua email này. Mật khẩu của bạn vẫn giữ nguyên.");
            case DELETE_ACCOUNT -> new Copy("Xác nhận xóa tài khoản NexaChat",
                    "Xác nhận xóa tài khoản",
                    "Nhập mã này trong NexaChat để xóa vĩnh viễn tài khoản và dữ liệu của bạn.",
                    "Nếu bạn không yêu cầu xóa tài khoản, đừng chia sẻ mã này và hãy đổi mật khẩu.");
        };
    }

    private static Copy japanese(OtpPurpose purpose) {
        return switch (purpose) {
            case REGISTER_EMAIL -> new Copy("NexaChat 登録用確認コード",
                    "メールアドレスを確認",
                    "アカウント作成を完了するため、NexaChat にこのコードを入力してください。",
                    "アカウントを作成しようとしていない場合は、このメールを無視してください。");
            case VERIFY_EMAIL -> new Copy("NexaChat 復旧用メールアドレスの確認",
                    "復旧用メールアドレスを確認",
                    "このアドレスを復旧用メールアドレスとして登録するため、NexaChat にこのコードを入力してください。",
                    "心当たりがない場合は、このメールを無視してください。");
            case RESET_PASSWORD -> new Copy("NexaChat パスワード再設定コード",
                    "パスワードを再設定",
                    "新しいパスワードを設定するため、NexaChat にこのコードを入力してください。",
                    "パスワードの再設定をリクエストしていない場合は、このメールを無視してください。パスワードは変更されません。");
            case DELETE_ACCOUNT -> new Copy("NexaChat アカウント削除の確認",
                    "アカウント削除を確認",
                    "アカウントとデータを完全に削除するため、NexaChat にこのコードを入力してください。",
                    "アカウント削除をリクエストしていない場合は、このコードを共有せず、パスワードを変更してください。");
        };
    }

    private static Copy korean(OtpPurpose purpose) {
        return switch (purpose) {
            case REGISTER_EMAIL -> new Copy("NexaChat 가입 인증 코드",
                    "이메일 확인",
                    "계정 생성을 완료하려면 NexaChat에 이 코드를 입력하세요.",
                    "계정을 만들지 않으셨다면 이 메일을 무시하셔도 됩니다.");
            case VERIFY_EMAIL -> new Copy("NexaChat 복구 이메일 인증",
                    "복구 이메일 확인",
                    "이 주소를 복구 이메일로 사용하려면 NexaChat에 이 코드를 입력하세요.",
                    "요청하신 적이 없다면 이 메일을 무시하셔도 됩니다.");
            case RESET_PASSWORD -> new Copy("NexaChat 비밀번호 재설정 코드",
                    "비밀번호 재설정",
                    "새 비밀번호를 선택하려면 NexaChat에 이 코드를 입력하세요.",
                    "비밀번호 재설정을 요청하지 않으셨다면 이 메일을 무시하셔도 됩니다. 기존 비밀번호는 유지됩니다.");
            case DELETE_ACCOUNT -> new Copy("NexaChat 계정 삭제 확인",
                    "계정 삭제 확인",
                    "계정과 데이터를 영구적으로 삭제하려면 NexaChat에 이 코드를 입력하세요.",
                    "계정 삭제를 요청하지 않으셨다면 이 코드를 공유하지 말고 비밀번호를 변경하세요.");
        };
    }

    private static Copy chinese(OtpPurpose purpose) {
        return switch (purpose) {
            case REGISTER_EMAIL -> new Copy("您的 NexaChat 注册验证码",
                    "验证您的电子邮箱",
                    "请在 NexaChat 中输入此验证码以完成账号创建。",
                    "如果您未尝试创建账号，可以忽略此邮件。");
            case VERIFY_EMAIL -> new Copy("验证您的 NexaChat 恢复邮箱",
                    "验证恢复邮箱",
                    "请在 NexaChat 中输入此验证码以将此地址设为恢复邮箱。",
                    "如果这不是您的操作，可以忽略此邮件。");
            case RESET_PASSWORD -> new Copy("您的 NexaChat 密码重置验证码",
                    "重置密码",
                    "请在 NexaChat 中输入此验证码以设置新密码。",
                    "如果您未请求重置密码，可以忽略此邮件，您的密码将保持不变。");
            case DELETE_ACCOUNT -> new Copy("确认删除您的 NexaChat 账号",
                    "确认删除账号",
                    "请在 NexaChat 中输入此验证码以永久删除您的账号及数据。",
                    "如果您未请求删除账号，请勿分享此验证码并立即修改密码。");
        };
    }

    private static Copy spanish(OtpPurpose purpose) {
        return switch (purpose) {
            case REGISTER_EMAIL -> new Copy("Tu código de registro de NexaChat",
                    "Confirma tu correo",
                    "Introduce este código en NexaChat para terminar de crear tu cuenta.",
                    "Si no intentaste crear una cuenta, puedes ignorar este correo.");
            case VERIFY_EMAIL -> new Copy("Verifica tu correo de recuperación de NexaChat",
                    "Verifica tu correo de recuperación",
                    "Introduce este código en NexaChat para usar esta dirección como correo de recuperación.",
                    "Si no lo solicitaste, puedes ignorar este correo.");
            case RESET_PASSWORD -> new Copy("Tu código para restablecer la contraseña de NexaChat",
                    "Restablece tu contraseña",
                    "Introduce este código en NexaChat para elegir una nueva contraseña.",
                    "Si no solicitaste restablecer tu contraseña, ignora este correo. Tu contraseña seguirá igual.");
            case DELETE_ACCOUNT -> new Copy("Confirma la eliminación de tu cuenta de NexaChat",
                    "Confirma la eliminación de tu cuenta",
                    "Introduce este código en NexaChat para eliminar permanentemente tu cuenta y sus datos.",
                    "Si no solicitaste eliminar tu cuenta, no compartas este código y cambia tu contraseña.");
        };
    }

    private static String text(Copy copy, Shared shared, String code, String expires) {
        return "NexaChat\n\n"
                + copy.heading() + "\n"
                + copy.intro() + "\n\n"
                + shared.codeLabel() + ": " + code + "\n"
                + expires + "\n\n"
                + shared.neverShare() + "\n"
                + copy.ignore() + "\n\n"
                + "--\n" + shared.footer();
    }

    private static String html(Copy copy, Shared shared, String code, String expires, String preheader) {
        String safeCode = escape(code);
        return "<!doctype html>"
                + "<html lang=\"" + shared.lang() + "\"><head>"
                + "<meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<meta name=\"color-scheme\" content=\"light\">"
                + "<meta name=\"supported-color-schemes\" content=\"light\">"
                + "<title>" + escape(copy.subject()) + "</title></head>"
                + "<body style=\"margin:0;padding:0;background:" + PAGE + ";\">"
                + "<div style=\"display:none;max-height:0;overflow:hidden;opacity:0;color:transparent;"
                + "mso-hide:all;\">" + escape(preheader) + "</div>"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\""
                + " style=\"background:" + PAGE + ";\"><tr><td align=\"center\" style=\"padding:32px 16px;\">"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\""
                + " style=\"max-width:480px;\">"
                + "<tr><td style=\"padding:0 0 16px 8px;font-family:" + FONT + ";font-size:20px;font-weight:700;"
                + "color:" + PLUM + ";\">NexaChat</td></tr>"
                + "<tr><td style=\"background:#FFFFFF;border:1px solid " + BORDER + ";border-radius:24px;"
                + "padding:32px 28px;font-family:" + FONT + ";color:" + INK + ";\">"
                + "<h1 style=\"margin:0 0 12px;font-size:22px;line-height:28px;font-weight:600;color:" + INK + ";\">"
                + escape(copy.heading()) + "</h1>"
                + "<p style=\"margin:0;font-size:16px;line-height:24px;color:" + INK + ";\">"
                + escape(copy.intro()) + "</p>"
                + "<div style=\"margin:24px 0 8px;padding:18px 8px;background:" + CODE_BOX + ";border-radius:16px;"
                + "text-align:center;font-family:" + MONO + ";font-size:34px;line-height:40px;font-weight:700;"
                + "letter-spacing:8px;color:" + PLUM_DARK + ";\">" + safeCode + "</div>"
                + "<p style=\"margin:0 0 24px;text-align:center;font-size:14px;line-height:20px;color:" + MUTED + ";\">"
                + escape(expires) + "</p>"
                + "<p style=\"margin:0 0 8px;font-size:14px;line-height:20px;color:" + INK + ";\">"
                + escape(shared.neverShare()) + "</p>"
                + "<p style=\"margin:0;font-size:14px;line-height:20px;color:" + MUTED + ";\">"
                + escape(copy.ignore()) + "</p>"
                + "</td></tr>"
                + "<tr><td style=\"padding:16px 8px 0;font-family:" + FONT + ";font-size:12px;line-height:18px;"
                + "color:" + MUTED + ";text-align:center;\">" + escape(shared.footer()) + "</td></tr>"
                + "</table></td></tr></table></body></html>";
    }

    private static String escape(String value) {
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
