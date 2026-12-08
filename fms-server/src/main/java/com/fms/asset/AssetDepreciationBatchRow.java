package com.fms.asset;

import java.math.BigDecimal;
import java.time.LocalDateTime;

record AssetDepreciationBatchRow(Long id, byte[] batchNo, Integer accountingYear, Integer accountingMonth,
    BigDecimal totalAmount, String status, Long voucherId, String voucherInternalNo, Integer detailsIsNull,
    String createdAt) {

    AssetDepreciationBatchRow {
        AssetStateRowValues.positiveId(id, "折旧批次ID", false);
        if (accountingYear == null || accountingYear < 1 || accountingYear > 9999
            || accountingMonth == null || accountingMonth < 1 || accountingMonth > 12) {
            throw new IllegalArgumentException("折旧批次期间非法");
        }
        text(batchNo, "批次编号");
        if (totalAmount != null) totalAmount = decimal(totalAmount);
        if (status != null) {
            AssetStateRowValues.text(status, "批次状态", true);
            if (status.codePointCount(0, status.length()) > 24) throw new IllegalArgumentException("折旧批次状态超出字段容量");
        }
        if (voucherId == null || voucherId < 0) throw new IllegalArgumentException("折旧凭证ID非法");
        AssetStateRowValues.text(voucherInternalNo, "凭证内部号", true);
        AssetStateRowValues.flag(detailsIsNull);
        AssetStateRowValues.time(createdAt);
    }

    static AssetDepreciationBatchRow from(AssetDepreciationBatch batch) {
        if (batch == null) throw new IllegalArgumentException("折旧批次不能为空");
        return new AssetDepreciationBatchRow(batch.batchId(), FixedAssetPersistenceRow.code(
            batch.batchNo(), "批次编号", true), batch.year(), batch.month(), batch.totalAmount(), batch.status(),
            batch.voucherId(), batch.voucherInternalNo(), batch.details() == null ? 1 : 0,
            AssetStateRowValues.encodeTime(batch.createdAt()));
    }

    AssetDepreciationBatch toBatch(String trustedTenantCode, java.util.List<AssetDepreciationBatchDetail> details) {
        AssetStateRowValues.nonBlank(trustedTenantCode, "可信企业编码");
        if (detailsIsNull == 1 && details != null && !details.isEmpty()) {
            throw new IllegalArgumentException("空值折旧明细列表存在明细行");
        }
        if (detailsIsNull == 1) details = null;
        return new AssetDepreciationBatch(id, trustedTenantCode,
            accountingYear, accountingMonth, FixedAssetPersistenceRow.text(batchNo, "批次编号", true),
            totalAmount, voucherId, voucherInternalNo, status, details, AssetStateRowValues.time(createdAt));
    }

    private static void text(byte[] value, String field) {
        FixedAssetPersistenceRow.text(value, field, true);
    }

    private static BigDecimal decimal(BigDecimal value) {
        BigDecimal stored = value.setScale(6, java.math.RoundingMode.UNNECESSARY);
        if (stored.precision() > 18) throw new IllegalArgumentException("折旧批次金额超出字段精度");
        return stored;
    }
}
