package com.fms.auxiliary;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fms.initialbalance.InitialBalanceAuxiliarySupplementRequest;
import com.fms.initialbalance.InitialBalanceCombination;
import com.fms.voucher.VoucherAuxiliarySupplementRequest;
import com.fms.voucher.VoucherEntryRequest;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

record AuxiliarySupplementCommand(String tenantCode, OwnerType ownerType,
    VoucherAuxiliarySupplementRequest voucherRequest, InitialBalanceAuxiliarySupplementRequest balanceRequest) {
    enum OwnerType { VOUCHER, INITIAL_BALANCE }

    private static final Set<String> COMMAND_FIELDS = Set.of("tenantCode", "ownerType", "reason", "targets");
    private static final Set<String> VOUCHER_FIELDS = Set.of("voucherId", "entryId", "expectedState", "combinations");
    private static final Set<String> BALANCE_FIELDS = Set.of("year", "periodId", "subjectCode", "stableSubjectId",
        "expectedState", "combinations");
    private static final Set<String> VOUCHER_COMBINATION_FIELDS = Set.of("debit", "credit", "items");
    private static final Set<String> BALANCE_COMBINATION_FIELDS = Set.of("amount", "items");
    private static final Set<String> ITEM_FIELDS = Set.of("dimTypeId", "valueId");

    static AuxiliarySupplementCommand parse(String rawJson) {
        var request = AuxiliaryRuleCreateDraft.readRequest(rawJson);
        requireFields(request, COMMAND_FIELDS, "辅助维度补录请求");
        String tenantCode = requiredText(request, "tenantCode");
        String reason = requiredText(request, "reason");
        var targets = requiredArray(request, "targets");
        return switch (requiredText(request, "ownerType")) {
            case "VOUCHER" -> new AuxiliarySupplementCommand(tenantCode, OwnerType.VOUCHER,
                new VoucherAuxiliarySupplementRequest(tenantCode, reason, voucherTargets(targets)), null);
            case "INITIAL_BALANCE" -> new AuxiliarySupplementCommand(tenantCode, OwnerType.INITIAL_BALANCE,
                null, new InitialBalanceAuxiliarySupplementRequest(tenantCode, reason, balanceTargets(targets)));
            default -> throw new IllegalArgumentException("辅助维度补录归属类型无效");
        };
    }

    private static List<VoucherAuxiliarySupplementRequest.Target> voucherTargets(ArrayNode targets) {
        var result = new ArrayList<VoucherAuxiliarySupplementRequest.Target>();
        for (var target : targets) {
            requireFields(target, VOUCHER_FIELDS, "凭证补录目标");
            var combinations = new ArrayList<VoucherEntryRequest.Combination>();
            for (var combination : requiredArray(target, "combinations")) {
                requireFields(combination, VOUCHER_COMBINATION_FIELDS, "凭证补录组合");
                var items = new ArrayList<VoucherEntryRequest.Item>();
                for (var item : requiredArray(combination, "items")) {
                    requireFields(item, ITEM_FIELDS, "补录组合值");
                    items.add(new VoucherEntryRequest.Item(requiredText(item, "dimTypeId"),
                        Long.toString(positiveId(item, "valueId"))));
                }
                combinations.add(new VoucherEntryRequest.Combination(decimalText(combination, "debit"),
                    decimalText(combination, "credit"), items));
            }
            result.add(new VoucherAuxiliarySupplementRequest.Target(positiveId(target, "voucherId"),
                positiveId(target, "entryId"), requiredText(target, "expectedState"), combinations));
        }
        return result;
    }

    private static List<InitialBalanceAuxiliarySupplementRequest.Target> balanceTargets(ArrayNode targets) {
        var result = new ArrayList<InitialBalanceAuxiliarySupplementRequest.Target>();
        for (var target : targets) {
            requireFields(target, BALANCE_FIELDS, "期初补录目标");
            var combinations = new ArrayList<InitialBalanceCombination.Input>();
            for (var combination : requiredArray(target, "combinations")) {
                requireFields(combination, BALANCE_COMBINATION_FIELDS, "期初补录组合");
                var items = new ArrayList<InitialBalanceCombination.Selection>();
                for (var item : requiredArray(combination, "items")) {
                    requireFields(item, ITEM_FIELDS, "补录组合值");
                    items.add(new InitialBalanceCombination.Selection(requiredText(item, "dimTypeId"),
                        Long.toString(positiveId(item, "valueId"))));
                }
                combinations.add(new InitialBalanceCombination.Input(decimalText(combination, "amount"), items));
            }
            var year = target.path("year");
            if (!year.isIntegralNumber() || !year.canConvertToInt()) {
                throw new IllegalArgumentException("期初补录年度必须为整数");
            }
            result.add(new InitialBalanceAuxiliarySupplementRequest.Target(year.intValue(), requiredText(target, "periodId"),
                requiredText(target, "subjectCode"), Long.toString(positiveId(target, "stableSubjectId")),
                requiredText(target, "expectedState"), combinations));
        }
        return result;
    }

    private static void requireFields(JsonNode node, Set<String> fields, String label) {
        if (!node.isObject() || node.size() != fields.size() || !fields.stream().allMatch(node::has)) {
            throw new IllegalArgumentException(label + "字段缺失或不受支持");
        }
    }

    private static ArrayNode requiredArray(JsonNode parent, String field) {
        if (parent.path(field) instanceof ArrayNode array) return array;
        throw new IllegalArgumentException(field + "必须为数组");
    }

    private static String requiredText(JsonNode parent, String field) {
        String value = parent.path(field).textValue();
        if (value == null || value.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
            throw new IllegalArgumentException(field + "必须为非空文本");
        }
        return value;
    }

    private static long positiveId(JsonNode parent, String field) {
        String value = requiredText(parent, field);
        if (!value.matches("[1-9][0-9]{0,18}")) throw new IllegalArgumentException(field + "必须为正整数标识文本");
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException(field + "超出标识范围");
        }
    }

    private static String decimalText(JsonNode parent, String field) {
        String value = requiredText(parent, field);
        if (!value.matches("-?[0-9]+(?:\\.[0-9]+)?")) throw new IllegalArgumentException(field + "必须为十进制金额文本");
        return value;
    }
}
