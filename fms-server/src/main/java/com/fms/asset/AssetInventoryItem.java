package com.fms.asset;

import java.math.BigDecimal;

public record AssetInventoryItem(
    long itemId,
    long inventoryId,
    String tenantCode,
    long assetId,
    String assetCode,
    String assetName,
    String categoryCode,
    String bookDepartmentCode,
    String bookLocation,
    String actualStatus,
    String actualDepartmentCode,
    String actualLocation,
    String remark,
    BigDecimal bookQuantity,
    BigDecimal actualQuantity,
    BigDecimal differenceQuantity,
    BigDecimal bookAmount,
    BigDecimal differenceAmount,
    String differenceReason,
    long voucherId,
    String voucherInternalNo
) {
    AssetInventoryItem withIssuedId(long id) {
        String code = assetId == 0 && "SURPLUS".equals(actualStatus)
            ? "SURPLUS-" + String.format("%04d", id) : assetCode;
        return new AssetInventoryItem(id, inventoryId, tenantCode, assetId, code, assetName, categoryCode,
            bookDepartmentCode, bookLocation, actualStatus, actualDepartmentCode, actualLocation, remark,
            bookQuantity, actualQuantity, differenceQuantity, bookAmount, differenceAmount, differenceReason,
            voucherId, voucherInternalNo);
    }

    public AssetInventoryItem withActual(
        String nextActualStatus,
        String nextActualDepartmentCode,
        String nextActualLocation,
        String nextRemark,
        BigDecimal nextActualQuantity,
        BigDecimal nextDifferenceQuantity,
        BigDecimal nextDifferenceAmount,
        String nextDifferenceReason
    ) {
        return new AssetInventoryItem(itemId, inventoryId, tenantCode, assetId, assetCode, assetName, categoryCode,
            bookDepartmentCode, bookLocation, nextActualStatus, nextActualDepartmentCode, nextActualLocation,
            nextRemark, bookQuantity, nextActualQuantity, nextDifferenceQuantity, bookAmount, nextDifferenceAmount,
            nextDifferenceReason, voucherId, voucherInternalNo);
    }

    public AssetInventoryItem withVoucher(long nextVoucherId, String nextVoucherInternalNo) {
        return new AssetInventoryItem(itemId, inventoryId, tenantCode, assetId, assetCode, assetName, categoryCode,
            bookDepartmentCode, bookLocation, actualStatus, actualDepartmentCode, actualLocation, remark,
            bookQuantity, actualQuantity, differenceQuantity, bookAmount, differenceAmount, differenceReason,
            nextVoucherId, nextVoucherInternalNo);
    }
}
