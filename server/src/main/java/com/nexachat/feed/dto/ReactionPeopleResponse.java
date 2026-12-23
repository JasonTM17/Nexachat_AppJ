package com.nexachat.feed.dto;

import java.util.List;
import java.util.UUID;

/** Visible public profiles for one emoji. The cursor is the last visible user id. */
public record ReactionPeopleResponse(List<AuthorResponse> items, UUID nextCursor) {}
