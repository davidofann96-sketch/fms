package com.fms.asset;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;

record FixedAssetDimensionPersistenceRow(Long assetId, byte[] dimensionCode, byte[] valueCode,
    Long auxiliaryValueId, String referenceBasisJson) {
    private static final ObjectMapper JSON = new ObjectMapper();

    static FixedAssetDimensionPersistenceRow of(long assetId, Map.Entry<String, String> dimension,
        FixedAssetDimensionBinding binding) {
        AssetStateRowValues.positiveId(assetId, "资产ID", false);
        if (dimension == null) throw new IllegalArgumentException("资产维度不能为空");
        return new FixedAssetDimensionPersistenceRow(assetId,
            FixedAssetPersistenceRow.code(dimension.getKey(), "维度编码", false),
            FixedAssetPersistenceRow.code(dimension.getValue(), "维度值", false),
            binding == null ? null : binding.valueId(), binding == null ? null : binding.referenceBasis().toString());
    }

    FixedAssetDimensionBinding binding() {
        if (auxiliaryValueId == null && referenceBasisJson == null) return null;
        AssetStateRowValues.positiveId(auxiliaryValueId, "辅助维度值ID", false);
        if (referenceBasisJson == null) throw invalidBinding();
        try {
            var basis = JSON.readTree(referenceBasisJson);
            if (basis == null || !basis.isObject() || basis.path("formatVersion").asInt() != 1
                || !basis.path("typeExpectedState").isTextual() || !basis.path("valueObservedDigest").isTextual()) {
                throw invalidBinding();
            }
            return new FixedAssetDimensionBinding(auxiliaryValueId, basis);
        } catch (JsonProcessingException failure) {
            throw invalidBinding();
        }
    }

    private static IllegalArgumentException invalidBinding() {
        return new IllegalArgumentException("资产卡片维度引用依据无法核实");
    }

    String dimensionCodeText() { return FixedAssetPersistenceRow.text(dimensionCode, "维度编码", false); }
    String valueCodeText() { return FixedAssetPersistenceRow.text(valueCode, "维度值", false); }
}
