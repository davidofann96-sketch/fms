package com.fms.businessvoucher;

import java.time.LocalDateTime;
import java.util.Map;

public record BusinessVoucherTemplate(
    long templateId,
    String tenantCode,
    String templateName,
    String templateType,
    String businessModule,
    String businessType,
    boolean defaultTemplate,
    boolean autoGenerateOnSave,
    boolean enabled,
    boolean archived,
    Map<String, String> matchCondition,
    Map<String, String> subjectMapping,
    Map<String, String> subjectDirectionMapping,
    Map<String, String> dimensionMapping,
    LocalDateTime createdAt,
    LocalDateTime updatedAt
) {
    public BusinessVoucherTemplate {
        matchCondition = Map.copyOf(matchCondition);
        subjectMapping = Map.copyOf(subjectMapping);
        subjectDirectionMapping = Map.copyOf(subjectDirectionMapping == null ? Map.of() : subjectDirectionMapping);
        dimensionMapping = Map.copyOf(dimensionMapping);
    }

    public BusinessVoucherTemplate(
        long templateId,
        String tenantCode,
        String templateName,
        String templateType,
        String businessModule,
        String businessType,
        boolean defaultTemplate,
        boolean autoGenerateOnSave,
        boolean enabled,
        boolean archived,
        Map<String, String> matchCondition,
        Map<String, String> subjectMapping,
        Map<String, String> dimensionMapping,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
    ) {
        this(templateId, tenantCode, templateName, templateType, businessModule, businessType, defaultTemplate,
            autoGenerateOnSave, enabled, archived, matchCondition, subjectMapping, Map.of(), dimensionMapping,
            createdAt, updatedAt);
    }

    public BusinessVoucherTemplate(
        long templateId,
        String tenantCode,
        String templateName,
        String templateType,
        String businessModule,
        String businessType,
        boolean defaultTemplate,
        boolean enabled,
        boolean archived,
        Map<String, String> matchCondition,
        Map<String, String> subjectMapping,
        Map<String, String> dimensionMapping,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
    ) {
        this(templateId, tenantCode, templateName, templateType, businessModule, businessType, defaultTemplate, false,
            enabled, archived, matchCondition, subjectMapping, Map.of(), dimensionMapping, createdAt, updatedAt);
    }
}
