package com.nexachat.mail.controller;

import com.nexachat.mail.service.EmailUnsubscribeTokenService;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.user.service.UserSettingsService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import java.util.Optional;
import java.util.UUID;

/**
 * Public RFC 8058 one-click email unsubscribe endpoint.
 *
 * <p>{@code GET} never mutates state (safe for mail link prefetchers/scanners)
 * and renders a clean confirmation form; {@code POST} validates the signed
 * token from either the query string or form body and disables non-essential
 * email notifications idempotently. Security/OTP emails remain unaffected.</p>
 */
@RestController
@RequestMapping("/api/v1/mail/unsubscribe")
public class MailUnsubscribeController {

    private static final String SECURITY_NOTE_DEFAULT =
            "https://nexachat.io.vn";

    private final EmailUnsubscribeTokenService tokenService;
    private final UserRepository userRepository;

    public MailUnsubscribeController(EmailUnsubscribeTokenService tokenService,
                                     UserRepository userRepository) {
        this.tokenService = tokenService;
        this.userRepository = userRepository;
    }

    private record Copy(
            String lang,
            String confirmTitle,
            String confirmBody,
            String confirmButton,
            String doneTitle,
            String doneBody,
            String invalidTitle,
            String invalidBody,
            String openApp
    ) {
    }

    private static final Copy VI = new Copy(
            "vi",
            "Tắt thông báo qua email?",
            "Bạn sẽ ngừng nhận email cập nhật phiên bản và thông báo từ NexaChat. Mã bảo mật và xác thực đăng nhập vẫn luôn được gửi khi bạn yêu cầu.",
            "Xác nhận hủy đăng ký",
            "Đã tắt thông báo qua email",
            "Bạn sẽ không còn nhận email thông báo hoặc cập nhật từ NexaChat. Bạn có thể bật lại bất cứ lúc nào trong phần Cài đặt tài khoản.",
            "Liên kết không hợp lệ hoặc đã hết hạn",
            "Liên kết hủy đăng ký này không hợp lệ hoặc đã quá hạn. Bạn có thể tắt thông báo email trực tiếp trong Cài đặt trên ứng dụng hoặc web NexaChat.",
            "Mở NexaChat");

    private static final Copy EN = new Copy(
            "en",
            "Turn off email notifications?",
            "You will stop receiving NexaChat update and announcement emails. Security and sign-in verification codes are still sent whenever you request them.",
            "Confirm unsubscribe",
            "Email notifications turned off",
            "You will no longer receive update or announcement emails from NexaChat. You can turn them back on anytime in your account settings.",
            "Invalid or expired link",
            "This unsubscribe link is invalid or expired. You can turn off email notifications directly inside your NexaChat app or web settings.",
            "Open NexaChat");

    private static final Copy JA = new Copy(
            "ja",
            "メール通知をオフにしますか？",
            "NexaChat からのアップデートやお知らせメールの配信を停止します。セキュリティコードや認証コードはリクエスト時に引き続き送信されます。",
            "配信停止を確定",
            "メール通知をオフにしました",
            "NexaChat からのアップデートやお知らせメールは今後送信されません。アカウント設定からいつでも再度有効にできます。",
            "リンクが無効または期限切れです",
            "この配信停止リンクは無効または期限切れです。NexaChat のアプリまたは Web 設定から直接メール通知をオフにできます。",
            "NexaChat を開く");

    private static final Copy KO = new Copy(
            "ko",
            "이메일 알림을 끄시겠습니까?",
            "NexaChat의 업데이트 및 공지 이메일 수신을 중단합니다. 보안 및 로그인 인증 코드는 요청 시 계속 전송됩니다.",
            "수신 거부 확인",
            "이메일 알림이 꺼졌습니다",
            "앞으로 NexaChat의 업데이트 및 공지 이메일을 받지 않습니다. 계정 설정에서 언제든 다시 켤 수 있습니다.",
            "유효하지 않거나 만료된 링크",
            "이 수신 거부 링크는 유효하지 않거나 만료되었습니다. NexaChat 앱 또는 웹 설정에서 직접 이메일 알림을 끌 수 있습니다.",
            "NexaChat 열기");

    private static final Copy ZH = new Copy(
            "zh-CN",
            "关闭邮件通知？",
            "您将停止接收 NexaChat 的版本更新和公告邮件。当您请求登录或验证时，安全验证码仍会正常发送。",
            "确认退订",
            "已关闭邮件通知",
            "您将不再收到 NexaChat 的更新或公告邮件。您可以随时在账号设置中重新开启。",
            "链接无效或已过期",
            "此退订链接无效或已过期。您可以在 NexaChat 应用或网页版设置中直接关闭邮件通知。",
            "打开 NexaChat");

    private static final Copy ES = new Copy(
            "es",
            "¿Desactivar notificaciones por correo?",
            "Dejarás de recibir correos de actualizaciones y anuncios de NexaChat. Los códigos de seguridad e inicio de sesión seguirán enviándose cuando los solicites.",
            "Confirmar cancelación",
            "Notificaciones por correo desactivadas",
            "Ya no recibirás correos de actualizaciones ni anuncios de NexaChat. Puedes volver a activarlos en cualquier momento desde la configuración de tu cuenta.",
            "Enlace inválido o caducado",
            "Este enlace para cancelar la suscripción no es válido o ha caducado. Puedes desactivar los correos directamente en la configuración de la app o web de NexaChat.",
            "Abrir NexaChat");

