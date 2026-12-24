package com.nexachat.feature.feed;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import com.nexachat.core.ui.support.ReactionPicker;
import java.util.List;
import org.junit.Test;
import com.nexachat.feature.feed.adapter.PostAdapter;
import com.nexachat.feature.feed.adapter.PostMediaPagerAdapter;
import com.nexachat.feature.feed.repository.FeedRepository;
/** Media bind reuse decisions for feed cards and carousel pages. */
public final class PostMediaBindingTest {

    private static final FeedRepository.Image FIRST =
            new FeedRepository.Image("/feed/images/a", 1080, 1350, "image/jpeg");
    private static final FeedRepository.Image SECOND =
            new FeedRepository.Image("/feed/images/b", 1080, 1350, "image/jpeg");

    @Test
    public void samePostAndMediaUrlsReuseBoundMedia() {
        List<FeedRepository.Image> images = List.of(FIRST, SECOND);
        assertTrue(PostAdapter.sameMediaBinding(true, "post-1", images, "post-1", images));
        assertTrue(PostAdapter.sameMediaBinding(true, "post-1", images, "post-1",
                List.of(FIRST, SECOND)));
    }

    @Test
    public void changedPostUrlListOrUnboundHolderRebindsMedia() {
        List<FeedRepository.Image> images = List.of(FIRST, SECOND);
        assertFalse("a different post identity must rebind",
                PostAdapter.sameMediaBinding(true, "post-1", images, "post-2", images));
        assertFalse("a changed URL list must rebind",
                PostAdapter.sameMediaBinding(true, "post-1", images, "post-1", List.of(FIRST)));
        assertFalse("a recycled holder must rebind",
                PostAdapter.sameMediaBinding(false, "post-1", images, "post-1", images));
        assertFalse("an empty previous binding must not match a carousel",
                PostAdapter.sameMediaBinding(true, "post-1", List.of(), "post-1", images));
    }

    @Test
    public void carouselSubmissionIsNoOpOnlyForSameImagesPickerAndListener() {
        ReactionPicker picker = mock(ReactionPicker.class);
        ReactionPicker otherPicker = mock(ReactionPicker.class);
        PostMediaPagerAdapter.InteractionListener listener =
                mock(PostMediaPagerAdapter.InteractionListener.class);
        PostMediaPagerAdapter.InteractionListener otherListener =
                mock(PostMediaPagerAdapter.InteractionListener.class);
        List<FeedRepository.Image> images = List.of(FIRST, SECOND);

        assertTrue(PostMediaPagerAdapter.sameSubmission(
                images, picker, listener, List.of(FIRST, SECOND), picker, listener));
        assertFalse("new picker identity requires page rebind",
                PostMediaPagerAdapter.sameSubmission(images, picker, listener, images, otherPicker, listener));
        assertFalse("new interaction listener requires page rebind",
                PostMediaPagerAdapter.sameSubmission(images, picker, listener, images, picker, otherListener));
        assertFalse("changed images require page rebind",
                PostMediaPagerAdapter.sameSubmission(images, picker, listener, List.of(FIRST), picker, listener));
    }
}
