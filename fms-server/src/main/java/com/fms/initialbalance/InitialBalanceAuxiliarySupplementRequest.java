package com.fms.initialbalance;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** 期初补录只接收原对象身份、前序与完整辅助组合。 */
public record InitialBalanceAuxiliarySupplementRequest(String tenantCode, String reason, List<Target> targets) {
    public InitialBalanceAuxiliarySupplementRequest {
        if (!validText(tenantCode) || !validText(reason) || reason.codePointCount(0, reason.length()) > 1024
            || targets == null || targets.isEmpty() || targets.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("期初辅助维度补录须提供企业、原因和完整目标");
        }
        targets = List.copyOf(targets);
        var keys = new HashSet<ObjectKey>();
        for (var target : targets) {
            if (!keys.add(new ObjectKey(target.year(), target.periodId(), target.subjectCode()))) {
                throw new IllegalArgumentException("期初辅助维度补录目标不能重复");
            }
        }
    }

    private record ObjectKey(int year, String periodId, String subjectCode) { }

    public record Target(int year, String periodId, String subjectCode, String stableSubjectId, String expectedState,
        List<InitialBalanceCombination.Input> combinations) {
        public Target {
            if (year <= 0 || year > 9999 || !validText(periodId) || !validText(subjectCode)
                || !positiveId(stableSubjectId) || expectedState == null || !expectedState.matches("[0-9a-f]{64}")
                || combinations == null || combinations.isEmpty()) {
                throw new IllegalArgumentException("期初补录须提供原期间、科目、前序和完整组合");
            }
            combinations = combinations.stream().map(group -> {
                if (group == null || group.items() == null || group.items().stream().anyMatch(Objects::isNull)) {
                    throw new IllegalArgumentException("期初补录组合值无效");
                }
                return new InitialBalanceCombination.Input(group.amount(), List.copyOf(group.items()));
            }).toList();
        }
    }

    private static boolean positiveId(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,18}")) return false;
        try {
            Long.parseLong(value);
            return true;
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    private static boolean validText(String value) {
        return value != null && !value.isBlank() && StandardCharsets.UTF_8.newEncoder().canEncode(value);
    }
}
