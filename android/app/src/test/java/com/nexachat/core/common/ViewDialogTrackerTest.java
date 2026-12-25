package com.nexachat.core.common;

import static org.junit.Assert.assertSame;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import androidx.appcompat.app.AlertDialog;
import org.junit.Test;
public final class ViewDialogTrackerTest {

    @Test
    public void dismissAllDismissesOnlyShowingDialogsAndClearsRegistry() {
        ViewDialogTracker tracker = new ViewDialogTracker();
        AlertDialog showing = mock(AlertDialog.class);
        AlertDialog hidden = mock(AlertDialog.class);
        when(showing.isShowing()).thenReturn(true);
        when(hidden.isShowing()).thenReturn(false);

        assertSame(showing, tracker.track(showing));
        tracker.track(hidden);

        tracker.dismissAll();
        verify(showing).dismiss();
        verify(hidden, never()).dismiss();

        // A second dismissAll after clear must not touch already-dismissed dialogs.
        tracker.dismissAll();
        verify(showing).dismiss();
    }

    @Test
    public void dismissAllSwallowsDetachedWindowExceptions() {
        ViewDialogTracker tracker = new ViewDialogTracker();
        AlertDialog detached = mock(AlertDialog.class);
        AlertDialog next = mock(AlertDialog.class);
        when(detached.isShowing()).thenReturn(true);
        when(next.isShowing()).thenReturn(true);
        doThrow(new IllegalArgumentException("View not attached to window manager"))
                .when(detached).dismiss();

        tracker.track(detached);
        tracker.track(next);
        tracker.dismissAll();

        verify(detached).dismiss();
        verify(next).dismiss();
    }

    @Test
    public void dismissAllDismissesPlatformAndAppCompatPopupsAndSwallowsErrors() {
        ViewDialogTracker tracker = new ViewDialogTracker();
        android.widget.PopupMenu platformPopup = mock(android.widget.PopupMenu.class);
        androidx.appcompat.widget.PopupMenu appCompatPopup =
                mock(androidx.appcompat.widget.PopupMenu.class);
        doThrow(new IllegalArgumentException("detached")).when(platformPopup).dismiss();

        assertSame(platformPopup, tracker.track(platformPopup));
        assertSame(appCompatPopup, tracker.track(appCompatPopup));

        tracker.dismissAll();
        verify(platformPopup).dismiss();
        verify(appCompatPopup).dismiss();

        tracker.dismissAll();
        verify(platformPopup).dismiss();
        verify(appCompatPopup).dismiss();
    }
}
