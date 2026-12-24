package com.nexachat.admin.event;

import java.util.UUID;
/**
 * Domain event published when an administrator suspends a user account, used to
 * terminate ephemeral real-time sessions (active calls, live location sharing)
 * after the suspension transaction commits.
 */
public record UserAccountSuspendedEvent(UUID userId) {
}
