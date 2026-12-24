package com.nexachat.message.service;

import com.nexachat.bot.service.BotSourceAdmission;
import com.nexachat.message.dto.SendMessageRequest;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Outside-transaction dispatcher used by the REST and STOMP send transports.
 * It makes at most two total proxy attempts and owns no transaction of its own:
 *
 * <ol>
 *   <li>{@link MessageService#sendStrictAdmission} captures the bounded
 *       installed set in a fresh transaction; an installed-set mismatch
 *       throws {@link BotSourceAdmission.AdmissionSetChangedException} and
 *       rolls that transaction back completely.</li>
 *   <li>{@link MessageService#send} (the existing REQUIRED entry point) runs
 *       with a fresh capture and commits either the stable dispatch or a safe
 *       source plus deterministic SYSTEM fallback notice if the set changes
 *       again.</li>
 * </ol>
 *
 * <p>No self-proxy, ThreadLocal, REQUIRES_NEW or public privilege flag is
 * involved. Internal transactional callers (for example GroupService) keep
 * calling {@link MessageService#send} directly so outer rollback atomicity is
 * preserved.</p>
 */
@Component
public class MessageSendDispatcher {

    private final MessageService messageService;

    public MessageSendDispatcher(MessageService messageService) {
        this.messageService = messageService;
    }

    public MessageService.SendResult send(UUID senderId, UUID conversationId,
                                          SendMessageRequest request) {
        try {
            return messageService.sendStrictAdmission(senderId, conversationId, request);
        } catch (BotSourceAdmission.AdmissionSetChangedException changed) {
            // Exactly one fresh second attempt; MessageService.send never throws
            // AdmissionSetChangedException and performs the safe fallback itself.
            return messageService.send(senderId, conversationId, request);
        }
    }
}
