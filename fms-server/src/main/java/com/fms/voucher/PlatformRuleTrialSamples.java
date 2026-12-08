package com.fms.voucher;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.AccountingStandard;
import com.fms.voucher.AccountingRulePresetSources.CarryForwardBinding;
import com.fms.voucher.AccountingRuleTrial.Side;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** 仅供平台发布解释器使用的隔离登记样例，不提供任何企业事件受理身份。 */
@Component
final class PlatformRuleTrialSamples {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    enum PriorStage { NOT_REQUIRED, COMPLETE, MISSING }
    enum Outcome { BALANCED, ZERO_EFFECT, MISSING_PRIOR_STAGE }

    record Sample(String code, int versionNo, String sha256, String templateCode, int month, String currencyCode,
                  Side sourceDirection, BigDecimal amount, PriorStage priorStage, Outcome outcome,
                  Side closeDirection, String profitCode, String distributionCode, String distributionRoot, String sourceSubjectCode,
                  String stageKey, String carryMethod, String sourceKind, Map<String, String> auxiliaryValues) { }

    List<Sample> require(AccountingEventTypeCatalog.PeriodForwardVersion event, CarryForwardBinding binding) {
        JsonNode catalog = catalog();
        if (!Long.toString(event.eventTypeId()).equals(catalog.path("eventTypeId").textValue())
            || !Long.toString(event.typeVersionId()).equals(catalog.path("typeVersionId").textValue())
            || !catalog.path("eventVersionNo").isIntegralNumber() || catalog.path("eventVersionNo").intValue() != 1
            || !"CNY".equals(catalog.path("currencyCode").textValue())
            || !catalog.path("registrations").isArray() || !catalog.path("cases").isArray()) throw unavailable();
        // 样例按候选准则和用途选取。两种准则的本年利润及利润分配科目各自核对，避免借用另一准则的试算结果。
        JsonNode selected = registration(catalog.path("registrations"), binding);
        String templateCode = requiredText(selected, "templateCode");
        String profit = requiredText(selected, "profitCode");
        boolean distributes = "profit".equals(binding.ruleType());
        String distributionRoot = distributes ? requiredText(selected, "distributionCode") : null;
        String distribution = distributes ? binding.targetAccount() : null;
        // 08以来源范围码6识别收入和费用，样例科目只用于在确切公共科目版中验证这个范围。
        String expectedSource = distributes ? profit : "6";
        if (!profit.equals(binding.standard() == AccountingStandard.small ? "3103" : "4103")
            || !expectedSource.equals(binding.sourceAccount())
            || distributes && (!PlatformAccountingMappingDefinition.distributionRoot(binding.standard()).equals(distributionRoot)
                || distribution == null || !distribution.matches("[0-9]{4}(?:[0-9]{2}){0,3}") || profit.equals(distribution))
            || !distributes && !profit.equals(binding.targetAccount())
            || !("expense".equals(binding.ruleType()) ? "贷转借" : "借转贷").equals(binding.direction())) {
            throw new BusinessException(52033, "结转规则的准则、来源、目标或方向与登记样例用途不一致", HttpStatus.CONFLICT);
        }
        List<Sample> samples = new ArrayList<>();
        Set<String> branches = new HashSet<>();
        for (JsonNode row : catalog.path("cases")) {
            if (!binding.ruleType().equals(row.path("ruleType").textValue())) continue;
            String branch = requiredText(row, "code");
            if (!branches.add(branch)) throw unavailable();
            samples.add(sample(catalog, selected, row, branch, templateCode, profit, distribution, distributionRoot));
        }
        Set<String> required = distributes ? Set.of("PROFIT", "LOSS", "ZERO", "MISSING_PRIOR")
            : Set.of("NON_ZERO", "ZERO");
        if (!branches.equals(required)) throw unavailable();
        return List.copyOf(samples);
    }

