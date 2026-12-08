package com.fms.asset;

import java.util.List;

public record FixedAssetImportPreview(String batchId, String requestKey, int validCount, int invalidCount, List<Row> rows) {
    public record Row(int rowNumber, String assetName, String error) {}
}
