package com.nexachat.feature.auth.service;

import android.os.Bundle;
import androidx.annotation.Nullable;
import androidx.navigation.NavController;
import androidx.navigation.NavOptions;
import com.nexachat.R;
import com.nexachat.feature.feed.model.ShortVideoLinks;
import com.nexachat.feature.invite.model.InviteLinkParser;
import java.util.UUID;
/** Replaces the auth root so completed forms never remain as Back destinations. */
public final class AuthNav {
    public static final String ARG_RETURN_QR_USER_ID = "returnQrUserId";

    private AuthNav() {}

    @Nullable
    public static String validatedInviteToken(@Nullable String token) {
        return InviteLinkParser.shareUrl(token, null).isPresent() ? token : null;
    }

    @Nullable
    public static String validatedQrUserId(@Nullable String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;
        try {
            return UUID.fromString(trimmed).toString();
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    @Nullable
    public static String returnInviteToken(@Nullable Bundle arguments) {
        return validatedInviteToken(arguments == null
                ? null : arguments.getString("returnInviteToken"));
    }

    @Nullable
    public static String returnQrUserId(@Nullable Bundle arguments) {
        return validatedQrUserId(arguments == null
                ? null : arguments.getString(ARG_RETURN_QR_USER_ID));
    }

    @Nullable
    public static Bundle returnArgs(@Nullable Bundle from) {
        String token = returnInviteToken(from);
        String clip = ShortVideoLinks.normalizePostId(from == null
                ? null : from.getString(ShortVideoLinks.ARG_RETURN_POST_ID));
        String qrUserId = returnQrUserId(from);
        if (token == null && clip == null && qrUserId == null) return null;
        Bundle arguments = new Bundle();
        if (token != null) arguments.putString("returnInviteToken", token);
        if (clip != null) arguments.putString(ShortVideoLinks.ARG_RETURN_POST_ID, clip);
        if (qrUserId != null) arguments.putString(ARG_RETURN_QR_USER_ID, qrUserId);
        return arguments;
    }

    public static void openSignedIn(NavController controller, @Nullable Bundle from) {
        Bundle validated = returnArgs(from);
        String token = returnInviteToken(validated);
        if (token != null) {
            Bundle arguments = new Bundle();
            arguments.putString("token", token);
            controller.navigate(R.id.inviteJoinFragment, arguments, signedInOptions());
            return;
        }
        controller.navigate(R.id.inboxFragment, null, signedInOptions());
        if (validated != null) {
            String clip = validated.getString(ShortVideoLinks.ARG_RETURN_POST_ID);
            if (clip != null) {
                Bundle arguments = new Bundle();
                arguments.putString(ShortVideoLinks.ARG_POST_ID, clip);
                controller.navigate(R.id.shortVideoFragment, arguments);
                return;
            }
            String qrUserId = returnQrUserId(validated);
            if (qrUserId != null) {
                Bundle arguments = new Bundle();
                arguments.putString("qrUserId", qrUserId);
                controller.navigate(R.id.searchFragment, arguments);
            }
        }
    }

    public static NavOptions signedInOptions() {
        return new NavOptions.Builder().setPopUpTo(R.id.nav_main, true).build();
    }

    public static NavOptions authTabSwitchOptions() {
        return new NavOptions.Builder()
                .setPopUpTo(R.id.nav_main, true)
                .setLaunchSingleTop(true)
                .build();
    }
}
