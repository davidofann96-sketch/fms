package com.fms.asset;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

public record FixedAssetCommand(
    @NotBlank String tenantCode,
    String assetCode,
    @NotBlank String assetName,
    @NotBlank String categoryCode,
    String specification,
    String manufacturer,
    String factoryNumber,
    @NotNull LocalDate purchaseDate,
    @NotNull LocalDate capitalizationDate,
    @NotNull BigDecimal originalValue,
    BigDecimal taxAmount,
    BigDecimal freightAmount,
    BigDecimal installationAmount,
    String depreciationMethod,
    int defaultUsefulYears,
    BigDecimal residualRate,
    BigDecimal totalWorkload,
    Boolean autoDepreciationEnabled,
    Long custodianUserId,
    String location,
    @NotBlank String status,
    Map<String, String> dimensions,
    String remark,
    BigDecimal capitalizableTaxAmount,
    BigDecimal deductibleTaxAmount,
    BigDecimal otherCapitalizableAmount
) {
    public FixedAssetCommand {
        assetCode = assetCode == null ? "" : assetCode.trim();
        specification = value(specification);
        manufacturer = value(manufacturer);
        factoryNumber = value(factoryNumber);
        depreciationMethod = value(depreciationMethod);
        location = value(location);
        if (dimensions != null) dimensions = Map.copyOf(dimensions);
        remark = value(remark);
        taxAmount = amount(taxAmount);
        freightAmount = amount(freightAmount);
        installationAmount = amount(installationAmount);
        autoDepreciationEnabled = autoDepreciationEnabled == null ? Boolean.TRUE : autoDepreciationEnabled;
    }

    public FixedAssetCommand(
        String tenantCode, String assetCode, String assetName, String categoryCode, String specification,
        String manufacturer, String factoryNumber, LocalDate purchaseDate, LocalDate capitalizationDate,
        BigDecimal originalValue, BigDecimal taxAmount, BigDecimal freightAmount, BigDecimal installationAmount,
        String depreciationMethod, int defaultUsefulYears, BigDecimal residualRate, BigDecimal totalWorkload,
        Boolean autoDepreciationEnabled, Long custodianUserId, String location, String status, Map<String, String> dimensions, String remark
    ) {
        this(tenantCode, assetCode, assetName, categoryCode, specification, manufacturer, factoryNumber,
            purchaseDate, capitalizationDate, originalValue, taxAmount, freightAmount, installationAmount,
            depreciationMethod, defaultUsefulYears, residualRate, totalWorkload, autoDepreciationEnabled,
            custodianUserId, location, status, dimensions, remark, null, null, null);
    }

    public FixedAssetCommand(
        String tenantCode, String assetCode, String assetName, String categoryCode, String specification,
        String manufacturer, String factoryNumber, LocalDate purchaseDate, LocalDate capitalizationDate,
        BigDecimal originalValue, BigDecimal taxAmount, BigDecimal freightAmount, BigDecimal installationAmount,
        String depreciationMethod, int defaultUsefulYears, BigDecimal residualRate, BigDecimal totalWorkload,
        Long custodianUserId, String location, String status, Map<String, String> dimensions, String remark
    ) {
        this(tenantCode, assetCode, assetName, categoryCode, specification, manufacturer, factoryNumber,
            purchaseDate, capitalizationDate, originalValue, taxAmount, freightAmount, installationAmount,
            depreciationMethod, defaultUsefulYears, residualRate, totalWorkload, Boolean.TRUE,
            custodianUserId, location, status, dimensions, remark);
    }

    public FixedAssetCommand withDimensions(Map<String, String> nextDimensions) {
        return new FixedAssetCommand(
            tenantCode, assetCode, assetName, categoryCode, specification, manufacturer, factoryNumber,
            purchaseDate, capitalizationDate, originalValue, taxAmount, freightAmount, installationAmount,
            depreciationMethod, defaultUsefulYears, residualRate, totalWorkload, autoDepreciationEnabled,
            custodianUserId, location, status, nextDimensions, remark, capitalizableTaxAmount, deductibleTaxAmount, otherCapitalizableAmount
        );
    }

    private static String value(String value) {
        return value == null ? "" : value.trim();
    }

    private static BigDecimal amount(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
