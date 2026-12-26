package com.nexachat.mail.service;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import java.nio.charset.StandardCharsets;
import com.nexachat.mail.config.MailProperties;
import com.nexachat.mail.model.AnnouncementEmail;
import com.nexachat.mail.model.AnnouncementMailContent;
import com.nexachat.mail.model.OtpEmail;
import com.nexachat.mail.model.OtpMailContent;
import com.nexachat.mail.model.WelcomeEmail;
import com.nexachat.mail.model.WelcomeMailContent;
public final class SmtpMailSender implements MailSender {

    private final JavaMailSender javaMailSender;
    private final MailProperties properties;

    public SmtpMailSender(JavaMailSender javaMailSender, MailProperties properties) {
        this.javaMailSender = javaMailSender;
        this.properties = properties;
    }

    @Override
    public boolean isAvailable() {
        MailProperties.Smtp smtp = properties.smtp();
        return "smtp".equals(properties.provider())
                && smtp != null && smtp.from() != null && !smtp.from().isBlank()
                && smtp.username() != null && !smtp.username().isBlank()
                && smtp.password() != null && !smtp.password().isBlank();
    }

    @Override
    public void sendOtp(OtpEmail email) {
        if (!isAvailable()) {
            throw new IllegalStateException("SMTP mail is not configured");
        }
        OtpMailContent content = OtpMailContent.forCode(email.purpose(), email.code(), email.locale());
        sendMultipart(email.recipient(), content.subject(), content.text(), content.html(), null);
    }

    @Override
    public void sendWelcome(WelcomeEmail email) {
        if (!isAvailable()) {
            throw new IllegalStateException("SMTP mail is not configured");
        }
        WelcomeMailContent content = WelcomeMailContent.forGoogleSignUp(
                email.displayName(), email.recipient(), email.createdAt(), email.locale(),
                email.unsubscribeUrl());
        sendMultipart(email.recipient(), content.subject(), content.text(), content.html(),
                email.unsubscribeUrl());
    }

    @Override
    public void sendAnnouncement(AnnouncementEmail email) {
        if (!isAvailable()) {
            throw new IllegalStateException("SMTP mail is not configured");
        }
        AnnouncementMailContent content = AnnouncementMailContent.forAnnouncement(email);
        sendMultipart(email.recipient(), content.subject(), content.text(), content.html(),
                email.unsubscribeUrl());
    }

    private void sendMultipart(String recipient, String subject, String text, String html,
                               String unsubscribeUrl) {
        MimeMessage message = javaMailSender.createMimeMessage();
        try {
            MimeMessageHelper helper = new MimeMessageHelper(message, true, StandardCharsets.UTF_8.name());
            helper.setFrom(properties.smtp().from());
            helper.setTo(recipient);
            helper.setSubject(subject);
            helper.setText(text, html);
            message.setHeader("Auto-Submitted", "auto-generated");
            message.setHeader("X-Auto-Response-Suppress", "All");
            if (unsubscribeUrl != null && !unsubscribeUrl.isBlank()) {
                message.setHeader("List-Unsubscribe", "<" + unsubscribeUrl.trim() + ">");
                message.setHeader("List-Unsubscribe-Post", "List-Unsubscribe=One-Click");
            }
            javaMailSender.send(message);
        } catch (MessagingException | MailException ex) {
            throw new IllegalStateException("SMTP delivery failed", ex);
        }
    }
}
