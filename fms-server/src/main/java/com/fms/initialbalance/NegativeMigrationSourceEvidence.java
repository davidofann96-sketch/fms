package com.fms.initialbalance;

import static com.fms.initialbalance.MigrationSupplementFactAuthority.combinationCodes;
import static com.fms.initialbalance.MigrationSupplementFactAuthority.direction;
import static com.fms.initialbalance.MigrationSupplementFactAuthority.invalid;
import static com.fms.initialbalance.MigrationSupplementFactAuthority.purposeCode;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.initialbalance.MigrationSupplementFactAuthority.OriginalRow;
import com.fms.initialbalance.MigrationSupplementService.SaveRequest;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** 余额模式人工提供的原单及更正原行，仅为本次草稿的区间净额作证。 */
final class NegativeMigrationSourceEvidence {
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("999999999999.999999");
    private record SourceLine(String document, String line) { }
    private record OriginalFact(SourceLine key, SourceLine target, String kind, LocalDate date, BigDecimal functional,
                                BigDecimal original, ObjectNode evidence) { }

    private NegativeMigrationSourceEvidence() { }

    static ObjectNode verify(JsonNode provided, OriginalRow summary, ObjectNode identity, SaveRequest request,
                             BigDecimal functional, BigDecimal original) {
        if (provided == null || !provided.isObject() || provided.size() != 1 || !provided.path("rows").isArray()) {
            throw invalid("负净额须提供可核对的原单、更正原行及完整区间组成");
        }
        Set<SourceLine> components = componentKeys(summary.cell("componentKeys"));
        var aggregate = new SourceLine(identity.path("sourceObjectKey").textValue(), identity.path("sourceLineKey").textValue());
        Map<SourceLine, OriginalFact> facts = new LinkedHashMap<>();
        for (JsonNode source : provided.get("rows")) {
            OriginalFact fact = readFact(source, summary, request, original != null);
            if (aggregate.equals(fact.key()) || facts.putIfAbsent(fact.key(), fact) != null) {
                throw invalid("发生原行定位重复或与累计原行混用");
            }
        }
        if (!facts.keySet().containsAll(components)) throw invalid("原累计列明的区间发生缺少原件");

        Set<SourceLine> targets = new HashSet<>();
        Map<SourceLine, BigDecimal> reversedFunctional = new HashMap<>();
        Map<SourceLine, BigDecimal> reversedOriginal = new HashMap<>();
        var result = JSON.createObjectNode();
        var verifiedRows = result.putArray("rows");
        BigDecimal functionalSum = BigDecimal.ZERO;
        BigDecimal originalSum = BigDecimal.ZERO;
        for (OriginalFact fact : facts.values()) {
            // 跨期原单只供追溯。区间内必须按原累计列明的完整集合取数，不能按请求挑行抵销。
            boolean inRange = !fact.date().isBefore(request.rangeStart()) && !fact.date().isAfter(request.rangeEnd());
            if (inRange != components.contains(fact.key())) throw invalid("原累计组成与原件实际发生区间不一致");
            if (fact.target() != null) {
                OriginalFact target = facts.get(fact.target());
                if (!inRange || target == null || target.target() != null || target.date().isAfter(fact.date())) {
                    throw invalid("更正记录无法追溯到所指的有效原单行及其实际发生日");
                }
                if ("REVERSAL".equals(fact.kind()) || "RED_LETTER".equals(fact.kind())) {
                    // 同一原单可分次冲回，但所提交的冲回行不能合计超过该原行实际金额。
                    checkReversedAmount(reversedFunctional, target.key(), target.functional(), fact.functional());
                    if (original != null) checkReversedAmount(reversedOriginal, target.key(), target.original(), fact.original());
                }
                targets.add(fact.target());
            }
            if (inRange) {
                functionalSum = functionalSum.add(fact.functional());
                if (original != null) originalSum = originalSum.add(fact.original());
            }
            verifiedRows.add(fact.evidence().put("counted", inRange));
        }
        if (targets.isEmpty() || facts.keySet().stream().anyMatch(key -> !components.contains(key) && !targets.contains(key))) {
            throw invalid("缺少实际更正，或存在不能归属本次累计的原件");
        }
        if (functionalSum.compareTo(functional) != 0 || original != null && originalSum.compareTo(original) != 0) {
            throw invalid("区间发生原件复算净额与本次原累计不符");
        }
        result.put("functionalNet", functionalSum.toPlainString());
        if (original != null) result.put("originalNet", originalSum.toPlainString());
        return result;
    }

    private static void checkReversedAmount(Map<SourceLine, BigDecimal> reversed, SourceLine key, BigDecimal gross, BigDecimal change) {
        if (change.signum() > 0 || reversed.merge(key, change.negate(), BigDecimal::add).compareTo(gross) > 0) {
            throw invalid("原行红字或冲回方向不符，或合计超过所指原单行金额");
        }
    }

