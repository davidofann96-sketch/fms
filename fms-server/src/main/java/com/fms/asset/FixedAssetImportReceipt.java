package com.fms.asset;

public record FixedAssetImportReceipt(
    String batchId, String requestKey, String status, int remainingCount,
    FixedAssetImportPreview preview, FixedAssetImportResult result
) {}
