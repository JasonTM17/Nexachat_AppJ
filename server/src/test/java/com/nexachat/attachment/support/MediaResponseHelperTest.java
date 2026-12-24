package com.nexachat.attachment.support;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
public class MediaResponseHelperTest {

    @Test
    public void strongEtagForStorageKeyIsDeterministicStrongAndMatchesConditionalRequests() {
        String key = "avatars/123e4567-e89b-12d3-a456-426614174000.png";

        String etag = MediaResponseHelper.strongEtagForStorageKey(key);

        assertThat(etag).isEqualTo("\"" + key + "\"").doesNotStartWith("W/");
        assertThat(MediaResponseHelper.strongEtagForStorageKey(key)).isEqualTo(etag);
        assertThat(MediaResponseHelper.ifNoneMatchMatches(etag, etag)).isTrue();
        assertThat(MediaResponseHelper.ifNoneMatchMatches("W/" + etag, etag)).isTrue();
        assertThat(MediaResponseHelper.ifNoneMatchMatches("\"other\", " + etag, etag)).isTrue();
        assertThat(MediaResponseHelper.ifNoneMatchMatches("\"other\"", etag)).isFalse();
        assertThat(MediaResponseHelper.ifNoneMatchMatches(null, etag)).isFalse();
        assertThat(MediaResponseHelper.ifNoneMatchMatches("*", etag)).isTrue();
    }

    @Test
    public void exactIfNoneMatchIgnoresWildcardButMatchesExplicitWeakStrongAndListTags() {
        String etag = MediaResponseHelper.strongEtagForStorageKey("avatars/x.png");

        assertThat(MediaResponseHelper.ifNoneMatchExactMatches("*", etag)).isFalse();
        assertThat(MediaResponseHelper.ifNoneMatchExactMatches("\"other\", *", etag)).isFalse();
        assertThat(MediaResponseHelper.ifNoneMatchExactMatches(etag, etag)).isTrue();
        assertThat(MediaResponseHelper.ifNoneMatchExactMatches("W/" + etag, etag)).isTrue();
        assertThat(MediaResponseHelper.ifNoneMatchExactMatches("\"other\", " + etag, etag)).isTrue();
        assertThat(MediaResponseHelper.ifNoneMatchExactMatches("\"other\", " + etag + ", *", etag)).isTrue();
        assertThat(MediaResponseHelper.ifNoneMatchExactMatches("\"other\"", etag)).isFalse();
        assertThat(MediaResponseHelper.ifNoneMatchExactMatches(null, etag)).isFalse();
        assertThat(MediaResponseHelper.ifNoneMatchExactMatches("  ", etag)).isFalse();
        assertThat(MediaResponseHelper.ifNoneMatchExactMatches(etag, null)).isFalse();
    }

    @Test
    public void strongEtagForStorageKeyRejectsMissingKey() {
        assertThatThrownBy(() -> MediaResponseHelper.strongEtagForStorageKey(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MediaResponseHelper.strongEtagForStorageKey("  "))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
