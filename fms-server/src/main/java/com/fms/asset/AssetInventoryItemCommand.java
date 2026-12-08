package com.fms.asset;

import java.math.BigDecimal;

public record AssetInventoryItemCommand(
    long assetId,
    String actualStatus,
    String actualDepartmentCode,
    String actualLocation,
    String remark,
    BigDecimal surplusAmount
) {
    public AssetInventoryItemCommand(
        long assetId,
        String actualStatus,
        String actualDepartmentCode,
        String actualLocation,
        String remark
    ) {
        this(assetId, actualStatus, actualDepartmentCode, actualLocation, remark, BigDecimal.ZERO);
    }
}
