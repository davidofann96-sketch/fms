package com.fms.asset;

import java.math.BigDecimal;
import java.math.RoundingMode;

record AssetInventoryItemPersistenceRow(
    Long id, Long inventoryId, Long assetId, byte[] assetCode, String assetName, byte[] categoryCode,
    byte[] bookDepartmentCode, String bookLocation, String actualStatus, byte[] actualDepartmentCode,
    String actualLocation, String remark, BigDecimal bookQuantity, BigDecimal actualQuantity,
    BigDecimal differenceQuantity, BigDecimal bookAmount, BigDecimal differenceAmount,
    String differenceReason, Long voucherId, String voucherInternalNo
) {
    static AssetInventoryItemPersistenceRow from(AssetInventoryItem value) {
        if (value == null) throw new IllegalArgumentException("资产盘点明细不能为空");
        AssetStateRowValues.positiveId(value.itemId(), "盘点明细ID", false);
        return from(value, value.itemId());
    }

    static AssetInventoryItemPersistenceRow forInsert(AssetInventoryItem draft) {
        if (draft == null || draft.itemId() != 0 || draft.assetId() < 0
            || (draft.assetId() == 0 && (!"SURPLUS".equals(draft.actualStatus()) || draft.assetCode() != null))) {
            throw new IllegalArgumentException("待新增盘点明细不得预填生成编号");
        }
        return from(draft, null);
    }

    private static AssetInventoryItemPersistenceRow from(AssetInventoryItem value, Long id) {
        AssetStateRowValues.positiveId(value.inventoryId(), "盘点ID", false);
        AssetStateRowValues.text(value.assetName(), "资产名称", true);
        AssetStateRowValues.text(value.bookLocation(), "账面地点", true);
        AssetStateRowValues.text(value.actualStatus(), "实盘状态", true);
        AssetStateRowValues.text(value.actualLocation(), "实盘地点", true);
        AssetStateRowValues.text(value.remark(), "盘点备注", true);
        AssetStateRowValues.text(value.differenceReason(), "差异原因", true);
        AssetStateRowValues.text(value.voucherInternalNo(), "凭证内部号", true);
        if (value.actualStatus() != null && value.actualStatus().codePointCount(0, value.actualStatus().length()) > 24) {
            throw new IllegalArgumentException("实盘状态超出字段容量");
        }
        return new AssetInventoryItemPersistenceRow(id, value.inventoryId(), value.assetId(),
            FixedAssetPersistenceRow.code(value.assetCode(), "资产编码", true), value.assetName(),
            FixedAssetPersistenceRow.code(value.categoryCode(), "分类编码", true),
            FixedAssetPersistenceRow.code(value.bookDepartmentCode(), "账面部门编码", true), value.bookLocation(),
            value.actualStatus(), FixedAssetPersistenceRow.code(value.actualDepartmentCode(), "实盘部门编码", true),
            value.actualLocation(), value.remark(), decimal(value.bookQuantity()), decimal(value.actualQuantity()),
            decimal(value.differenceQuantity()), decimal(value.bookAmount()), decimal(value.differenceAmount()),
            value.differenceReason(), value.voucherId(), value.voucherInternalNo());
    }

    AssetInventoryItem toItem(String trustedTenantCode) {
        AssetStateRowValues.positiveId(id, "盘点明细ID", false);
        AssetStateRowValues.positiveId(inventoryId, "盘点ID", false);
        AssetStateRowValues.nonBlank(trustedTenantCode, "可信企业编码");
        if (assetId == null || voucherId == null) throw new IllegalArgumentException("盘点明细关联值缺失");
        AssetStateRowValues.text(assetName, "资产名称", true);
        AssetStateRowValues.text(bookLocation, "账面地点", true);
        AssetStateRowValues.text(actualStatus, "实盘状态", true);
        AssetStateRowValues.text(actualLocation, "实盘地点", true);
        AssetStateRowValues.text(remark, "盘点备注", true);
        AssetStateRowValues.text(differenceReason, "差异原因", true);
        AssetStateRowValues.text(voucherInternalNo, "凭证内部号", true);
        if (actualStatus != null && actualStatus.codePointCount(0, actualStatus.length()) > 24) {
            throw new IllegalArgumentException("实盘状态超出字段容量");
        }
        return new AssetInventoryItem(id, inventoryId, trustedTenantCode, assetId,
            FixedAssetPersistenceRow.text(assetCode, "资产编码", true), assetName,
            FixedAssetPersistenceRow.text(categoryCode, "分类编码", true),
            FixedAssetPersistenceRow.text(bookDepartmentCode, "账面部门编码", true), bookLocation,
            actualStatus, FixedAssetPersistenceRow.text(actualDepartmentCode, "实盘部门编码", true),
            actualLocation, remark, bookQuantity, actualQuantity, differenceQuantity, bookAmount,
            differenceAmount, differenceReason, voucherId, voucherInternalNo);
    }

    private static BigDecimal decimal(BigDecimal value) {
        if (value == null) return null;
        BigDecimal stored = value.setScale(6, RoundingMode.UNNECESSARY);
        if (stored.precision() > 18) throw new IllegalArgumentException("盘点数值超出字段精度");
        return stored;
    }
}