    @GetMapping(produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> confirmPage(
            @RequestParam(name = "token", required = false) String token,
            @RequestParam(name = "lang", required = false) String lang) {
        Optional<UUID> userId = tokenService.verifyAndExtractUserId(token);
        if (userId.isEmpty()) {
            Copy copy = resolveCopy(lang);
            return htmlResponse(HttpStatus.BAD_REQUEST, renderPage(copy, copy.invalidTitle(), copy.invalidBody(), null));
        }
        String preferred = lang;
        if (preferred == null || preferred.isBlank()) {
            preferred = userRepository.findByIdAndDeletedAtIsNull(userId.get())
                    .map(User::getPreferredLanguage)
                    .orElse("en");
        }
        Copy copy = resolveCopy(preferred);
        String actionHtml = "<form method=\"post\" action=\"/api/v1/mail/unsubscribe\" style=\"margin:20px 0 0;\">"
                + "<input type=\"hidden\" name=\"token\" value=\"" + escape(token) + "\">"
                + "<button type=\"submit\" style=\"display:inline-block;padding:12px 26px;background:#733D66;"
                + "color:#FFFFFF;border:0;border-radius:12px;font-size:15px;font-weight:600;cursor:pointer;\">"
                + escape(copy.confirmButton()) + "</button></form>";
        return htmlResponse(HttpStatus.OK, renderPage(copy, copy.confirmTitle(), copy.confirmBody(), actionHtml));
    }

    @PostMapping(produces = MediaType.TEXT_HTML_VALUE)
    @Transactional
    public ResponseEntity<String> unsubscribe(
            @RequestParam(name = "token", required = false) String token,
            @RequestParam(name = "lang", required = false) String lang) {
        Optional<UUID> userId = tokenService.verifyAndExtractUserId(token);
        if (userId.isEmpty()) {
            Copy copy = resolveCopy(lang);
            return htmlResponse(HttpStatus.BAD_REQUEST, renderPage(copy, copy.invalidTitle(), copy.invalidBody(), null));
        }
        userRepository.disableEmailNotificationsById(userId.get());
        String preferred = lang;
        if (preferred == null || preferred.isBlank()) {
            preferred = userRepository.findByIdAndDeletedAtIsNull(userId.get())
                    .map(User::getPreferredLanguage)
                    .orElse("en");
        }
        Copy copy = resolveCopy(preferred);
        return htmlResponse(HttpStatus.OK, renderPage(copy, copy.doneTitle(), copy.doneBody(), null));
    }

    private static ResponseEntity<String> htmlResponse(HttpStatus status, String body) {
        return ResponseEntity.status(status)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("Referrer-Policy", "no-referrer")
                .contentType(MediaType.parseMediaType("text/html;charset=UTF-8"))
                .body(body);
    }

    private static Copy resolveCopy(String rawLang) {
        String normalized = UserSettingsService.normalizePreferredLanguage(rawLang);
        if (normalized == null) {
            return EN;
        }
        return switch (normalized) {
            case "vi" -> VI;
            case "ja" -> JA;
            case "ko" -> KO;
            case "zh" -> ZH;
            case "es" -> ES;
            default -> EN;
        };
    }

    private static String renderPage(Copy copy, String heading, String message, String extraHtml) {
        return "<!doctype html><html lang=\"" + copy.lang() + "\"><head>"
                + "<meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<meta name=\"referrer\" content=\"no-referrer\">"
                + "<title>" + escape(heading) + " · NexaChat</title></head>"
                + "<body style=\"margin:0;padding:32px 16px;background:#FFF7FC;"
                + "font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Arial,sans-serif;color:#1D1B1E;\">"
                + "<main style=\"max-width:480px;margin:40px auto;background:#FFFFFF;border:1px solid #EADCE7;"
                + "border-radius:20px;overflow:hidden;\">"
                + "<div style=\"height:4px;background:#733D66;\"></div>"
                + "<div style=\"padding:28px 26px;\">"
                + "<div style=\"font-size:19px;font-weight:700;color:#733D66;margin-bottom:16px;\">NexaChat</div>"
                + "<h1 style=\"margin:0 0 12px;font-size:22px;line-height:29px;\">" + escape(heading) + "</h1>"
                + "<p style=\"margin:0;font-size:15px;line-height:23px;color:#4B444A;\">" + escape(message) + "</p>"
                + (extraHtml == null ? "" : extraHtml)
                + "<div style=\"margin-top:22px;padding-top:16px;border-top:1px solid #EADCE7;\">"
                + "<a href=\"" + SECURITY_NOTE_DEFAULT + "\" style=\"color:#733D66;font-weight:600;text-decoration:none;\">"
                + escape(copy.openApp()) + "</a></div>"
                + "</div></main></body></html>";
    }

    private static String escape(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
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
