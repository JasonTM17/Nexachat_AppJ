package com.nexachat.feature.poll.adapter;

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import android.content.Context;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import com.nexachat.feature.poll.model.Poll;
import com.nexachat.feature.poll.model.PollOption;
import com.nexachat.feature.poll.model.PollStatus;
public final class PollAdapterTest {

    @Test
    public void unknownVoterIdsFallBackToLocalizedLabelInsteadOfRawUuid() {
        Context context = mock(Context.class);
        when(context.getString(org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn("Unknown voter");
        Poll poll = poll(false);
        PollOption option = new PollOption(
                "opt-1", 0, "Option 1", 2, List.of("u-known", "00000000-1111-2222-3333-444444444444"));

        String names = PollAdapter.PollViewHolder.voterNames(
                context, poll, option, Map.of("u-known", "Minh Anh"));

        assertEquals("Minh Anh, Unknown voter", names);
    }

    @Test
    public void anonymousPollsNeverRevealVoterNames() {
        Context context = mock(Context.class);
        Poll poll = poll(true);
        PollOption option = new PollOption("opt-1", 0, "Option 1", 1, List.of("u-1"));

        assertEquals("", PollAdapter.PollViewHolder.voterNames(
                context, poll, option, Map.of("u-1", "Minh Anh")));
    }

    private static Poll poll(boolean anonymous) {
        return new Poll(
                "poll-1", "conv-1", "creator", "Question?", false, anonymous,
                PollStatus.OPEN, null, null, null, Instant.parse("2026-12-22T00:00:00Z"),
                1L, 1, List.of(), List.of());
    }
}
