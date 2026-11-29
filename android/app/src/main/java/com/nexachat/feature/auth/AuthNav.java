package com.nexachat.feature.auth;

import android.os.Bundle;
import androidx.annotation.Nullable;
import androidx.navigation.NavController;
import androidx.navigation.NavOptions;
import com.nexachat.R;
import com.nexachat.feature.feed.ShortVideoLinks;
import com.nexachat.feature.invite.InviteLinkParser;

/** Replaces the auth root so completed forms never remain as Back destinations. */
public final class AuthNav {
    private AuthNav() {}

    @Nullable
    static String validatedInviteToken(@Nullable String token) {
        return InviteLinkParser.shareUrl(token, null).isPresent() ? token : null;
    }

    @Nullable
    static String returnInviteToken(@Nullable Bundle arguments) {
        return validatedInviteToken(arguments == null
                ? null : arguments.getString("returnInviteToken"));
    }

    @Nullable
    static Bundle returnArgs(@Nullable Bundle from) {
        String token = returnInviteToken(from);
        String clip = ShortVideoLinks.normalizePostId(from == null
                ? null : from.getString(ShortVideoLinks.ARG_RETURN_POST_ID));
        if (token == null && clip == null) return null;
        Bundle arguments = new Bundle();
        if (token != null) arguments.putString("returnInviteToken", token);
        if (clip != null) arguments.putString(ShortVideoLinks.ARG_RETURN_POST_ID, clip);
        return arguments;
    }

    static void openSignedIn(NavController controller, @Nullable Bundle from) {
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
            Bundle arguments = new Bundle();
            arguments.putString(ShortVideoLinks.ARG_POST_ID,
                    validated.getString(ShortVideoLinks.ARG_RETURN_POST_ID));
            controller.navigate(R.id.shortVideoFragment, arguments);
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
