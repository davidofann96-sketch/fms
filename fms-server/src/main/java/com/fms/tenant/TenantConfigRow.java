package com.fms.tenant;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.TreeMap;
import lombok.Getter;
import lombok.Setter;

/** 企业表组内配置记录；不包含所有者企业字段，不作为接口响应。 */
@Getter
@Setter
public class TenantConfigRow {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ObjectMapper INITIALIZATION_JSON = new ObjectMapper(
        new JsonFactory().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION))
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private Long id;
    private String accountingStandard;
    private String carryForwardMethod;
    private String configJson;
    private String initializationJson;
    private String schemaVersion;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;

    void requireValid() {
        if (!Long.valueOf(1).equals(id) || !"1".equals(schemaVersion)
            || configJson == null || initializationJson == null || createTime == null || updateTime == null) {
            throw new TenantLifecycleFenceException("企业配置缺失或版本未知");
        }
        try {
            AccountingStandard.valueOf(accountingStandard);
            CarryForwardMethod.valueOf(carryForwardMethod);
        } catch (RuntimeException invalid) { throw new TenantLifecycleFenceException("企业核算配置无效"); }
        try {
            var configuration = JSON.readTree(configJson);
            var initialization = initializationRoot();
            if (configuration == null || initialization == null || !configuration.isObject() || !initialization.isObject()) {
                throw new TenantLifecycleFenceException("企业配置必须是 JSON 对象");
            }
            initializationResult(initialization);
        } catch (IOException invalid) { throw new TenantLifecycleFenceException("企业配置 JSON 无效"); }
    }

    Long trustedInitialAdministratorUserId() {
        try {
            JsonNode root = initializationRoot();
            if (root == null || !root.isObject()) throw new TenantLifecycleFenceException("企业初始化来源无效");
            if (!root.has("result") && !root.has("trustedCreation")) return null;
            initializationResult(root);
            return root.path("trustedCreation").path("initialAdminUserId").longValue();
        } catch (IOException invalid) {
            throw new TenantLifecycleFenceException("企业初始化来源 JSON 无效");
        }
    }

    boolean matchesCreationReceipt(long tenantId, String operationId, boolean allowLegacy) {
        try {
            JsonNode root = initializationRoot();
            initializationResult(root);
            JsonNode metadata = root.path("trustedCreation");
            if (!metadata.has("operationId")) return allowLegacy;
            return tenantId == metadata.path("tenantId").longValue()
                && metadata.path("operationId").textValue().equals(operationId);
        } catch (IOException invalid) {
            throw new TenantLifecycleFenceException("企业创建回执 JSON 无效");
        }
    }

    TenantRecord toTenantRecord(TenantDirectoryRow directory) {
        if (directory == null) throw new TenantLifecycleFenceException("企业公共目录缺失");
        directory.requireConsistent();
        requireValid();
        try {
            var config = JSON.readValue(configJson, new TypeReference<LinkedHashMap<String, Object>>() { });
            TenantInitializationResult initialization = JSON.treeToValue(
                initializationResult(initializationRoot()), TenantInitializationResult.class);
            if (config == null || initialization == null) {
                throw new TenantLifecycleFenceException("企业配置内容缺失");
            }
            return new TenantRecord(directory.getTenantCode(), directory.getTenantName(), directory.getShortName(),
                AccountingStandard.valueOf(accountingStandard), CarryForwardMethod.valueOf(carryForwardMethod),
                TenantStatus.valueOf(directory.getStatus()), config, initialization,
                directory.getCreateTime(), directory.getUpdateTime());
        } catch (IOException | RuntimeException invalid) {
            if (invalid instanceof TenantLifecycleFenceException fenceFailure) throw fenceFailure;
            throw new TenantLifecycleFenceException("企业配置内容无效");
        }
    }

    private JsonNode initializationRoot() throws IOException {
        return INITIALIZATION_JSON.readTree(initializationJson);
    }

    boolean matchesInitializationSources(java.util.Map<String, Object> expected) {
        try {
            JsonNode root = initializationRoot();
            initializationResult(root);
            JsonNode actual = root.path("package_source");
            return expected.isEmpty() ? actual.isMissingNode() : actual.equals(INITIALIZATION_JSON.valueToTree(expected));
        } catch (IOException invalid) {
            throw new TenantLifecycleFenceException("企业初始化来源无效");
        }
    }

    private JsonNode initializationResult(JsonNode root) {
        if (root == null || !root.isObject()) throw new TenantLifecycleFenceException("企业初始化结果无效");
        boolean hasResult = root.has("result");
        boolean hasTrustedCreation = root.has("trustedCreation");
        if (!hasResult && !hasTrustedCreation) return root;
        boolean hasSources = root.has("package_source");
        if (!hasResult || !hasTrustedCreation || root.size() != (hasSources ? 3 : 2)
            || (hasSources && !root.get("package_source").isObject())) {
            throw new TenantLifecycleFenceException("企业可信创建身份包装无效");
        }
        JsonNode metadata = root.get("trustedCreation");
        if (!metadata.isObject() || !isPositiveId(metadata.path("initialAdminUserId"))) {
            throw new TenantLifecycleFenceException("企业初始管理员稳定身份无效");
        }
        if (metadata.size() != 1) {
            JsonNode operationId = metadata.path("operationId");
            if (metadata.size() != 3 || !isPositiveId(metadata.path("tenantId"))
                || !operationId.isTextual() || operationId.textValue().isBlank()) {
                throw new TenantLifecycleFenceException("企业创建回执归属无效");
            }
        }
        JsonNode result = root.get("result");
        if (result == null || !result.isObject()) throw new TenantLifecycleFenceException("企业初始化结果缺失");
        if (hasSources) requirePackageVersion(root.get("package_source"));
        return result;
    }

    private static void requirePackageVersion(JsonNode packageSource) {
        JsonNode receipt = packageSource.get("package_version");
        if (receipt == null) return;
        String packageId = receipt.path("package_id").textValue();
        JsonNode definitionVersion = receipt.path("definition_version");
        String sourceVersion = receipt.path("source_version").textValue();
        JsonNode componentVersions = receipt.path("component_versions");
        var components = TenantQueryModels.InitializationComponent.values();
        boolean expectsBusinessTemplates = definitionVersion.intValue() >= 2;
        if (!receipt.isObject() || receipt.size() != 4 || packageId == null || packageId.isBlank()
            || !definitionVersion.isInt() || definitionVersion.intValue() <= 0 || sourceVersion == null
            || !sourceVersion.matches("[0-9a-f]{64}")
            || !componentVersions.isArray() || componentVersions.size() != components.length + (expectsBusinessTemplates ? 2 : 1)) {
            throw new TenantLifecycleFenceException("企业初始化方案来源版本无效");
        }
        var versions = new TreeMap<String, String>();
        String previousCode = null;
        for (JsonNode item : componentVersions) {
            String code = item.path("component_code").textValue();
            String version = item.path("source_version").textValue();
            if (!item.isObject() || item.size() != 2 || code == null || code.isBlank()
                || version == null || version.isBlank() || (previousCode != null && previousCode.compareTo(code) >= 0)) {
                throw new TenantLifecycleFenceException("企业初始化方案组件来源不完整或重复");
            }
            versions.put(code, version);
            previousCode = code;
        }
        for (var code : components) {
            String version = versions.get(code.name());
            boolean common = switch (code) {
                case ADMIN_USER, PRESET_ROLES, SETTLEMENT_METHODS -> true;
                default -> false;
            };
            if (version == null || (!common && !version.equals(packageSource.path(code.name()).path("source_version").textValue()))) {
                throw new TenantLifecycleFenceException("企业初始化方案组件来源与回执不一致");
            }
        }
        String summaries = versions.get("VOUCHER_SUMMARY_PRESET");
        if (summaries == null || !summaries.equals(packageSource.path("VOUCHER_SUMMARY_PRESET").path("source_version").textValue())
            || !sourceVersion.equals(TenantCreationDigests.packageSource(packageId, definitionVersion.intValue(), versions))) {
            throw new TenantLifecycleFenceException("企业初始化方案摘要或摘要库来源与回执不一致");
        }
        if (expectsBusinessTemplates) {
            String version = versions.get("VOUCHER_MAPPING_PRESET");
            var templates = packageSource.path("VOUCHER_MAPPING_PRESET");
            if (version == null || !version.equals(templates.path("source_version").textValue())
                || !templates.path("sources").isArray() || templates.path("sources").isEmpty()) {
                throw new TenantLifecycleFenceException("企业初始化方案缺少业务凭证模板副本来源");
            }
        }
    }

    private static boolean isPositiveId(JsonNode id) {
        return id.isIntegralNumber() && id.canConvertToLong() && id.longValue() > 0;
    }
}
