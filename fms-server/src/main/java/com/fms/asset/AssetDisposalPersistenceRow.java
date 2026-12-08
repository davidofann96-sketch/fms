package com.fms.asset;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;

record AssetDisposalPersistenceRow(Long id, Long assetId, byte[] assetCode, String assetName,
    byte[] disposalNo, LocalDate disposalDate, String disposalMethod, String disposalReason,
    BigDecimal originalValue, BigDecimal accumulatedDepreciation, BigDecimal netValue,
    BigDecimal disposalIncome, BigDecimal disposalExpense, BigDecimal gainOrLoss,
    Long voucherId, String voucherInternalNo, String status, String createdAt) {
    static AssetDisposalPersistenceRow from(AssetDisposalRecord value) {
        if (value == null) throw new IllegalArgumentException("资产处置记录不能为空");
        AssetStateRowValues.positiveId(value.disposalId(), "处置ID", false);
        AssetStateRowValues.positiveId(value.assetId(), "资产ID", false);
        return new AssetDisposalPersistenceRow(value.disposalId(), value.assetId(),
            FixedAssetPersistenceRow.code(value.assetCode(), "资产编码", true), value.assetName(),
            FixedAssetPersistenceRow.code(value.disposalNo(), "处置编号", true), value.disposalDate(),
            value.disposalMethod(), value.disposalReason(), decimal(value.originalValue()),
            decimal(value.accumulatedDepreciation()), decimal(value.netValue()), decimal(value.disposalIncome()),
            decimal(value.disposalExpense()), decimal(value.gainOrLoss()), value.voucherId(),
            value.voucherInternalNo(), value.status(), AssetStateRowValues.encodeTime(value.createdAt()));
    }

    AssetDisposalRecord toRecord(String trustedTenantCode) {
        AssetStateRowValues.positiveId(id, "处置ID", false);
        AssetStateRowValues.positiveId(assetId, "资产ID", false);
        AssetStateRowValues.nonBlank(trustedTenantCode, "可信企业编码");
        if (voucherId == null) throw new IllegalArgumentException("处置凭证ID缺失");
        return new AssetDisposalRecord(id, trustedTenantCode, assetId,
            FixedAssetPersistenceRow.text(assetCode, "资产编码", true), assetName,
            FixedAssetPersistenceRow.text(disposalNo, "处置编号", true), disposalDate, disposalMethod,
            disposalReason, originalValue, accumulatedDepreciation, netValue, disposalIncome, disposalExpense,
            gainOrLoss, voucherId, voucherInternalNo, status, AssetStateRowValues.time(createdAt));
    }

    private static BigDecimal decimal(BigDecimal value) {
        if (value == null) return null;
        BigDecimal stored = value.setScale(6, RoundingMode.UNNECESSARY);
        if (stored.precision() > 18) throw new IllegalArgumentException("处置金额超出字段精度");
        return stored;
    }
}
