package com.fms.asset;

import java.util.List;
import java.util.Map;

public record FixedAssetReportResponse(
    String reportType,
    String title,
    List<String> columns,
    List<FixedAssetReportRow> rows,
    Map<String, String> totals
) {
    public FixedAssetReportResponse {
        columns = List.copyOf(columns);
        rows = List.copyOf(rows);
        totals = Map.copyOf(totals);
    }
}
