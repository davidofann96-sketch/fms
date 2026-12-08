package com.fms.auxiliary;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.tenant.TenantLifecycleFenceException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.List;

final class AuxiliaryRuleDeletionHistory {
    private static final ObjectMapper JSON = new ObjectMapper().enable(
        DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final String FROZEN_SOURCE = "sourceSnapshot";

    private AuxiliaryRuleDeletionHistory() { }

    /** 首条冻结来源由调用方核实，历史从创建到当前规则必须完整相接。 */
    static boolean wasEverEnabled(List<AuxiliaryMapper.AuxiliaryRuleChangeRow> rows, long ruleId, String tenantCode,
        String versionCode, long latestId, ObjectNode verifiedCurrent) {
        if (rows == null || rows.isEmpty() || ruleId <= 0 || latestId <= 0 || tenantCode == null || tenantCode.isBlank()
            || versionCode == null || versionCode.isBlank() || verifiedCurrent == null) throw invalid();

        boolean enabled = false;
        long priorId = 0;
        ObjectNode prior = null;
        for (var row : rows) {
            if (row == null || row.changeId() == null || row.changeId() <= priorId || row.changeId() > latestId
                || !Long.valueOf(ruleId).equals(row.ruleId()) || !versionCode.equals(row.versionCode())
                || row.year() == null || row.year() <= 0) throw invalid();

            var after = readObject(row.afterRuleJson());
            String status = requireSnapshot(after, row, tenantCode);
            if (prior == null) {
                if (row.beforeRuleJson() != null || !"草稿".equals(status)) throw invalid();
                if (after.has(FROZEN_SOURCE)) {
                    if (!"从上一年度复制".equals(after.path("sourceType").textValue())
                        || !after.get(FROZEN_SOURCE).isObject()) throw invalid();
                    after.remove(FROZEN_SOURCE);
                }
            } else if (after.has(FROZEN_SOURCE) || !prior.equals(readObject(row.beforeRuleJson()))) {
                throw invalid();
            }

            enabled |= "启用".equals(status);
            prior = after;
            priorId = row.changeId();
        }
        if (priorId != latestId || !verifiedCurrent.equals(prior)) throw invalid();
        return enabled;
    }

    private static String requireSnapshot(ObjectNode snapshot, AuxiliaryMapper.AuxiliaryRuleChangeRow row, String tenantCode) {
        String status = snapshot.path("status").textValue();
        var year = snapshot.path("year");
        var definition = snapshot.path("ruleDefinition");
        if (!row.ruleId().toString().equals(snapshot.path("ruleId").textValue())
            || !tenantCode.equals(snapshot.path("tenantCode").textValue())
            || !row.versionCode().equals(snapshot.path("versionCode").textValue())
            || !year.isIntegralNumber() || !year.canConvertToInt() || year.intValue() != row.year()
            || status == null || !AuxiliaryRuleListQuery.STATUSES.contains(status)
            || snapshot.path("ruleName").asText("").isBlank() || !snapshot.path("ruleName").isTextual()
            || snapshot.path("sourceType").asText("").isBlank() || !snapshot.path("sourceType").isTextual()
            || row.effectiveAtIso() == null || !row.effectiveAtIso().equals(snapshot.path("updatedAt").textValue())
            || !definition.isObject()) throw invalid();

        try {
            Instant.parse(row.effectiveAtIso());
        } catch (DateTimeParseException malformed) {
            throw invalid();
        }
        AuxiliaryRuleDefinition.read(definition.toString());
        var businesses = snapshot.path("applicableBusinesses");
        if (!businesses.isArray() || businesses.isEmpty()) throw invalid();
        var seen = new HashSet<String>();
        for (JsonNode business : businesses) {
            if (!business.isTextual() || business.textValue().isBlank() || !seen.add(business.textValue())) throw invalid();
        }
        return status;
    }

    private static ObjectNode readObject(String json) {
        if (json == null) throw invalid();
        try {
            if (JSON.readTree(json) instanceof ObjectNode object) return object;
            throw invalid();
        } catch (JsonProcessingException malformed) {
            throw invalid();
        }
    }

    private static TenantLifecycleFenceException invalid() {
        return new TenantLifecycleFenceException("辅助规则启用历史无法完整核实");
    }
}
