/**
 * Push notifications: FCM receipt ({@code NexaFirebaseMessagingService},
 * {@code FcmMessageProcessor}), device-token registration and sync work, and message and
 * reminder alerts posted through WorkManager. Alerts fail closed unless the active
 * account, session and membership match ({@code NotificationAdmission}).
 * Message and social system alerts stay silent while any activity is visible.
 * A process started by FCM alone remains eligible for background alerts.
 */
package com.nexachat.notification;
