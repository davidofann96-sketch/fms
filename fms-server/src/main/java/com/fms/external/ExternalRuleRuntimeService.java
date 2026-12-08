package com.fms.external;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

@Service
class ExternalRuleRuntimeService {
    private final ExternalDocumentTypeService documentTypes;
    private final ExternalRuleVersionService ruleVersions;

    ExternalRuleRuntimeService(
        ExternalDocumentTypeService documentTypes,
        ExternalRuleVersionService ruleVersions
    ) {
        this.documentTypes = documentTypes;
        this.ruleVersions = ruleVersions;
    }

    ExternalRuleExecutionPlan validateAndResolve(
        String tenantCode,
        String sourceCode,
        ExternalDocumentRequest request
    ) {
        if (request == null || request.documentType() == null || request.documentType().isBlank()) {
            throw new IllegalArgumentException("单据类型不能为空");
        }
        int schemaVersion = request.schemaVersion() == null ? 1 : request.schemaVersion();
        ExternalDocumentTypeDefinition type = documentTypes.find(
            tenantCode, request.documentType().trim(), schemaVersion
        ).orElseThrow(() -> new IllegalArgumentException("单据类型或字段模型版本不存在"));
        Map<String, Object> customFields = request.customFields() == null
            ? Map.of()
            : request.customFields();
        ExternalDocumentSchemaValidator schemaValidator = new ExternalDocumentSchemaValidator();
        if (type.systemTemplate()) {
            if (!customFields.isEmpty()) {
                throw new IllegalArgumentException("字段 " + customFields.keySet().iterator().next() + " 未登记字段");
            }
        } else {
            schemaValidator.validateHeader(type, customFields);
        }
        schemaValidator.validateDetails(type, request.details());

        if ("REFERENCE_ONLY".equals(type.accountingImpact())) {
            // 参考类单据仍须通过已发布的类型和字段模型校验，但不需要规则
            // 或科目映射；命令服务会保存业务版本，不创建凭证。
            return new ExternalRuleExecutionPlan(null, null);
        }
        ExternalRuleVersion version = ruleVersions.resolve(
            tenantCode,
            sourceCode,
            request.documentType().trim(),
            request.bizDate(),
            conditionPayload(request)
        );
        validateGroupByFields(type, version.entries());
        ExternalMappingRule accountingRule = new ExternalMappingRule(
            version.versionId(),
            tenantCode,
            version.documentType(),
            "规则 " + version.stableRuleId() + " V" + version.version(),
            "记账凭证",
            request.bizDate().getYear(),
            version.priority(),
            true,
            version.entries()
        );
        return new ExternalRuleExecutionPlan(version, accountingRule);
    }

    ExternalRuleExecutionPlan validateAndResolveIfConfigured(
        String tenantCode,
        String sourceCode,
        ExternalDocumentRequest request
    ) {
        return validateAndResolve(tenantCode, sourceCode, request);
    }

    private Map<String, Object> conditionPayload(ExternalDocumentRequest request) {
        Map<String, Object> payload = new LinkedHashMap<>();
        putIfPresent(payload, "source_no", request.sourceNo());
        putIfPresent(payload, "doc_type", request.documentType());
        putIfPresent(payload, "biz_date", request.bizDate());
        putIfPresent(payload, "currency", request.currency());
        putIfPresent(payload, "amount", request.amount());
        putIfPresent(payload, "tax_amount", request.taxAmount());
        putIfPresent(payload, "summary", request.summary());
        payload.putAll(request.customFields());
        return Map.copyOf(payload);
    }

    private void putIfPresent(Map<String, Object> payload, String name, Object value) {
        if (value != null) payload.put(name, value);
    }

    private void validateGroupByFields(
        ExternalDocumentTypeDefinition type,
        List<ExternalMappingEntry> entries
    ) {
        if (entries == null) return;
        for (ExternalMappingEntry entry : entries) {
            if (ExternalRuleAggregation.from(entry.aggregation()) != ExternalRuleAggregation.GROUP_BY_ITEM) {
                continue;
            }
            String groupBy = normalizeGroupBy(entry.groupBy());
            if ("item_code".equals(groupBy) || "item_name".equals(groupBy)) continue;
            boolean registeredLineField = type.fields().stream()
                .anyMatch(field -> field.scope() == ExternalDocumentFieldScope.LINE
                    && field.name().equals(groupBy));
            if (!registeredLineField) {
                throw new IllegalArgumentException("分组字段必须是已登记的明细字段: " + groupBy);
            }
        }
    }

    private String normalizeGroupBy(String groupBy) {
        if (groupBy == null || groupBy.isBlank()) {
            throw new IllegalArgumentException("按分组聚合必须指定明细字段");
        }
        return switch (groupBy.trim()) {
            case "itemCode" -> "item_code";
            case "itemName" -> "item_name";
            default -> groupBy.trim();
        };
    }
}
