package com.nexachat.feature.activity.viewmodel;

import java.util.List;
import com.nexachat.feature.activity.model.ActivityRow;
public record ActivityUiState(List<ActivityRow> rows, boolean loading, boolean loadFailed,
        boolean markingAll, boolean responding, long unreadCount) {
    public ActivityUiState {
        rows = List.copyOf(rows);
    }

    public boolean showEmpty() {
        return rows.isEmpty() && !loading && !loadFailed;
    }

    public boolean showError() {
        return rows.isEmpty() && loadFailed;
    }
}
