package com.nexachat.core.network.dto;

import static org.junit.Assert.*;

import com.nexachat.feature.feed.dto.FeedAuthorProfileDto;
import com.squareup.moshi.Moshi;
import org.junit.Test;

public class ProfileCoverTest {
    private final Moshi moshi = new Moshi.Builder().build();
    private final String photo = "/api/v1/files/avatars/cover.jpg";
    private final String json = "{\"id\":\"owner\",\"displayName\":\"An\",\"bio\":\"Hello\",\"coverUrl\":\"" + photo + "\"}";

    @Test public void independentEditsKeepPublicFields() throws Exception {
        UserDto me = moshi.adapter(UserDto.class).fromJson(json);
        UserDto saved = me.withDisplayName("Binh").withAvatarUrl("/photo").withRecoveryEmail(null, false);
        assertEquals("Hello", saved.getBio());
        assertEquals(photo, saved.getCoverUrl());
        assertEquals(photo, saved.withBio("Changed").getCoverUrl());
        assertNotEquals(saved, saved.withBio("Changed"));
        UserDto removed = saved.withCoverUrl(null);
        assertNotEquals(saved, removed);
        assertNull(removed.getCoverUrl());
        assertEquals("Hello", removed.getBio());
        assertEquals(photo, me.getCoverUrl());
    }

    @Test public void missingAndPublicProfileCovers() throws Exception {
        assertNull(moshi.adapter(UserDto.class).fromJson("{}").getCoverUrl());
        var author = moshi.adapter(FeedAuthorProfileDto.class);
        assertNull(author.fromJson("{}").getCoverUrl());
        assertEquals(photo, author.fromJson(json).getCoverUrl());
    }
}
