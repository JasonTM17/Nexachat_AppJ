package com.nexachat.feature.activity;

import java.util.List;

record ActivityUiState(List<ActivityRow> rows, boolean loading, boolean loadFailed,
        boolean markingAll, boolean responding, long unreadCount) {
    ActivityUiState {
        rows = List.copyOf(rows);
    }

    boolean showEmpty() {
        return rows.isEmpty() && !loading && !loadFailed;
    }

    boolean showError() {
        return rows.isEmpty() && loadFailed;
    }
}
