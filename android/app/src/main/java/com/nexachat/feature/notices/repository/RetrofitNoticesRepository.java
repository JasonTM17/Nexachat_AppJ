package com.nexachat.feature.notices.repository;

import com.nexachat.core.network.client.ApiResult;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Single;
import java.util.List;
import javax.inject.Inject;
import javax.inject.Singleton;
import com.nexachat.feature.notices.api.NoticesApi;
import com.nexachat.feature.notices.dto.NoticeDto;
import com.nexachat.feature.notices.model.NoticesMapper;
/** REST implementation of the caller's moderation-notice surface. */
@Singleton
public final class RetrofitNoticesRepository implements NoticesRepository {
    private final NoticesApi api;

    @Inject
    public RetrofitNoticesRepository(NoticesApi api) {
        this.api = api;
    }

    @Override
    public Single<List<StaffNotice>> listNotices() {
        return ApiResult.safeApiCall(api.listNotices()).flatMap(result -> {
            if (result instanceof ApiResult.Success<?> success) {
                Object body = success.getBody();
                if (body == null) {
                    return Single.error(new IllegalStateException("EMPTY_RESPONSE"));
                }
                @SuppressWarnings("unchecked")
                List<NoticeDto> rows = (List<NoticeDto>) body;
                return Single.just(NoticesMapper.map(rows));
            }
            if (result instanceof ApiResult.HttpError<?> http) {
                return Single.error(new IllegalStateException("HTTP_" + http.getStatus()));
            }
            return Single.error(((ApiResult.NetworkError<?>) result).getCause());
        });
    }

    @Override
    public Completable markRead(String noticeId) {
        return ApiResult.safeApiCall(api.markRead(noticeId)).flatMapCompletable(result -> {
            if (result instanceof ApiResult.Success<?>) {
                return Completable.complete();
            }
            if (result instanceof ApiResult.HttpError<?> http) {
                return Completable.error(new IllegalStateException("HTTP_" + http.getStatus()));
            }
            return Completable.error(((ApiResult.NetworkError<?>) result).getCause());
        });
    }
}
