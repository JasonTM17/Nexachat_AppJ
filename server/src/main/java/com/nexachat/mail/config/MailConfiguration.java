package com.nexachat.mail.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.web.client.RestClient;
import com.nexachat.mail.service.DisabledMailSender;
import com.nexachat.mail.service.MailSender;
import com.nexachat.mail.service.ResendMailSender;
import com.nexachat.mail.service.SmtpMailSender;
@Configuration
@EnableConfigurationProperties(MailProperties.class)
public class MailConfiguration {

    @Bean
    @ConditionalOnProperty(prefix = "nexachat.mail", name = "provider", havingValue = "smtp")
    @ConditionalOnMissingBean(MailSender.class)
    public MailSender smtpMailSender(JavaMailSender sender, MailProperties properties) {
        return new SmtpMailSender(sender, properties);
    }

    @Bean
    @ConditionalOnProperty(prefix = "nexachat.mail", name = "provider", havingValue = "resend")
    @ConditionalOnMissingBean(MailSender.class)
    public MailSender resendMailSender(MailProperties properties) {
        MailProperties.Resend resend = properties.resend();
        return new ResendMailSender(ResendMailSender.createClient(),
                resend == null ? null : resend.apiKey(),
                properties.from());
    }

    @Bean
    @ConditionalOnProperty(prefix = "nexachat.mail", name = "provider", havingValue = "")
    @ConditionalOnMissingBean(MailSender.class)
    public MailSender disabledMailSender() {
        return new DisabledMailSender();
    }
}
