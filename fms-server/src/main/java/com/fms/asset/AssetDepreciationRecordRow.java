package com.fms.asset;

import java.math.BigDecimal;
import java.math.RoundingMode;

record AssetDepreciationRecordRow(Long batchId, Integer lineNo, Long assetId, byte[] assetCode,
    String assetName, byte[] departmentCode, byte[] expenseSubjectCode, BigDecimal depreciationAmount,
    BigDecimal accumulatedBefore, BigDecimal netValueBefore, BigDecimal accumulatedAfter,
    BigDecimal netValueAfter, String depreciationMethod, Integer usefulYears, BigDecimal residualRate,
    String calculationFormula, String calculationSnapshot) {

    AssetDepreciationRecordRow {
        AssetStateRowValues.positiveId(batchId, "折旧批次ID", false);
        if (lineNo == null || lineNo < 1) throw new IllegalArgumentException("折旧明细顺序非法");
        AssetStateRowValues.positiveId(assetId, "折旧资产ID", false);
        FixedAssetPersistenceRow.text(assetCode, "资产编码快照", true);
        AssetStateRowValues.text(assetName, "资产名称快照", true);
        FixedAssetPersistenceRow.text(departmentCode, "部门维度快照", true);
        FixedAssetPersistenceRow.text(expenseSubjectCode, "费用科目快照", true);
        depreciationAmount = decimal(depreciationAmount);
        accumulatedBefore = decimal(accumulatedBefore);
        netValueBefore = decimal(netValueBefore);
        accumulatedAfter = decimal(accumulatedAfter);
        netValueAfter = decimal(netValueAfter);
        AssetStateRowValues.text(depreciationMethod, "折旧方法快照", true);
        if (usefulYears == null) throw new IllegalArgumentException("折旧年限快照缺失");
        residualRate = decimal(residualRate);
        AssetStateRowValues.text(calculationFormula, "折旧公式快照", true);
        AssetStateRowValues.text(calculationSnapshot, "折旧计算快照", true);
    }

    static AssetDepreciationRecordRow from(long batchId, int lineNo, AssetDepreciationBatchDetail detail,
        String calculationSnapshot) {
        if (detail == null) throw new IllegalArgumentException("折旧明细不能为空");
        if (calculationSnapshot == null || calculationSnapshot.isBlank()) {
            throw new IllegalArgumentException("新折旧明细必须包含本次计算来源快照");
        }
        return new AssetDepreciationRecordRow(batchId, lineNo, detail.assetId(),
            FixedAssetPersistenceRow.code(detail.assetCode(), "资产编码快照", true), detail.assetName(),
            FixedAssetPersistenceRow.code(detail.departmentCode(), "部门维度快照", true),
            FixedAssetPersistenceRow.code(detail.expenseSubjectCode(), "费用科目快照", true),
            detail.currentDepreciation(), detail.accumulatedBefore(), detail.netValueBefore(),
            detail.accumulatedAfter(), detail.netValueAfter(), detail.depreciationMethod(), detail.usefulYears(),
            detail.residualRate(), detail.calculationFormula(), calculationSnapshot);
    }

    AssetDepreciationBatchDetail toDetail() {
        return new AssetDepreciationBatchDetail(assetId,
            FixedAssetPersistenceRow.text(assetCode, "资产编码快照", true), assetName,
            FixedAssetPersistenceRow.text(departmentCode, "部门维度快照", true),
            FixedAssetPersistenceRow.text(expenseSubjectCode, "费用科目快照", true), depreciationAmount,
            accumulatedBefore, netValueBefore, accumulatedAfter, netValueAfter,
            depreciationMethod, usefulYears, residualRate, calculationFormula);
    }

    private static BigDecimal decimal(BigDecimal value) {
        if (value == null) return null;
        BigDecimal stored = value.setScale(6, RoundingMode.UNNECESSARY);
        if (stored.precision() > 18) throw new IllegalArgumentException("折旧明细金额超出字段精度");
        return stored;
    }
}
