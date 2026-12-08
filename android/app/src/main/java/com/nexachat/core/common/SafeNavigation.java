package com.nexachat.core.common;

import android.os.Bundle;
import androidx.annotation.IdRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.navigation.NavController;
import androidx.navigation.NavDestination;
import androidx.navigation.NavOptions;
import androidx.navigation.fragment.NavHostFragment;

/**
 * Guards Navigation Component transitions against rapid double-taps, saved-state
 * timing windows, and duplicate destination pushes.
 */
public final class SafeNavigation {

    private SafeNavigation() {
    }

    public static boolean navigateIfAt(
            @NonNull Fragment fragment,
            @IdRes int expectedCurrentDestId,
            @IdRes int destOrActionId) {
        return navigateIfAt(fragment, expectedCurrentDestId, destOrActionId, null, null);
    }

    public static boolean navigateIfAt(
            @NonNull Fragment fragment,
            @IdRes int expectedCurrentDestId,
            @IdRes int destOrActionId,
            @Nullable Bundle args) {
        return navigateIfAt(fragment, expectedCurrentDestId, destOrActionId, args, null);
    }

    public static boolean navigateIfAt(
            @NonNull Fragment fragment,
            @IdRes int expectedCurrentDestId,
            @IdRes int destOrActionId,
            @Nullable Bundle args,
            @Nullable NavOptions options) {
        if (fragment.isAdded() && fragment.isStateSaved()) {
            return false;
        }
        try {
            NavController nav = NavHostFragment.findNavController(fragment);
            return navigateIfAt(nav, expectedCurrentDestId, destOrActionId, args, options);
        } catch (IllegalStateException ignored) {
            return false;
        }
    }

    public static boolean navigateIfAt(
            @Nullable NavController nav,
            @IdRes int expectedCurrentDestId,
            @IdRes int destOrActionId,
            @Nullable Bundle args,
            @Nullable NavOptions options) {
        if (nav == null) {
            return false;
        }
        NavDestination current = nav.getCurrentDestination();
        if (current == null || current.getId() != expectedCurrentDestId) {
            return false;
        }
        if (current.getAction(destOrActionId) == null
                && nav.getGraph().findNode(destOrActionId) == null) {
            return false;
        }
        try {
            nav.navigate(destOrActionId, args, options);
            return true;
        } catch (IllegalArgumentException | IllegalStateException ignored) {
            return false;
        }
    }
}
