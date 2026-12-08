package com.fms.tenant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantInitializationOperation.Action;
import com.fms.tenant.TenantInitializationOperation.Status;
import com.fms.tenant.TenantQueryModels.ComponentReference;
import com.fms.tenant.TenantQueryModels.InitializationComponent;
import com.fms.tenant.TenantQueryModels.ComponentSummary;
import com.fms.tenant.TenantQueryModels.InitializationState;
import java.util.Map;

/** 组件序号与服务端原回执共同定位失败，供重试写端和当前结果查询使用。 */
final class TenantInitializationFailure {
    private TenantInitializationFailure() {}

    static String sourceField(InitializationComponent component) {
        return switch (component) {
            case ACCOUNTING_PERIODS -> "openingPeriodSource";
            case AUXILIARY_TYPES -> "auxiliarySource";
            case ASSET_CATEGORIES -> "assetSource";
            case PRINT_TEMPLATES -> "printSource";
            case REPORT_TEMPLATES, REPORT_GENERATION_RULES -> "reportSource";
            case CARRY_FORWARD_RULES -> "carryForwardSource";
            case BUSINESS_VOUCHER_TEMPLATES -> "businessVoucherSource";
            case VOUCHER_SUBJECT_MAPPINGS -> "subjectMappingSource";
            case VOUCHER_AUXILIARY_MAPPINGS -> "auxiliaryMappingSource";
            case VOUCHER_RULES -> "voucherRuleSource";
            default -> null;
        };
    }

    static String failureVersion(InitializationComponent component, JsonNode source) {
        return component.name() + ":" + TenantManualInitializationService.digest(source);
    }

    enum Prerequisites { READY, BLOCKED, UNKNOWN }

    static Prerequisites prerequisites(InitializationComponent component, Map<InitializationComponent, ComponentSummary> facts,
                                       JsonNode frozenSource) {
        boolean ready = switch (component) {
            case REPORT_GENERATION_RULES -> subjectReady(facts) && succeeded(facts, InitializationComponent.REPORT_TEMPLATES);
            case REPORT_TEMPLATES, ASSET_CATEGORIES, CARRY_FORWARD_RULES, VOUCHER_SUBJECT_MAPPINGS -> subjectReady(facts);
            case VOUCHER_AUXILIARY_MAPPINGS -> subjectReady(facts) && succeeded(facts, InitializationComponent.AUXILIARY_TYPES);
            case VOUCHER_RULES -> subjectReady(facts) && succeeded(facts, InitializationComponent.VOUCHER_SUBJECT_MAPPINGS)
                && succeeded(facts, InitializationComponent.BUSINESS_VOUCHER_TEMPLATES);
            default -> true;
        };
        if (!ready) return Prerequisites.BLOCKED;
        return switch (component) {
            case VOUCHER_RULES -> voucherRuleAuxiliaryPrerequisites(facts, frozenSource);
            case VOUCHER_AUXILIARY_MAPPINGS -> auxiliaryVersionPrerequisite(facts, frozenSource);
            default -> Prerequisites.READY;
        };
    }

    private static Prerequisites voucherRuleAuxiliaryPrerequisites(Map<InitializationComponent, ComponentSummary> facts,
                                                                  JsonNode frozenSource) {
        var rules = frozenSource.path("rules");
        if (!rules.isArray() || rules.isEmpty()) return Prerequisites.UNKNOWN;
        boolean requiresAuxiliary = false;
        for (var rule : rules) {
            var mappings = rule.path("mappings");
            if (!mappings.isArray() || mappings.isEmpty()) return Prerequisites.UNKNOWN;
            for (var mapping : mappings) {
                String type = mapping.path("recordType").textValue();
                if ("AUX_MAPPING_PRESET".equals(type)) requiresAuxiliary = true;
                else if (!"SUBJECT_MAPPING_PRESET".equals(type)) return Prerequisites.UNKNOWN;
            }
        }
        if (!requiresAuxiliary) return Prerequisites.READY;
        if (!succeeded(facts, InitializationComponent.AUXILIARY_TYPES)
            || !succeeded(facts, InitializationComponent.VOUCHER_AUXILIARY_MAPPINGS)) return Prerequisites.BLOCKED;
        return auxiliaryVersionPrerequisite(facts, frozenSource);
    }

