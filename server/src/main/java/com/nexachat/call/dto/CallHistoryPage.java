package com.nexachat.call.dto;

import java.util.List;
import com.nexachat.call.model.CallHistoryItem;
public record CallHistoryPage(List<CallHistoryItem> items, String nextCursor) {
}
