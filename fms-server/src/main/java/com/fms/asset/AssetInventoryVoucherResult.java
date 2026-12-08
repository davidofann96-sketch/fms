package com.fms.asset;

public record AssetInventoryVoucherResult(
    long itemId,
    long voucherId,
    String voucherInternalNo,
    String status
) {
}
