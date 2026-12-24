package com.nexachat.data.repository;

import com.nexachat.core.network.client.ApiResult;
import com.nexachat.core.network.client.SessionBoundRequest;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.network.api.UserApi;
import com.nexachat.core.network.dto.PersonalWallpaperDto;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import javax.inject.Inject;
/** Bind reads, picker results and writes to the same login, including deferred Retrofit calls. */
public final class PersonalWallpaperRepository {
    private final UserApi api;
    private final TokenRefresher sessions;

    @Inject public PersonalWallpaperRepository(UserApi api, TokenRefresher sessions) {
        this.api = api;
        this.sessions = sessions;
    }

    public long epoch() { return sessions.sessionEpoch(); }
    public boolean current(long epoch) { return sessions.isSessionCurrent(epoch); }
    public Flowable<Long> changes() { return sessions.sessionEpochChanges(); }

    public Single<ApiResult<PersonalWallpaperDto>> request(long epoch, PersonalWallpaperDto choice) {
        return Single.<ApiResult<PersonalWallpaperDto>>defer(() -> {
            if (!current(epoch)) return Single.error(new IllegalStateException("Session changed"));
            var tag = new SessionBoundRequest(epoch);
            return ApiResult.safeApiCall(choice == null ? api.getWallpaper(tag) : api.setWallpaper(tag, choice));
        }).subscribeOn(Schedulers.io());
    }
}
