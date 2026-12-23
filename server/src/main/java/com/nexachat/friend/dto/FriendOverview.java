package com.nexachat.friend.dto;

import java.util.List;
import java.util.UUID;

/** Deliberately excludes phone, email, presence and the other user's private contact alias. */
public record FriendOverview(List<Person> suggestions, List<Person> incoming,
                             List<Person> outgoing, List<Person> friends) {
    public record Person(UUID userId, String displayName, String avatarUrl) { }
}
