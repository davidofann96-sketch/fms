package com.fms.asset;

import java.time.LocalDate;
import java.util.List;

public record FixedAssetPostingPreview(
    long assetId,
    Long templateId,
    String templateName,
    LocalDate voucherDate,
    String voucherType,
    String summary,
    List<FixedAssetPostingEntry> entries,
    List<String> warnings
) {
}
