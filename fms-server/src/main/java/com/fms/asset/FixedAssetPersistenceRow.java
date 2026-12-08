package com.fms.asset;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Map;

/** 固定资产主表列映射；维度事实由 fixed_asset_dimension 单独保存。 */
record FixedAssetPersistenceRow(
    Long id, byte[] assetCode, String assetName, byte[] categoryCode, String specification,
    String manufacturer, String factoryNumber, LocalDate purchaseDate, LocalDate capitalizationDate,
    BigDecimal originalValue, BigDecimal taxAmount, BigDecimal freightAmount, BigDecimal installationAmount,
    BigDecimal capitalizationValue, BigDecimal residualRate, BigDecimal residualValue,
    BigDecimal accumulatedDepreciation, String depreciationMethod, Integer defaultUsefulYears,
    BigDecimal totalWorkload, Integer autoDepreciationEnabled, Long custodianUserId, String location,
    String status, String postingStatus, Integer fullyDepreciated, Integer dimensionsIsNull,
    String remark, String createdAt, String updatedAt, String costBasisJson
) {
    static FixedAssetPersistenceRow from(FixedAsset asset) {
        if (asset == null) throw new IllegalArgumentException("固定资产不能为空");
        if (asset.assetId() != 0) AssetStateRowValues.positiveId(asset.assetId(), "资产ID", false);
        return new FixedAssetPersistenceRow(asset.assetId() == 0 ? null : asset.assetId(),
            code(asset.assetCode(), "资产编码", false),
            asset.assetName(), code(asset.categoryCode(), "分类编码", true), asset.specification(),
            asset.manufacturer(), asset.factoryNumber(), asset.purchaseDate(), asset.capitalizationDate(),
            decimal(asset.originalValue()), decimal(asset.taxAmount()), decimal(asset.freightAmount()),
            decimal(asset.installationAmount()), decimal(asset.capitalizationValue()), decimal(asset.residualRate()),
            decimal(asset.residualValue()), decimal(asset.accumulatedDepreciation()), asset.depreciationMethod(),
            asset.defaultUsefulYears(), decimal(asset.totalWorkload()), flag(asset.autoDepreciationEnabled()),
            asset.custodianUserId(), asset.location(), asset.status(), asset.postingStatus(),
            asset.fullyDepreciated() ? 1 : 0, asset.dimensions() == null ? 1 : 0, asset.remark(),
            AssetStateRowValues.encodeTime(asset.createdAt()), AssetStateRowValues.encodeTime(asset.updatedAt()),
            asset.costBasis() == null ? null : asset.costBasis().toString());
    }

    FixedAssetPersistenceRow withId(long nextId) {
        AssetStateRowValues.positiveId(nextId, "资产ID", false);
        return new FixedAssetPersistenceRow(nextId, assetCode, assetName, categoryCode, specification,
            manufacturer, factoryNumber, purchaseDate, capitalizationDate, originalValue, taxAmount, freightAmount,
            installationAmount, capitalizationValue, residualRate, residualValue, accumulatedDepreciation,
            depreciationMethod, defaultUsefulYears, totalWorkload, autoDepreciationEnabled, custodianUserId,
            location, status, postingStatus, fullyDepreciated, dimensionsIsNull, remark, createdAt, updatedAt, costBasisJson);
    }

    FixedAsset toAsset(String trustedTenantCode, Map<String, String> dimensions) {
        return toAsset(trustedTenantCode, dimensions, Map.of());
    }

    FixedAsset toAsset(String trustedTenantCode, Map<String, String> dimensions, Map<String, FixedAssetDimensionBinding> bindings) {
        AssetStateRowValues.positiveId(id, "资产ID", false);
        AssetStateRowValues.nonBlank(trustedTenantCode, "可信企业编码");
        AssetStateRowValues.flag(fullyDepreciated);
        AssetStateRowValues.flag(dimensionsIsNull);
        if (dimensionsIsNull == 1 && dimensions != null && !dimensions.isEmpty()) {
            throw new IllegalArgumentException("空值维度标记与维度行冲突");
        }
        if (dimensionsIsNull == 0 && dimensions == null) throw new IllegalArgumentException("非空维度标记缺少维度行集合");
        if (autoDepreciationEnabled != null) AssetStateRowValues.flag(autoDepreciationEnabled);
        if (defaultUsefulYears == null) throw new IllegalArgumentException("折旧年限缺失");
        return new FixedAsset(id, trustedTenantCode, text(assetCode, "资产编码", false), assetName,
            text(categoryCode, "分类编码", true), specification, manufacturer, factoryNumber, purchaseDate,
            capitalizationDate, originalValue, taxAmount, freightAmount, installationAmount, capitalizationValue,
            accumulatedDepreciation, depreciationMethod, defaultUsefulYears, residualRate, residualValue,
            totalWorkload, autoDepreciationEnabled == null ? null : autoDepreciationEnabled == 1,
            custodianUserId, location, status, postingStatus, fullyDepreciated == 1,
            dimensionsIsNull == 1 ? null : dimensions, remark, AssetStateRowValues.time(createdAt),
            AssetStateRowValues.time(updatedAt), null, null, null, FixedAssetCostBasis.read(costBasisJson), bindings);
    }

    private static Integer flag(Boolean value) { return value == null ? null : value ? 1 : 0; }

    private static BigDecimal decimal(BigDecimal value) {
        if (value == null) return null;
        BigDecimal stored = value.setScale(6, RoundingMode.UNNECESSARY);
        if (stored.precision() > 18) throw new IllegalArgumentException("固定资产金额超出字段精度");
        return stored;
    }

    static byte[] code(String value, String field, boolean nullable) {
        if (value == null && nullable) return null;
        AssetStateRowValues.text(value, field, nullable);
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 256) throw new IllegalArgumentException(field + "超出字段容量");
        return bytes;
    }

    static String text(byte[] value, String field, boolean nullable) {
        if (value == null && nullable) return null;
        if (value == null) throw new IllegalArgumentException(field + "缺失");
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(value)).toString();
        } catch (CharacterCodingException invalid) {
            throw new IllegalArgumentException(field + "不是有效UTF-8");
        }
    }
}
