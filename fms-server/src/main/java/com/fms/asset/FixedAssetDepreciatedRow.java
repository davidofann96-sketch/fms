package com.fms.asset;

/** 已计提存在标记；不推断企业归属、发生时间或完整折旧历史。 */
public record FixedAssetDepreciatedRow(Long assetId) {
    public FixedAssetDepreciatedRow { AssetStateRowValues.positiveId(assetId, "资产ID", false); }
}
