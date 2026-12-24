package com.nexachat.attachment.model;

import com.nexachat.common.error.ApiException;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
public class PersonalWallpaperTest {
    @Test
    public void rejectAmbiguousUnknownAndOversizedPayloads() {
        for (var input : new PersonalWallpaper[]{
                new PersonalWallpaper(null, "ocean", new byte[]{1}),
                new PersonalWallpaper(null, "url", null),
                new PersonalWallpaper(null, null, new byte[16]),
                new PersonalWallpaper(null, null, new byte[524289])}) {
            assertThatThrownBy(input::normalized).isInstanceOf(ApiException.class);
        }
    }

    @Test
    public void removeDoesNotRetainDataAndEveryReplacementGetsANewRevision() {
        var first = new PersonalWallpaper(null, "ocean", null).normalized();
        assertThat(first.revision()).isNotNull().isNotEqualTo(first.normalized().revision());
        var removed = new PersonalWallpaper(first.revision(), null, null).normalized();
        assertThat(removed.revision()).isNotNull().isNotEqualTo(first.revision());
        assertThat(removed.photo()).isNull();
        assertThat(removed.preset()).isNull();
    }
}
