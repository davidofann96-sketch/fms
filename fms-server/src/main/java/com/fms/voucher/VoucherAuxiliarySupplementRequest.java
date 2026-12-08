package com.fms.voucher;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** 07草稿凭证补录命令，分录和凭证的原业务字段由服务端读取。 */
public record VoucherAuxiliarySupplementRequest(String tenantCode, String reason, List<Target> targets) {
    public VoucherAuxiliarySupplementRequest {
        if (tenantCode == null || tenantCode.isBlank() || reason == null || reason.isBlank()
            || !StandardCharsets.UTF_8.newEncoder().canEncode(reason)
            || reason.codePointCount(0, reason.length()) > 1024 || targets == null || targets.isEmpty()
            || targets.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("凭证辅助维度补录须提供企业、原因和完整目标");
        }
        targets = List.copyOf(targets);
        var entries = new HashSet<Long>();
        for (var target : targets) {
            if (!entries.add(target.entryId())) throw new IllegalArgumentException("凭证辅助维度补录分录不能重复");
        }
    }

    public record Target(long voucherId, long entryId, String expectedState,
        List<VoucherEntryRequest.Combination> combinations) {
        public Target {
            if (voucherId <= 0 || entryId <= 0 || expectedState == null || !expectedState.matches("[0-9a-f]{64}")
                || combinations == null || combinations.isEmpty()) {
                throw new IllegalArgumentException("凭证补录须提供真实凭证、分录、前序和完整组合");
            }
            combinations = combinations.stream().map(group -> {
                if (group == null || group.items() == null || group.items().stream().anyMatch(Objects::isNull)) {
                    throw new IllegalArgumentException("凭证补录组合值无效");
                }
                return new VoucherEntryRequest.Combination(group.debit(), group.credit(), List.copyOf(group.items()));
            }).toList();
        }
    }
}
