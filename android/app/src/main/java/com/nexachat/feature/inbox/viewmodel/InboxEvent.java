package com.nexachat.feature.inbox.viewmodel;

/** One-shot inbox surface events; consumed once so rotation does not replay them. */
public sealed interface InboxEvent permits InboxErrorEvent, InboxPreferenceSuccess, InboxGroupRemovalEvent {
}
