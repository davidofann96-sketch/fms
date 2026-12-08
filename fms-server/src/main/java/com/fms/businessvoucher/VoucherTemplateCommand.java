package com.fms.businessvoucher;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import java.util.Map;

public record VoucherTemplateCommand(
    @NotBlank String tenantCode,
    @NotBlank String templateName,
    @Pattern(regexp = "MANUAL|BUSINESS") String templateType,
    @NotBlank String businessModule,
    @NotBlank String businessType,
    boolean defaultTemplate,
    boolean autoGenerateOnSave,
    Map<String, String> matchCondition,
    @NotEmpty Map<String, String> subjectMapping,
    Map<String, String> subjectDirectionMapping,
    Map<String, String> dimensionMapping
) {
    public VoucherTemplateCommand {
        matchCondition = Map.copyOf(matchCondition);
        subjectMapping = Map.copyOf(subjectMapping);
        subjectDirectionMapping = Map.copyOf(subjectDirectionMapping == null ? Map.of() : subjectDirectionMapping);
        dimensionMapping = Map.copyOf(dimensionMapping);
    }

    public VoucherTemplateCommand(
        String tenantCode,
        String templateName,
        String templateType,
        String businessModule,
        String businessType,
        boolean defaultTemplate,
        Map<String, String> matchCondition,
        Map<String, String> subjectMapping,
        Map<String, String> dimensionMapping
    ) {
        this(tenantCode, templateName, templateType, businessModule, businessType, defaultTemplate, false,
            matchCondition, subjectMapping, Map.of(), dimensionMapping);
    }

    public VoucherTemplateCommand(
        String tenantCode,
        String templateName,
        String templateType,
        String businessModule,
        String businessType,
        boolean defaultTemplate,
        boolean autoGenerateOnSave,
        Map<String, String> matchCondition,
        Map<String, String> subjectMapping,
        Map<String, String> dimensionMapping
    ) {
        this(tenantCode, templateName, templateType, businessModule, businessType, defaultTemplate, autoGenerateOnSave,
            matchCondition, subjectMapping, Map.of(), dimensionMapping);
    }
}
