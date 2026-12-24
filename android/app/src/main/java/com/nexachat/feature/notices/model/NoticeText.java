package com.nexachat.feature.notices.model;

import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import com.nexachat.R;
/** Localized labels derived from server notice kinds. */
public final class NoticeText {

    private NoticeText() {
    }

    @StringRes
    public static int kindLabelRes(@Nullable String kind) {
        if (kind == null) {
            return R.string.notices_kind_generic;
        }
        return "WARNING".equalsIgnoreCase(kind.trim())
                ? R.string.notices_kind_warning
                : R.string.notices_kind_generic;
    }
}
