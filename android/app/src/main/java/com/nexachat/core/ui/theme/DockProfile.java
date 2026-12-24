package com.nexachat.core.ui.theme;

import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import androidx.annotation.Nullable;
import androidx.lifecycle.ViewModelProvider;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.nexachat.R;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.network.dto.UserDto;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.core.ui.components.AvatarView;
import com.nexachat.data.support.TimeAndJwt;
import com.nexachat.feature.profile.viewmodel.ProfileViewModel;
import com.squareup.moshi.Moshi;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.Optional;
import javax.inject.Inject;
import com.nexachat.core.ui.activity.NexaHostActivity;
/** Activity-owned decoration. The Material item keeps its own click, focus and accessible title. */
public final class DockProfile {
    private final TokenRefresher sessions;
    private final TokenStore tokens;
    private final Moshi moshi;
    private AvatarView avatar;
    @Nullable private String owner;
    @Nullable private UserDto profile;

    @Inject public DockProfile(TokenRefresher sessions, TokenStore tokens, Moshi moshi) {
        this.sessions = sessions;
        this.tokens = tokens;
        this.moshi = moshi;
    }

    public void attach(NexaHostActivity host, BottomNavigationView nav, CompositeDisposable lifetime) {
        if (avatar != null || !(nav.findViewById(R.id.profileFragment) instanceof FrameLayout item)) return;
        avatar = new AvatarView(host);
        avatar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        avatar.setVisibility(View.GONE);
        int size = nav.getResources().getDimensionPixelSize(R.dimen.dock_avatar);
        item.addView(avatar, new FrameLayout.LayoutParams(size, size, Gravity.CENTER));

        // Never use cached profile data before resolving the active session's identity.
        lifetime.add(sessions.sessionSignals()
                .map(signal -> signal instanceof TokenRefresher.SessionSignal.AdmissionChanged change
                        && !change.admitted() ? -1L : signal.epoch())
                .distinctUntilChanged()
                .observeOn(AndroidSchedulers.mainThread())
                .switchMapMaybe(epoch -> {
                    owner = null;
                    render();
                    if (epoch < 0) return io.reactivex.rxjava3.core.Maybe.<String>empty();
                    return tokens.readTokensForSession(epoch)
                            .map(pair -> Optional.ofNullable(TimeAndJwt.userIdFromJwt(pair.getAccessToken(), moshi)))
                            .filter(Optional::isPresent)
                            .map(Optional::get)
                            .onErrorComplete()
                            .subscribeOn(Schedulers.io())
                            .observeOn(AndroidSchedulers.mainThread())
                            .filter(ignored -> sessions.isSessionCurrent(epoch));
                })
                .subscribe(id -> {
                    owner = id;
                    render();
                }, ignored -> {
                    owner = null;
                    render();
                }));
        new ViewModelProvider(host).get(ProfileViewModel.class).getUiState().observe(host, state -> {
            profile = state.getUser();
            render();
        });
    }

    private void render() {
        bind(avatar, owner, profile);
    }

    public static void bind(AvatarView avatar, @Nullable String owner, @Nullable UserDto profile) {
        boolean visible = owner != null && !owner.isBlank() && profile != null && owner.equals(profile.getId());
        avatar.setVisibility(visible ? View.VISIBLE : View.GONE);
        avatar.setName(visible ? profile.getDisplayName() : "");
        avatar.setAvatarUrl(visible ? profile.getAvatarUrl() : null);
    }
}