    private static Set<SourceLine> componentKeys(String raw) {
        JsonNode keys;
        try {
            keys = JSON.readTree(raw);
        } catch (JsonProcessingException ex) {
            throw invalid("原累计的组成须列出原单据及行定位");
        }
        if (keys == null || !keys.isArray() || keys.isEmpty()) throw invalid("原累计缺少区间组成");
        Set<SourceLine> result = new HashSet<>();
        for (JsonNode key : keys) {
            if (!key.isArray() || key.size() != 2 || !key.get(0).isTextual() || !key.get(1).isTextual()
                || !result.add(new SourceLine(locator(key.get(0).textValue()), locator(key.get(1).textValue())))) {
                throw invalid("原累计的组成定位无效或重复");
            }
        }
        return result;
    }

    private static OriginalFact readFact(JsonNode source, OriginalRow summary, SaveRequest request, boolean hasOriginalAmount) {
        if (!source.isObject() || source.size() != 2) throw invalid("请用原文及列对应关系提供发生依据");
        var row = new OriginalRow(source);
        var proof = JSON.createObjectNode();
        for (String field : Set.of("sourceNamespace", "sourceLedgerKey")) {
            String value = row.cell(field);
            row.equal(value, summary.checkedCell(field), field);
            proof.put(field, value);
        }
        var key = new SourceLine(locator(row.cell("sourceObjectKey")), locator(row.cell("sourceLineKey")));
        String kind = switch (row.cell("recordType")) {
            case "ORIGINAL", "原单" -> "ORIGINAL";
            case "RED_LETTER", "红字" -> "RED_LETTER";
            case "REVERSAL", "冲回", "冲销" -> "REVERSAL";
            case "CORRECTION", "更正" -> "CORRECTION";
            default -> throw invalid("原件未提供可识别的原单或更正类型");
        };
        if (!Set.of("EFFECTIVE", "生效", "已生效", "已记账").contains(row.cell("recordStatus"))) {
            throw invalid("仅可采用原系统已生效的记录");
        }
        LocalDate date;
        try {
            date = LocalDate.parse(row.cell("postingDate"));
        } catch (DateTimeParseException ex) {
            throw invalid("无法从原件核实实际发生日期");
        }
        row.equal(purposeCode(row.cell("purpose")), request.purpose(), "用途");
        row.equal(row.cell("metricCode"), request.metricCode(), "指标");
        row.equal(direction(row.cell("direction")), request.direction(), "方向");
        row.equal(row.cell("functionalCurrency"), request.functionalCurrency(), "本币");
        row.equal(row.cell("objectCode"), summary.checkedCell("objectCode"), "对象");
        var expectedCombination = summary.mapped("combination") ? combinationCodes(summary.checkedCell("combination")) : Map.of();
        var actualCombination = row.mapped("combination") ? combinationCodes(row.cell("combination")) : Map.of();
        if (!actualCombination.equals(expectedCombination)) throw invalid("发生原行与累计原行的辅助组合不一致");
        if (request.originalCurrency() != null) row.equal(row.cell("originalCurrency"), request.originalCurrency(), "原币");
        else requireBlankIfMapped(row, "originalCurrency");
        var functional = amount(row.cell("functionalAmount"));
        BigDecimal original = null;
        if (hasOriginalAmount) original = amount(row.cell("originalAmount"));
        else requireBlankIfMapped(row, "originalAmount");

        SourceLine target = null;
        if ("ORIGINAL".equals(kind)) {
            if (functional.signum() < 0 || original != null && original.signum() < 0) {
                throw invalid("负发生必须能从有效更正原件追溯到原单");
            }
            if (row.mapped("originalObjectKey") != row.mapped("originalLineKey")) throw invalid("所指原单定位不完整");
            requireBlankIfMapped(row, "originalObjectKey");
            requireBlankIfMapped(row, "originalLineKey");
        } else {
            target = new SourceLine(locator(row.cell("originalObjectKey")), locator(row.cell("originalLineKey")));
            proof.put("originalObjectKey", target.document()).put("originalLineKey", target.line());
        }
        proof.put("sourceObjectKey", key.document()).put("sourceLineKey", key.line()).put("recordType", kind)
            .put("recordStatus", "EFFECTIVE").put("postingDate", date.toString()).put("functionalAmount", functional.toPlainString());
        if (original != null) proof.put("originalAmount", original.toPlainString());
        row.finish(proof);
        return new OriginalFact(key, target, kind, date, functional, original, proof);
    }

    private static void requireBlankIfMapped(OriginalRow row, String field) {
        if (row.mapped(field) && !row.cell(field).isEmpty()) throw invalid("原件含与本累计不符的 " + field);
    }

    private static String locator(String value) {
        if (value.isBlank() || !value.equals(value.strip()) || value.length() > 256 || value.chars().anyMatch(Character::isISOControl)) {
            throw invalid("发生原件缺少明确单据或行定位");
        }
        return value;
    }

    private static BigDecimal amount(String raw) {
        if (raw.length() > 64 || !raw.matches("[+-]?[0-9]+(?:\\.[0-9]+)?")) throw invalid("发生原行缺少精确金额");
        BigDecimal value = new BigDecimal(raw);
        if (value.stripTrailingZeros().scale() > 6 || value.abs().compareTo(MAX_AMOUNT) > 0) {
            throw invalid("发生原行金额超过六位精度或可受理范围");
        }
        return value;
    }
}
