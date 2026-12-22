package com.nexachat.core.network.dto;

import androidx.annotation.Nullable;
import java.util.List;
import java.util.Objects;

/** Snapshot returned by {@code GET /api/v1/friends/overview}. */
public final class FriendOverviewDto {
    @Nullable private List<FriendPersonDto> suggestions;
    @Nullable private List<FriendPersonDto> incoming;
    @Nullable private List<FriendPersonDto> outgoing;
    @Nullable private List<FriendPersonDto> friends;

    public FriendOverviewDto() { }

    public FriendOverviewDto(
            @Nullable List<FriendPersonDto> suggestions,
            @Nullable List<FriendPersonDto> incoming,
            @Nullable List<FriendPersonDto> outgoing,
            @Nullable List<FriendPersonDto> friends) {
        this.suggestions = suggestions;
        this.incoming = incoming;
        this.outgoing = outgoing;
        this.friends = friends;
    }

    @Nullable public List<FriendPersonDto> getSuggestions() {
        return suggestions;
    }

    @Nullable public List<FriendPersonDto> getIncoming() {
        return incoming;
    }

    @Nullable public List<FriendPersonDto> getOutgoing() {
        return outgoing;
    }

    @Nullable public List<FriendPersonDto> getFriends() {
        return friends;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof FriendOverviewDto that)) {
            return false;
        }
        return Objects.equals(suggestions, that.suggestions)
                && Objects.equals(incoming, that.incoming)
                && Objects.equals(outgoing, that.outgoing)
                && Objects.equals(friends, that.friends);
    }

    @Override
    public int hashCode() {
        return Objects.hash(suggestions, incoming, outgoing, friends);
    }
}
