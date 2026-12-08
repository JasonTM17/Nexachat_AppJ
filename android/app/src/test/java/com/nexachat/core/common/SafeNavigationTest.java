package com.nexachat.core.common;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import androidx.navigation.NavController;
import androidx.navigation.NavDestination;
import androidx.navigation.NavGraph;
import org.junit.Test;

/** Verifies AN-9 double-tap safe navigation guards. */
public final class SafeNavigationTest {

    @Test
    public void doubleTapAfterDestinationMovesIsSafeNoOp() {
        NavController nav = mock(NavController.class);
        NavDestination current = mock(NavDestination.class);
        NavDestination moved = mock(NavDestination.class);
        NavGraph graph = mock(NavGraph.class);
        when(nav.getGraph()).thenReturn(graph);
        when(graph.findNode(200)).thenReturn(moved);
        when(nav.getCurrentDestination()).thenReturn(current, moved);
        when(current.getId()).thenReturn(100);
        when(moved.getId()).thenReturn(200);

        assertTrue(SafeNavigation.navigateIfAt(nav, 100, 200, null, null));
        assertFalse(SafeNavigation.navigateIfAt(nav, 100, 200, null, null));
        verify(nav, times(1)).navigate(200, null, null);
    }

    @Test
    public void catchesIllegalArgumentOnRacingNavController() {
        NavController nav = mock(NavController.class);
        NavDestination current = mock(NavDestination.class);
        NavGraph graph = mock(NavGraph.class);
        when(nav.getGraph()).thenReturn(graph);
        when(graph.findNode(300)).thenReturn(mock(NavDestination.class));
        when(nav.getCurrentDestination()).thenReturn(current);
        when(current.getId()).thenReturn(100);
        doThrow(new IllegalArgumentException("already navigated")).when(nav).navigate(300, null, null);

        assertFalse(SafeNavigation.navigateIfAt(nav, 100, 300, null, null));
        verify(nav, never()).navigate(999, null, null);
    }
}