    private static Prerequisites auxiliaryVersionPrerequisite(Map<InitializationComponent, ComponentSummary> facts,
                                                             JsonNode frozenSource) {
        String expected = frozenSource.path("platformAuxiliary").path("version").textValue();
        String current = facts.get(InitializationComponent.AUXILIARY_TYPES).sourceVersion();
        String prefix = "AUXILIARY_TYPES:";
        if (!positiveLong(expected) || current == null || !current.startsWith(prefix)
            || !positiveLong(current.substring(prefix.length()))) return Prerequisites.UNKNOWN;
        return current.equals(prefix + expected) ? Prerequisites.READY : Prerequisites.BLOCKED;
    }

    private static boolean subjectReady(Map<InitializationComponent, ComponentSummary> facts) {
        return succeeded(facts, InitializationComponent.ACCOUNTING_SUBJECTS)
            && succeeded(facts, InitializationComponent.SUBJECT_YEAR_VERSION);
    }

    private static boolean succeeded(Map<InitializationComponent, ComponentSummary> facts, InitializationComponent component) {
        return facts.get(component).state() == InitializationState.SUCCEEDED;
    }

    record Reference(String actorId, String requestKey, String operationId, long resultSeq) {
        String receiptPath() {
            return "$.manualOperations.\"" + actorId + "\".\"" + requestKey + "\"";
        }
    }

    static Reference reference(JsonNode locator, ComponentReference current) {
        if (locator == null || current == null
            || !current.operationId().equals(locator.path("operationId").textValue())
            || !Long.toString(current.resultSeq()).equals(locator.path("resultSeq").textValue())) return null;
        String actor = locator.path("actorId").textValue();
        String key = locator.path("requestKey").textValue();
        if (!positiveLong(actor) || !TenantInitializationOperation.canonicalUuid(key)
            || !TenantInitializationOperation.canonicalUuid(current.operationId())) return null;
        return new Reference(actor, key, current.operationId(), current.resultSeq());
    }

    static JsonNode componentSource(InitializationComponent component, Reference original, JsonNode receipt, String sourceVersion) {
        String field = sourceField(component);
        if (field == null) return null;
        if (receipt == null || !receipt.path("rollbackConfirmed").isBoolean()
            || !receipt.path("rollbackConfirmed").booleanValue()
            || !positiveLong(receipt.path("failureAuditId").textValue())) return null;
        var source = receipt.path(field);
        if (!source.isObject() || !receipt.path("openingPeriodSource").isObject()
            || !failureVersion(component, source).equals(sourceVersion)) return null;
        String code = component.name();
        try {
            var action = TenantInitializationOperation.requireAction(receipt.path("action").textValue());
            var proof = TenantInitializationOperation.readReceipt(receipt, original.actorId(), original.requestKey(), action);
            long prior = original.resultSeq() - 1L;
            // 原失败必须推进同一组件的真实前序。待核或已成功的原键均不能提供重试资格。
            if (proof == null || proof.status() != Status.FAILED || !proof.operationId().equals(original.operationId())
                || !Long.valueOf(original.resultSeq()).equals(proof.resultSeqs().get(component))
                || prior <= 0 || !Long.toString(prior).equals(receipt.path("baseResultSeqs").path(code).textValue())) return null;
            if (action == Action.RETRY) {
                return code.equals(receipt.path("componentCode").textValue())
                    && Long.toString(prior).equals(receipt.path("expectedResultSeq").textValue()) ? source : null;
            }
            for (var selection : receipt.path("selectedComponents")) {
                if (code.equals(selection.textValue())) return source;
            }
            return null;
        } catch (BusinessException malformed) {
            return null;
        }
    }

    private static boolean positiveLong(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,18}")) return false;
        try {
            return Long.parseLong(value) > 0L;
        } catch (NumberFormatException overflow) {
            return false;
        }
    }
}
