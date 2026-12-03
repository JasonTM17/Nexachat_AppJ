package com.nexachat.call.ui;

import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Window;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

public class CallWindowCallbackTest {
    @Test public void interceptedKeyNeverReachesFocusedControl() {
        Window.Callback delegate = mock(Window.Callback.class);
        KeyEvent event = mock(KeyEvent.class);
        CallWindowCallback callback = new CallWindowCallback(delegate, key -> key == event);

        assertTrue(callback.dispatchKeyEvent(event));
        verifyNoInteractions(delegate);
    }

    @Test public void otherEventsFollowAndroidWindowDispatchUnchanged() {
        Window.Callback delegate = mock(Window.Callback.class);
        KeyEvent key = mock(KeyEvent.class);
        MotionEvent touch = mock(MotionEvent.class);
        CallWindowCallback callback = new CallWindowCallback(delegate, event -> false);
        when(delegate.dispatchKeyEvent(key)).thenReturn(false);
        when(delegate.dispatchKeyShortcutEvent(key)).thenReturn(true);
        when(delegate.dispatchTouchEvent(touch)).thenReturn(true);

        assertFalse(callback.dispatchKeyEvent(key));
        assertTrue(callback.dispatchKeyShortcutEvent(key));
        assertTrue(callback.dispatchTouchEvent(touch));
        verify(delegate).dispatchKeyEvent(key);
        verify(delegate).dispatchKeyShortcutEvent(key);
        verify(delegate).dispatchTouchEvent(touch);
    }
}