    private static Sample sample(JsonNode catalog, JsonNode registration, JsonNode row, String branch,
                                 String templateCode, String profit, String distribution, String distributionRoot) {
        JsonNode version = row.path("versionNo");
        JsonNode month = row.path("month");
        String amount = requiredText(row, "amount");
        if (!version.isIntegralNumber() || !version.canConvertToInt() || version.intValue() <= 0
            || !month.isIntegralNumber() || month.intValue() != 12
            || !amount.matches("(?:0|[1-9][0-9]{0,11})\\.[0-9]{6}")) throw unavailable();
        // 指纹覆盖模板登记、样例原文及事件版。登记或原额改变后，旧试算结果无法用于本次发布。
        var evidence = JSON.createObjectNode();
        evidence.set("registration", registration);
        evidence.set("case", row);
        evidence.set("eventTypeId", catalog.path("eventTypeId"));
        evidence.set("typeVersionId", catalog.path("typeVersionId"));
        evidence.set("eventVersionNo", catalog.path("eventVersionNo"));
        evidence.set("currencyCode", catalog.path("currencyCode"));
        evidence.set("sourceKind", catalog.path("sourceKind"));
        evidence.set("auxiliaryValues", catalog.path("auxiliaryValues"));
        // 根本身作末级时沿用原登记摘要。选择下级时，样例证明额外绑定实际选中的科目。
        if (distributionRoot != null && !distributionRoot.equals(distribution)) {
            evidence.put("boundDistributionCode", distribution);
        }
        try {
            Side sourceSide = Side.valueOf(requiredText(row, "sourceDirection"));
            Side closeSide = Side.valueOf(requiredText(row, "closeDirection"));
            PriorStage prior = PriorStage.valueOf(requiredText(row, "priorStage"));
            Outcome outcome = Outcome.valueOf(requiredText(row, "result"));
            BigDecimal exactAmount = new BigDecimal(amount);
            if (sourceSide == closeSide || (exactAmount.signum() == 0) != (outcome == Outcome.ZERO_EFFECT)
                || (prior == PriorStage.MISSING) != (outcome == Outcome.MISSING_PRIOR_STAGE)) throw unavailable();
            return new Sample(templateCode + "-" + branch, version.intValue(),
                AccountingRulePresetSources.trialDefinitionDigest(evidence), templateCode, month.intValue(),
                catalog.path("currencyCode").textValue(),
                sourceSide, exactAmount, prior, outcome, closeSide, profit, distribution, distributionRoot,
                requiredText(registration, "sourceSubjectCode"), requiredText(registration, "stageKey"),
                requiredText(registration, "carryMethod"), requiredText(catalog, "sourceKind"),
                isolatedAuxiliaryValues(catalog.path("auxiliaryValues")));
        } catch (IllegalArgumentException invalid) {
            throw unavailable();
        }
    }

    private static Map<String, String> isolatedAuxiliaryValues(JsonNode values) {
        if (!values.isObject()) throw unavailable();
        var result = new LinkedHashMap<String, String>();
        values.fields().forEachRemaining(entry -> {
            String key = entry.getValue().textValue();
            if (entry.getKey().isBlank() || key == null || !key.startsWith("TRIAL-")) throw unavailable();
            result.put(entry.getKey(), key);
        });
        // 这些键只代表登记样例中的组合成员。有效维度身份仍由发布事务内的05版本核定。
        return Map.copyOf(result);
    }

    private static JsonNode registration(JsonNode registrations, CarryForwardBinding binding) {
        if (binding == null || binding.standard() == null || binding.ruleType() == null) throw unavailable();
        JsonNode found = null;
        for (JsonNode item : registrations) {
            if (!binding.standard().name().equals(item.path("standard").textValue())
                || !binding.ruleType().equals(item.path("ruleType").textValue())) continue;
            if (found != null) throw unavailable();
            found = item;
        }
        if (found == null) throw unavailable();
        return found;
    }

    private static JsonNode catalog() {
        var resource = new ClassPathResource("accounting/platform-rule-trial-samples.json");
        try (var stream = resource.getInputStream()) {
            JsonNode catalog = JSON.readTree(stream);
            if (catalog == null || !catalog.isObject()) throw unavailable();
            return catalog;
        } catch (IOException invalid) {
            throw unavailable();
        }
    }

    private static String requiredText(JsonNode row, String field) {
        String value = row.path(field).textValue();
        if (value == null || value.isBlank()) throw unavailable();
        return value;
    }

    private static BusinessException unavailable() {
        return new BusinessException(1090, "平台期间规则登记样例缺失、重复或无法核实", HttpStatus.SERVICE_UNAVAILABLE);
    }
}
