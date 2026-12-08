package com.fms.asset;

import java.time.LocalDate;

record AssetInventoryPersistenceRow(Long id, byte[] inventoryNo, String inventoryName, LocalDate inventoryDate,
    byte[] scopeCategoryCode, byte[] scopeDepartmentCode, String status, String createdAt, String updatedAt) {
    static AssetInventoryPersistenceRow from(AssetInventoryRecord value) {
        if (value == null) throw new IllegalArgumentException("资产盘点主档不能为空");
        AssetStateRowValues.positiveId(value.inventoryId(), "盘点ID", false);
        return from(value, value.inventoryId());
    }

    static AssetInventoryPersistenceRow forInsert(AssetInventoryRecord draft) {
        if (draft == null || draft.inventoryId() != 0 || draft.inventoryNo() != null) {
            throw new IllegalArgumentException("待新增资产盘点不得预填编号");
        }
        return from(draft, null);
    }

    private static AssetInventoryPersistenceRow from(AssetInventoryRecord value, Long id) {
        AssetStateRowValues.text(value.inventoryName(), "盘点名称", true);
        AssetStateRowValues.text(value.status(), "盘点状态", true);
        if (value.status() != null && value.status().codePointCount(0, value.status().length()) > 24) {
            throw new IllegalArgumentException("盘点状态超出字段容量");
        }
        return new AssetInventoryPersistenceRow(id,
            FixedAssetPersistenceRow.code(value.inventoryNo(), "盘点编号", true), value.inventoryName(),
            value.inventoryDate(), FixedAssetPersistenceRow.code(value.scopeCategoryCode(), "盘点分类范围", true),
            FixedAssetPersistenceRow.code(value.scopeDepartmentCode(), "盘点部门范围", true), value.status(),
            AssetStateRowValues.encodeTime(value.createdAt()), AssetStateRowValues.encodeTime(value.updatedAt()));
    }

    AssetInventoryRecord toRecord(String trustedTenantCode) {
        AssetStateRowValues.positiveId(id, "盘点ID", false);
        AssetStateRowValues.nonBlank(trustedTenantCode, "可信企业编码");
        AssetStateRowValues.text(inventoryName, "盘点名称", true);
        AssetStateRowValues.text(status, "盘点状态", true);
        if (status != null && status.codePointCount(0, status.length()) > 24) {
            throw new IllegalArgumentException("盘点状态超出字段容量");
        }
        return new AssetInventoryRecord(id, trustedTenantCode,
            FixedAssetPersistenceRow.text(inventoryNo, "盘点编号", true), inventoryName, inventoryDate,
            FixedAssetPersistenceRow.text(scopeCategoryCode, "盘点分类范围", true),
            FixedAssetPersistenceRow.text(scopeDepartmentCode, "盘点部门范围", true), status,
            AssetStateRowValues.time(createdAt), AssetStateRowValues.time(updatedAt));
    }
}
