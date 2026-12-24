package com.nexachat.auth.support;

import com.nexachat.config.support.ClientIpResolver;
import com.nexachat.user.event.UserAccountDeletedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import com.nexachat.auth.model.LoginIssued;
/** Synchronous listeners join the transaction that issues the session or deletes the account. */
@Component
public class LoginEventStore {
    public static final int RETENTION_DAYS = 30;

    private final JdbcTemplate jdbc;
    private final ClientIpResolver resolver;

    public LoginEventStore(JdbcTemplate jdbc, ClientIpResolver resolver) {
        this.jdbc = jdbc;
        this.resolver = resolver;
    }

    @EventListener
    public void record(LoginIssued event) {
        String ip = RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs
                ? resolver.loginClientIp(attrs.getRequest()) : null;
        jdbc.update("""
                INSERT INTO account_login_events(user_id, method, registration, ip)
                VALUES (?, ?, ?, ?::inet)
                """, event.userId(), event.method().name(), event.registration(), ip);
    }

    @EventListener
    public void erase(UserAccountDeletedEvent event) {
        jdbc.update("DELETE FROM account_login_events WHERE user_id = ?", event.userId());
    }

    @Scheduled(fixedDelay = 3600000, initialDelay = 60000)
    public void purgeExpired() {
        jdbc.update("DELETE FROM account_login_events WHERE occurred_at < now() - ? * interval '24 hours'",
                RETENTION_DAYS);
    }
}
