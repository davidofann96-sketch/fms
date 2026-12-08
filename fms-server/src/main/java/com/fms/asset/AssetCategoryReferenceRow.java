package com.fms.asset;

/** 分类引用保护原事实；categoryId与原分类码的真实关联须由来源预检核实。 */
public record AssetCategoryReferenceRow(Long categoryId, String categoryCodeSnapshot) {
    public AssetCategoryReferenceRow {
        AssetStateRowValues.positiveId(categoryId, "分类ID", false);
        AssetStateRowValues.nonBlank(categoryCodeSnapshot, "分类码原文");
    }
}
