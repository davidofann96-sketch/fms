package com.fms.asset;

import java.util.List;

/** 已保存的有序维度配置；显式空数组与缺行不同，不在读取中生成默认行。 */
public record FixedAssetDimensionConfigRow(Integer configId, String dimensionCodesJson) {
    public FixedAssetDimensionConfigRow {
        AssetStateRowValues.singleId(configId);
        AssetStateRowValues.strings(dimensionCodesJson);
    }

    static FixedAssetDimensionConfigRow fromDimensionCodes(List<String> values) {
        return new FixedAssetDimensionConfigRow(1, AssetStateRowValues.encodeStrings(values));
    }

    List<String> toDimensionCodes() { return AssetStateRowValues.strings(dimensionCodesJson); }
}
