package com.nexachat.data.support;

import com.nexachat.core.network.client.ApiResult;
import io.reactivex.rxjava3.core.Single;
import com.nexachat.data.sync.OfflineOutboxAction;
/** Network boundary for one persisted offline reaction or pin action. */
public interface OfflineActionApi {
    Single<ApiResult<?>> dispatch(OfflineOutboxAction action);
}
