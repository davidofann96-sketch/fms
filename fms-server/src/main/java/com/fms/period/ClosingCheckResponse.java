package com.fms.period;

import java.util.List;

public record ClosingCheckResponse(
    String periodId,
    boolean canClose,
    List<ClosingCheckItemResponse> checkItems,
    List<String> blockingItems,
    List<String> reminders
) {
}
