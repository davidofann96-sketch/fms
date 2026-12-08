package com.fms.asset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.tenant.TenantLifecycleFenceException;
import java.math.BigDecimal;
import java.math.RoundingMode;

final class FixedAssetCostBasis {
    private static final ObjectMapper JSON = new ObjectMapper();

    private FixedAssetCostBasis() {}

    static BigDecimal confirm(BigDecimal exact) {
        return exact.setScale(6, RoundingMode.HALF_UP);
    }

    static ObjectNode source(String action, Long operator, String requestId) {
        var source = JSON.createObjectNode().put("action", action).put("requestId", requestId);
        if (operator != null) source.put("operatorUserId", Long.toString(operator));
        return source;
    }

    static JsonNode from(FixedAssetCommand command, ObjectNode source, BigDecimal capitalizableTax,
        BigDecimal deductibleTax, BigDecimal other, BigDecimal rate, BigDecimal exactCost, BigDecimal cost,
        BigDecimal exactResidual, BigDecimal residual) {
        var basis = JSON.createObjectNode().put("formatVersion", 1).put("ruleVersion", "asset-cost.v1");
        basis.set("source", source);
        basis.putObject("inputs")
            .put("originalValue", command.originalValue().toPlainString())
            .put("taxAmount", command.taxAmount().toPlainString())
            .put("capitalizableTaxAmount", capitalizableTax.toPlainString())
            .put("deductibleTaxAmount", deductibleTax.toPlainString())
            .put("freightAmount", command.freightAmount().toPlainString())
            .put("installationAmount", command.installationAmount().toPlainString())
            .put("otherCapitalizableAmount", other.toPlainString())
            .put("residualRate", rate.toPlainString());
        projection(basis.putObject("cost"), "originalValue + capitalizableTaxAmount + freightAmount + installationAmount + otherCapitalizableAmount",
            exactCost, cost);
        projection(basis.putObject("residual"), "cost.confirmed * residualRate / 100", exactResidual, residual);
        return basis;
    }

    private static void projection(ObjectNode node, String expression, BigDecimal exact, BigDecimal confirmed) {
        node.put("expression", expression).put("exact", exact.toPlainString()).put("confirmed", confirmed.toPlainString())
            .put("difference", confirmed.subtract(exact).toPlainString());
    }

    static BigDecimal amount(JsonNode basis, String field) {
        if (basis == null) return null;
        var value = basis.path("inputs").path(field);
        if (basis.path("formatVersion").asInt() != 1 || !"asset-cost.v1".equals(basis.path("ruleVersion").textValue())
            || !value.isTextual()) throw invalid();
        try {
            var amount = new BigDecimal(value.textValue());
            if (amount.signum() < 0) throw invalid();
            return amount;
        } catch (NumberFormatException invalid) {
            throw invalid();
        }
    }

    static JsonNode read(String raw) {
        if (raw == null) return null;
        try {
            var node = JSON.readTree(raw);
            if (node == null || !node.isObject()) throw invalid();
            return node;
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw invalid();
        }
    }

    private static TenantLifecycleFenceException invalid() {
        return new TenantLifecycleFenceException("资产卡片成本依据无法核实");
    }
}
