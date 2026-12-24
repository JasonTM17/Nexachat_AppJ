package com.nexachat.summary.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
public final class SummaryLists {
    private SummaryLists() { }

    public static <T> List<T> immutableCopy(List<T> values) {
        if (values == null || values.isEmpty()) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(new ArrayList<>(values));
    }
}
