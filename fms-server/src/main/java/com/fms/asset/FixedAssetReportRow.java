package com.fms.asset;

import java.util.LinkedHashMap;
import java.util.Map;

public record FixedAssetReportRow(Map<String, String> values) {
    public FixedAssetReportRow {
        values = Map.copyOf(values);
    }

    public String value(String column) {
        return values.getOrDefault(column, "");
    }

    public static FixedAssetReportRow of(Map<String, String> values) {
        return new FixedAssetReportRow(new LinkedHashMap<>(values));
    }
}
