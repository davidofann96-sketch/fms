package com.fms.asset;

import java.util.List;

public record FixedAssetImportResult(
    int successCount,
    int failureCount,
    List<FixedAssetImportError> errors,
    List<FixedAsset> importedAssets
) {
}
