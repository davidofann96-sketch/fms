package com.fms.businessvoucher;

import java.time.LocalDateTime;
import java.util.Map;

public record VoucherGenerationSnapshot(
    long snapshotId,
    String tenantCode,
    long voucherId,
    long templateId,
    String templateName,
    String businessType,
    long businessId,
    Map<String, String> matchCondition,
    Map<String, String> subjectMapping,
    Map<String, String> subjectDirectionMapping,
    Map<String, String> dimensionMapping,
    Map<String, String> businessData,
    LocalDateTime createdAt,
    TemplateVersionRef templateVersion
) {
    public VoucherGenerationSnapshot {
        matchCondition = Map.copyOf(matchCondition);
        subjectMapping = Map.copyOf(subjectMapping);
        subjectDirectionMapping = Map.copyOf(subjectDirectionMapping == null ? Map.of() : subjectDirectionMapping);
        dimensionMapping = Map.copyOf(dimensionMapping);
        businessData = Map.copyOf(businessData);
    }

    public VoucherGenerationSnapshot(long snapshotId, String tenantCode, long voucherId, long templateId,
        String templateName, String businessType, long businessId, Map<String, String> matchCondition,
        Map<String, String> subjectMapping, Map<String, String> subjectDirectionMapping,
        Map<String, String> dimensionMapping, Map<String, String> businessData, LocalDateTime createdAt) {
        this(snapshotId, tenantCode, voucherId, templateId, templateName, businessType, businessId,
            matchCondition, subjectMapping, subjectDirectionMapping, dimensionMapping, businessData, createdAt, null);
    }

    public VoucherGenerationSnapshot(
        long snapshotId,
        String tenantCode,
        long voucherId,
        long templateId,
        String templateName,
        String businessType,
        long businessId,
        Map<String, String> matchCondition,
        Map<String, String> subjectMapping,
        Map<String, String> dimensionMapping,
        Map<String, String> businessData,
        LocalDateTime createdAt
    ) {
        this(snapshotId, tenantCode, voucherId, templateId, templateName, businessType, businessId,
            matchCondition, subjectMapping, Map.of(), dimensionMapping, businessData, createdAt);
    }

    public record TemplateVersionRef(String sourceKind, String historyId, String versionNo,
        VoucherTemplateChangeLog.SourcePreset sourcePreset) { }
}
