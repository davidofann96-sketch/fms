package com.fms.asset;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Map;

public record FixedAsset(
    long assetId,
    String tenantCode,
    String assetCode,
    String assetName,
    String categoryCode,
    String specification,
    String manufacturer,
    String factoryNumber,
    LocalDate purchaseDate,
    LocalDate capitalizationDate,
    BigDecimal originalValue,
    BigDecimal taxAmount,
    BigDecimal freightAmount,
    BigDecimal installationAmount,
    BigDecimal capitalizationValue,
    BigDecimal accumulatedDepreciation,
    String depreciationMethod,
    int defaultUsefulYears,
    BigDecimal residualRate,
    BigDecimal residualValue,
    BigDecimal totalWorkload,
    Boolean autoDepreciationEnabled,
    Long custodianUserId,
    String location,
    String status,
    String postingStatus,
    boolean fullyDepreciated,
    Map<String, String> dimensions,
    String remark,
    LocalDateTime createdAt,
    LocalDateTime updatedAt,
    BigDecimal capitalizableTaxAmount,
    BigDecimal deductibleTaxAmount,
    BigDecimal otherCapitalizableAmount,
    @JsonIgnore JsonNode costBasis,
    @JsonIgnore Map<String, FixedAssetDimensionBinding> dimensionBindings
) {
    public FixedAsset {
        dimensions = dimensions == null ? null : Map.copyOf(dimensions);
        dimensionBindings = dimensionBindings == null ? Map.of() : Map.copyOf(dimensionBindings);
        if (!dimensionBindings.isEmpty() && (dimensions == null || !dimensions.keySet().containsAll(dimensionBindings.keySet()))) {
            throw new IllegalArgumentException("资产卡片维度引用缺少相应的原值编码");
        }
        if (costBasis != null) {
            capitalizableTaxAmount = FixedAssetCostBasis.amount(costBasis, "capitalizableTaxAmount");
            deductibleTaxAmount = FixedAssetCostBasis.amount(costBasis, "deductibleTaxAmount");
            otherCapitalizableAmount = FixedAssetCostBasis.amount(costBasis, "otherCapitalizableAmount");
        }
    }

    public Map<String, String> dimensionsOrEmpty() {
        return dimensions == null ? Map.of() : dimensions;
    }

    public FixedAsset(
        long assetId, String tenantCode, String assetCode, String assetName, String categoryCode,
        String specification, String manufacturer, String factoryNumber, LocalDate purchaseDate,
        LocalDate capitalizationDate, BigDecimal originalValue, BigDecimal taxAmount, BigDecimal freightAmount,
        BigDecimal installationAmount, BigDecimal capitalizationValue, BigDecimal accumulatedDepreciation,
        String depreciationMethod, int defaultUsefulYears, BigDecimal residualRate, BigDecimal residualValue,
        BigDecimal totalWorkload, Boolean autoDepreciationEnabled, Long custodianUserId, String location, String status,
        String postingStatus, boolean fullyDepreciated, Map<String, String> dimensions, String remark,
        LocalDateTime createdAt, LocalDateTime updatedAt
    ) {
        this(assetId, tenantCode, assetCode, assetName, categoryCode, specification, manufacturer, factoryNumber,
            purchaseDate, capitalizationDate, originalValue, taxAmount, freightAmount, installationAmount,
            capitalizationValue, accumulatedDepreciation, depreciationMethod, defaultUsefulYears, residualRate,
            residualValue, totalWorkload, autoDepreciationEnabled, custodianUserId, location, status, postingStatus,
            fullyDepreciated, dimensions, remark, createdAt, updatedAt, null, null, null, null, Map.of());
    }

    public FixedAsset(
        long assetId, String tenantCode, String assetCode, String assetName, String categoryCode,
        String specification, String manufacturer, String factoryNumber, LocalDate purchaseDate,
        LocalDate capitalizationDate, BigDecimal originalValue, BigDecimal taxAmount, BigDecimal freightAmount,
        BigDecimal installationAmount, BigDecimal capitalizationValue, BigDecimal accumulatedDepreciation,
        String depreciationMethod, int defaultUsefulYears, BigDecimal residualRate, BigDecimal residualValue,
        BigDecimal totalWorkload, Long custodianUserId, String location, String status, String postingStatus,
        boolean fullyDepreciated, Map<String, String> dimensions, String remark,
        LocalDateTime createdAt, LocalDateTime updatedAt
    ) {
        this(assetId, tenantCode, assetCode, assetName, categoryCode, specification, manufacturer, factoryNumber,
            purchaseDate, capitalizationDate, originalValue, taxAmount, freightAmount, installationAmount,
            capitalizationValue, accumulatedDepreciation, depreciationMethod, defaultUsefulYears, residualRate,
            residualValue, totalWorkload, Boolean.TRUE, custodianUserId, location, status, postingStatus,
            fullyDepreciated, dimensions, remark, createdAt, updatedAt);
    }

    public BigDecimal netValue() {
        return capitalizationValue.subtract(accumulatedDepreciation);
    }

    public FixedAsset withPostingStatus(String nextPostingStatus) {
        return new FixedAsset(assetId, tenantCode, assetCode, assetName, categoryCode, specification, manufacturer,
            factoryNumber, purchaseDate, capitalizationDate, originalValue, taxAmount, freightAmount,
            installationAmount, capitalizationValue, accumulatedDepreciation, depreciationMethod, defaultUsefulYears,
            residualRate, residualValue, totalWorkload, autoDepreciationEnabled, custodianUserId, location, status, nextPostingStatus,
            fullyDepreciated, dimensions, remark, createdAt, LocalDateTime.now(),
            capitalizableTaxAmount, deductibleTaxAmount, otherCapitalizableAmount, costBasis, dimensionBindings);
    }

    public FixedAsset withAccumulatedDepreciation(BigDecimal nextAccumulatedDepreciation, boolean nextFullyDepreciated) {
        return new FixedAsset(assetId, tenantCode, assetCode, assetName, categoryCode, specification, manufacturer,
            factoryNumber, purchaseDate, capitalizationDate, originalValue, taxAmount, freightAmount,
            installationAmount, capitalizationValue, nextAccumulatedDepreciation, depreciationMethod, defaultUsefulYears,
            residualRate, residualValue, totalWorkload, autoDepreciationEnabled, custodianUserId, location, status, postingStatus,
            nextFullyDepreciated, dimensions, remark, createdAt, LocalDateTime.now(),
            capitalizableTaxAmount, deductibleTaxAmount, otherCapitalizableAmount, costBasis, dimensionBindings);
    }

    public FixedAsset withStatus(String nextStatus) {
        return new FixedAsset(assetId, tenantCode, assetCode, assetName, categoryCode, specification, manufacturer,
            factoryNumber, purchaseDate, capitalizationDate, originalValue, taxAmount, freightAmount,
            installationAmount, capitalizationValue, accumulatedDepreciation, depreciationMethod, defaultUsefulYears,
            residualRate, residualValue, totalWorkload, autoDepreciationEnabled, custodianUserId, location, nextStatus, postingStatus,
            fullyDepreciated, dimensions, remark, createdAt, LocalDateTime.now(),
            capitalizableTaxAmount, deductibleTaxAmount, otherCapitalizableAmount, costBasis, dimensionBindings);
    }
}
