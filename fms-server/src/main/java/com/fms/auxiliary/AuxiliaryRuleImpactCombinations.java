package com.fms.auxiliary;

import com.fms.auxiliary.AuxiliaryMapper.RuleImpactCombinationRow;
import com.fms.auxiliary.AuxiliaryRuleImpactItemResponse.MissingCombination;
import com.fms.auxiliary.AuxiliaryRuleImpactItemResponse.Source;
import com.fms.tenant.TenantLifecycleFenceException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 用完整原组合检查维度，旧平面明细不会被当作缺维度证据。 */
final class AuxiliaryRuleImpactCombinations {
    private record Owner(String subjectCode, String periodId, String entryId) { }

    record Assessment(List<MissingCombination> missingByCombination, List<String> tooMany) { }

    private final Map<Owner, List<RuleImpactCombinationRow>> rows = new LinkedHashMap<>();

    AuxiliaryRuleImpactCombinations(List<RuleImpactCombinationRow> input) {
        for (var row : input) {
            if (row == null || row.subjectCode() == null || row.periodId() == null) {
                throw new TenantLifecycleFenceException("辅助规则影响组合缺少原对象身份");
            }
            var owner = new Owner(row.subjectCode(), row.periodId(), row.entryId());
            rows.computeIfAbsent(owner, ignored -> new ArrayList<>()).add(row);
        }
    }

    Assessment assess(Source source, List<AuxiliaryRuleDefinition.Dimension> requirements, boolean initial) {
        var facts = rows.get(new Owner(source.subjectCode(), source.periodId(), source.entryId()));
        if (facts == null) return null;
        var combinations = verifiedCombinations(facts, initial);
        if (combinations == null) return null;
        return assessKnown(combinations, requirements, initial);
    }

    static Assessment assessKnown(List<Map<String, String>> combinations,
        List<AuxiliaryRuleDefinition.Dimension> requirements, boolean initial) {
        var required = requirements.stream().filter(AuxiliaryRuleDefinition.Dimension::required)
            .map(AuxiliaryRuleDefinition.Dimension::dimTypeId).toList();
        List<MissingCombination> missing = new ArrayList<>();
        for (int index = 0; index < combinations.size(); index++) {
            var values = combinations.get(index);
            var missingDimensions = required.stream().filter(id -> !values.containsKey(id)).toList();
            if (!missingDimensions.isEmpty()) missing.add(new MissingCombination(index + 1, missingDimensions));
        }
        List<String> tooMany = new ArrayList<>();
        for (var dimension : requirements) {
            String id = dimension.dimTypeId();
            if (!initial && !dimension.multiValue() && combinations.stream().map(values -> values.get(id))
                .filter(java.util.Objects::nonNull).distinct().limit(2).count() > 1) {
                tooMany.add(id);
            }
        }
        return new Assessment(List.copyOf(missing), List.copyOf(tooMany));
    }

    private static List<Map<String, String>> verifiedCombinations(List<RuleImpactCombinationRow> facts, boolean initial) {
        var groups = new LinkedHashMap<Integer, List<RuleImpactCombinationRow>>();
        for (var row : facts) groups.computeIfAbsent(row.ordinal(), ignored -> new ArrayList<>()).add(row);

        var original = facts.getFirst();
        var originalDebit = original.originalDebit();
        var originalCredit = original.originalCredit();
        if (originalDebit == null || originalCredit == null || originalDebit.signum() != 0 && originalCredit.signum() != 0
            || initial && (originalDebit.signum() < 0 || originalCredit.signum() != 0)) return null;
        var keys = new HashSet<String>();
        List<Map<String, String>> combinations = new ArrayList<>();
        BigDecimal debit = BigDecimal.ZERO;
        BigDecimal credit = BigDecimal.ZERO;
        for (var group : groups.values()) {
            var head = group.getFirst();
            if (!Integer.valueOf(combinations.size() + 1).equals(head.ordinal()) || head.combinationKey() == null
                || !keys.add(head.combinationKey()) || !sameAllocationSign(originalDebit, head.groupDebit())
                || !sameAllocationSign(originalCredit, head.groupCredit())) return null;

            Map<String, String> values = new LinkedHashMap<>();
            for (var row : group) {
                if (!head.combinationKey().equals(row.combinationKey()) || !matches(head.groupDebit(), row.groupDebit())
                    || !matches(head.groupCredit(), row.groupCredit()) || !matches(original.originalDebit(), row.originalDebit())
                    || !matches(original.originalCredit(), row.originalCredit())) return null;
                if (row.dimTypeId() == null) {
                    if (group.size() != 1 || row.valueId() != null) return null;
                } else if (row.dimTypeId().isBlank() || row.valueId() == null || row.valueId() <= 0
                    || values.putIfAbsent(row.dimTypeId(), row.valueId().toString()) != null) {
                    return null;
                }
            }
            if (!head.combinationKey().equals(AuxiliaryService.voucherCombinationKey(values))) return null;
            combinations.add(values);
            debit = debit.add(head.groupDebit());
            credit = credit.add(head.groupCredit());
        }
        return matches(debit, original.originalDebit()) && matches(credit, original.originalCredit()) ? combinations : null;
    }

    private static boolean sameAllocationSign(BigDecimal original, BigDecimal allocated) {
        return allocated != null && (allocated.signum() == 0 || allocated.signum() == original.signum());
    }

    private static boolean matches(BigDecimal left, BigDecimal right) {
        return left != null && right != null && left.compareTo(right) == 0;
    }
}
