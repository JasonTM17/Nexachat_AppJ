package com.nexachat.poll.dto;

import java.util.UUID;

/**
 * Results projection. Public rows contain one voter each; anonymous rows
 * contain no user ID and represent either an option count or a poll-wide
 * distinct-voter count (null option ID).
 */
public interface PollVoteRow {
    UUID getPollId();
    UUID getOptionId();
    UUID getUserId();
    Long getVoteCount();
    Boolean getViewerSelected();
}
