package com.fms.period;

import java.util.List;

public record CarryForwardResultResponse(
    String periodId,
    boolean previewOnly,
    String status,
    int draftVoucherCount,
    List<CarryForwardEntryResponse> entries
) {
}
