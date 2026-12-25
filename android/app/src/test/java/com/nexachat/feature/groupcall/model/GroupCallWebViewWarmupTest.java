package com.nexachat.feature.groupcall.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import android.content.Context;
import android.webkit.WebSettings;
import android.webkit.WebView;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
/** JVM contract for the warmup WebView lifecycle, parking and lockdown. */
public final class GroupCallWebViewWarmupTest {

    @Test
    public void warmLocksDownAndParksWebViewWithoutDestroyingOrNavigating() {
        Context context = mock(Context.class);
        WebView webView = mock(WebView.class);
        WebSettings settings = mock(WebSettings.class);
        when(webView.getSettings()).thenReturn(settings);
        AtomicReference<Context> seen = new AtomicReference<>();

        GroupCallWebViewWarmup.warm(context, passed -> {
            seen.set(passed);
            return webView;
        });

        assertEquals("warmup must use the application context passed by the caller", context, seen.get());
        verify(webView).getSettings();
        verify(settings).setAllowFileAccess(false);
        verify(settings).setAllowContentAccess(false);
        verify(settings).setJavaScriptEnabled(false);
        verify(settings).setDomStorageEnabled(false);
        verify(settings).setDatabaseEnabled(false);
        verify(settings).setCacheMode(WebSettings.LOAD_NO_CACHE);
        verify(settings).setMediaPlaybackRequiresUserGesture(true);
        // OPS-01: destroying the last WebView runs Chromium's onLastWebViewDestroyed
        // unregisterNetworkCallback binder call on the main thread and can ANR.
        verify(webView, never()).destroy();
        assertSame("the warm view must stay parked for the process lifetime",
                webView, GroupCallWebViewWarmup.parkedViewForTests());
        verify(webView, never()).loadUrl(anyString());
        verify(webView, never()).loadUrl(anyString(), any());
        verify(webView, never()).loadData(anyString(), anyString(), anyString());
        verify(webView, never()).loadDataWithBaseURL(any(), anyString(), anyString(), anyString(), any());
        verify(webView, never()).addJavascriptInterface(any(), anyString());
        verify(webView, never()).setWebChromeClient(any());
        verify(webView, never()).setDownloadListener(any());
        verifyNoMoreInteractions(webView);
    }

    @Test
    public void warmParksWebViewEvenWhenSettingsFailWithoutDestroyingIt() {
        Context context = mock(Context.class);
        WebView webView = mock(WebView.class);
        when(webView.getSettings()).thenThrow(new RuntimeException("settings unavailable"));

        try {
            GroupCallWebViewWarmup.warm(context, passed -> webView);
            fail("settings failure should propagate to the best-effort caller");
        } catch (RuntimeException expected) {
            assertEquals("settings unavailable", expected.getMessage());
        }
        verify(webView, never()).destroy();
        assertSame(webView, GroupCallWebViewWarmup.parkedViewForTests());
    }

    @Test
    public void warmingAgainKeepsEveryWarmViewAliveSoTheLastOneIsNeverDestroyed() {
        Context context = mock(Context.class);
        WebView first = mock(WebView.class);
        WebView second = mock(WebView.class);
        WebSettings settings = mock(WebSettings.class);
        when(first.getSettings()).thenReturn(settings);
        when(second.getSettings()).thenReturn(settings);

        GroupCallWebViewWarmup.warm(context, passed -> first);
        GroupCallWebViewWarmup.warm(context, passed -> second);

        verify(first, never()).destroy();
        verify(second, never()).destroy();
        assertSame(second, GroupCallWebViewWarmup.parkedViewForTests());
    }

    @Test
    public void warmToleratesNullFactoryResultAndPropagatesFactoryFailure() {
        Context context = mock(Context.class);
        GroupCallWebViewWarmup.warm(context, passed -> null);

        try {
            GroupCallWebViewWarmup.warm(context, passed -> {
                throw new RuntimeException("no webview provider");
            });
            fail("factory failure should propagate to the best-effort caller");
        } catch (RuntimeException expected) {
            assertEquals("no webview provider", expected.getMessage());
        }
    }

    @Test
    public void warmDelayIsIdleGapNotColdStartBlock() {
        assertTrue("warmup must wait after first frame so cold start is not extended",
                GroupCallWebViewWarmup.IDLE_DELAY_MS >= 2_000L);
        assertFalse("warmup must not be an unbounded background task",
                GroupCallWebViewWarmup.IDLE_DELAY_MS > 5_000L);
    }
}
