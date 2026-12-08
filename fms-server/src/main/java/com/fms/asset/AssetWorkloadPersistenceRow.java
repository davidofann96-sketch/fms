package com.fms.asset;

import java.math.BigDecimal;
import java.math.RoundingMode;

record AssetWorkloadPersistenceRow(Long assetId, Integer accountingYear, Integer accountingMonth,
    BigDecimal workload, String updatedAt) {
    static AssetWorkloadPersistenceRow from(AssetWorkload value) {
        if (value == null) throw new IllegalArgumentException("资产工作量不能为空");
        AssetStateRowValues.positiveId(value.assetId(), "资产ID", false);
        return new AssetWorkloadPersistenceRow(value.assetId(), value.year(), value.month(), normalizeWorkload(value.workload()),
            AssetStateRowValues.encodeTime(value.updatedAt()));
    }

    static BigDecimal normalizeWorkload(BigDecimal amount) {
        if (amount == null) return null;
        BigDecimal normalized = amount.setScale(6, RoundingMode.UNNECESSARY);
        if (normalized.precision() > 18) throw new IllegalArgumentException("工作量超出字段精度");
        return normalized;
    }

    AssetWorkload toWorkload(String trustedTenantCode) {
        AssetStateRowValues.positiveId(assetId, "资产ID", false);
        AssetStateRowValues.nonBlank(trustedTenantCode, "可信企业编码");
        return new AssetWorkload(trustedTenantCode, assetId, accountingYear, accountingMonth, workload,
            AssetStateRowValues.time(updatedAt));
    }
}
