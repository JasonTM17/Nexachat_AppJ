package com.nexachat.mail;

public interface MailSender {

    boolean isAvailable();

    /** Delivers the message or throws; a thrown error makes the caller withdraw the code. */
    void sendOtp(OtpEmail email);

    /** Delivers a welcome email for a newly created account. */
    default void sendWelcome(WelcomeEmail email) {
        throw new UnsupportedOperationException("Welcome email delivery is not supported");
    }

    /** Delivers an important notice or app-update broadcast email. */
    default void sendAnnouncement(AnnouncementEmail email) {
        throw new UnsupportedOperationException("Announcement email delivery is not supported");
    }
}
