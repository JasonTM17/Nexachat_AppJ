package com.nexachat.feature.chat.link;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.core.common.AppConfig;
import com.nexachat.core.network.api.LinkPreviewApi;
import com.nexachat.core.network.dto.LinkPreviewDto;
import com.nexachat.core.network.dto.LinkPreviewRequest;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.Optional;
import okhttp3.MediaType;
import okhttp3.ResponseBody;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import retrofit2.Call;
import retrofit2.Response;
public final class LinkPreviewRepositoryTest {

    @Before
    public void setUpSchedulers() {
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
    }

    @After
    public void tearDownSchedulers() {
        RxJavaPlugins.reset();
    }

    @Test
    public void extractFirstHttpUrlHandlesTrailingPunctuationAndRejectsUnsafeUrls() {
        assertEquals("https://nexachat.io.vn/docs",
                LinkPreviewRepository.extractFirstHttpUrl("Check this out: https://nexachat.io.vn/docs."));
        assertEquals("https://example.com/wiki/Foo_(bar)",
                LinkPreviewRepository.extractFirstHttpUrl("(see https://example.com/wiki/Foo_(bar)!)"));
        assertNull(LinkPreviewRepository.extractFirstHttpUrl("http://localhost:8080/secret"));
        assertNull(LinkPreviewRepository.extractFirstHttpUrl("https://user:pass@example.com/private"));
        assertNull(LinkPreviewRepository.extractFirstHttpUrl("ftp://example.com/file"));
        assertNull(LinkPreviewRepository.normalizeExternalHttpUrl("http://127.0.0.1/admin"));
        assertNull(LinkPreviewRepository.normalizeExternalHttpUrl("https://169.254.169.254/latest/meta-data/"));
        assertNull(LinkPreviewRepository.normalizeExternalHttpUrl("https://192.168.1.50/router"));
        assertNull(LinkPreviewRepository.normalizeExternalHttpUrl("https://[::1]/loopback"));
        assertNull(LinkPreviewRepository.normalizeExternalHttpUrl("https://service.internal/config"));
    }

    @Test
    public void fetchPreviewCachesSuccessfulLookupInMemory() {
        LinkPreviewApi api = mock(LinkPreviewApi.class);
        LinkPreviewDto dto = new LinkPreviewDto(
                "https://example.com/post",
                "Example Post",
                "Summary line",
                "Example",
                "https://example.com/og.png");
        @SuppressWarnings("unchecked")
        Call<LinkPreviewDto> call = mock(Call.class);
        try {
            when(call.execute()).thenReturn(Response.success(dto));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        when(api.preview(any(LinkPreviewRequest.class))).thenReturn(call);

        LinkPreviewRepository repository = new LinkPreviewRepository(api);
        Optional<LinkPreviewDto> first = repository.fetchPreview("https://example.com/post").blockingGet();
        Optional<LinkPreviewDto> second = repository.fetchPreview("https://example.com/post").blockingGet();

        assertTrue(first.isPresent());
        assertEquals("Example Post", first.get().title);
        assertEquals(first, second);
        verify(api, times(1)).preview(any(LinkPreviewRequest.class));
    }

    @Test
    public void fetchPreviewNegativeCachesDeterministic4xx() {
        LinkPreviewApi api = mock(LinkPreviewApi.class);
        Response<LinkPreviewDto> notFound = Response.error(
                404, ResponseBody.create("{}", MediaType.get("application/json")));
        @SuppressWarnings("unchecked")
        Call<LinkPreviewDto> call = mock(Call.class);
        try {
            when(call.execute()).thenReturn(notFound);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        when(api.preview(any(LinkPreviewRequest.class))).thenReturn(call);

        LinkPreviewRepository repository = new LinkPreviewRepository(api);
        Optional<LinkPreviewDto> first = repository.fetchPreview("https://example.com/missing").blockingGet();
        Optional<LinkPreviewDto> second = repository.fetchPreview("https://example.com/missing").blockingGet();

        assertFalse(first.isPresent());
        assertFalse(second.isPresent());
        verify(api, times(1)).preview(any(LinkPreviewRequest.class));
    }

    @Test
    public void trustedPreviewImageMustShareApiOrigin() {
        assertTrue(LinkPreviewRepository.isTrustedPreviewImageUrl(
                AppConfig.API_BASE_URL + "/api/v1/link-preview-images/abc"));
        assertFalse(LinkPreviewRepository.isTrustedPreviewImageUrl(
                "https://tracker.example/pixel.png"));
        assertFalse(LinkPreviewRepository.isTrustedPreviewImageUrl(
                "https://tracker.example:8443/pixel.png"));
        assertFalse(LinkPreviewRepository.isTrustedPreviewImageUrl(
                "https://user:pass@tracker.example/pixel.png"));
        assertFalse(LinkPreviewRepository.isTrustedPreviewImageUrl(
                "http://127.0.0.1/pixel.png"));
        assertFalse(LinkPreviewRepository.isTrustedPreviewImageUrl(
                "file:///sdcard/pixel.png"));
        assertFalse(LinkPreviewRepository.isTrustedPreviewImageUrl(null));
    }
}
