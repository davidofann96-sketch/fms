package com.fms.auxiliary;

import com.fasterxml.jackson.databind.JsonNode;
import com.fms.initialbalance.InitialBalanceService.AuxiliarySupplementReadBalance;
import com.fms.voucher.VoucherService.AuxiliarySupplementReadVoucher;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 基于所属模块本次授权可见的原事实，列出缺维度的记录和无法核实的记录。 */
final class AuxiliarySupplementCandidates {
    private AuxiliarySupplementCandidates() { }

    record Candidate(int year, String periodId, String subjectCode, String subjectName, String stableSubjectId,
        String voucherId, String entryId, String documentNo, String summary, String debit, String credit, String status,
        boolean impactKnown, List<AuxiliaryRuleImpactItemResponse.MissingCombination> missingByCombination,
        List<String> multipleValueDimTypeIds) { }

    private record Group(BigDecimal debit, BigDecimal credit, Map<String, String> values) { }

    static List<Candidate> vouchers(int year, AuxiliaryService.SupplementScope scope, List<AuxiliarySupplementReadVoucher> vouchers) {
        List<Candidate> result = new ArrayList<>();
        for (var source : vouchers) {
            var voucher = source.voucher();
            String voucherId = text(voucher, "voucherId");
            String status = text(voucher, "status");
            if (voucherId == null || status == null) continue;
            for (var entry : voucher.path("entries")) {
                String subjectCode = text(entry, "subjectCode");
                String entryId = text(entry, "entryId");
                var subject = subjectCode == null ? null : scope.subjects().get(subjectCode);
                if (subject == null || entryId == null) continue;
                String debit = text(entry, "debitAmountText");
                String credit = text(entry, "creditAmountText");
                var groups = voucherGroups(entry);
                var impact = assess(subject, decimal(debit), decimal(credit), groups, false);
                if (!affected(impact)) continue;
                result.add(new Candidate(year, source.periodId(), subjectCode, text(entry, "subjectName"), subject.stableId(),
                    voucherId, entryId, text(voucher, "internalNo"), text(entry, "summary"), debit, credit, status,
                    impact != null, missing(impact), multiple(impact)));
            }
        }
        return List.copyOf(result);
    }

    static List<Candidate> balances(int year, AuxiliaryService.SupplementScope scope, List<AuxiliarySupplementReadBalance> balances) {
        List<Candidate> result = new ArrayList<>();
        for (var source : balances) {
            var row = source.row();
            var subject = scope.subjects().get(row.subjectCode());
            if (subject == null || !subject.stableId().equals(source.stableSubjectId())) continue;
            BigDecimal original = null;
            if ("借".equals(row.balanceDirection()) && zero(row.creditAmount())) original = row.debitAmount();
            if ("贷".equals(row.balanceDirection()) && zero(row.debitAmount())) original = row.creditAmount();
            List<Group> groups = null;
            if (row.details().isEmpty() && row.combinations() != null) {
                groups = new ArrayList<>();
                for (var group : row.combinations()) {
                    Map<String, String> values = new LinkedHashMap<>();
                    for (var item : group.items()) {
                        if (!addValue(values, item.dimTypeId(), item.valueId())) {
                            values = null;
                            break;
                        }
                    }
                    groups.add(new Group(group.amount(), BigDecimal.ZERO, values));
                }
            }
            var impact = assess(subject, original, BigDecimal.ZERO, groups, true);
            if (!affected(impact)) continue;
            result.add(new Candidate(year, source.periodId(), row.subjectCode(), row.subjectName(), source.stableSubjectId(),
                null, null, null, row.remark(), plain(row.debitAmount()), plain(row.creditAmount()), "未封存",
                impact != null, missing(impact), multiple(impact)));
        }
        return List.copyOf(result);
    }

    private static List<Group> voucherGroups(JsonNode entry) {
        var flat = entry.path("auxiliaries");
        var combinations = entry.path("combinations");
        if (!(flat.isNull() || flat.isArray() && flat.isEmpty())) return null;
        if (combinations.isMissingNode()) return List.of();
        if (!combinations.isArray()) return null;
        List<Group> groups = new ArrayList<>();
        for (var group : combinations) {
            var items = group.path("items");
            if (!items.isArray()) return null;
            Map<String, String> values = new LinkedHashMap<>();
            for (var item : items) {
                if (!addValue(values, text(item, "dimTypeId"), text(item, "valueId"))) return null;
            }
            groups.add(new Group(decimal(text(group, "debit")), decimal(text(group, "credit")), values));
        }
        return groups;
    }

    private static AuxiliaryRuleImpactCombinations.Assessment assess(AuxiliaryService.SupplementSubject subject,
        BigDecimal debit, BigDecimal credit, List<Group> groups, boolean initial) {
        if (subject.dimensions() == null || groups == null || debit == null || credit == null
            || debit.signum() != 0 && credit.signum() != 0 || initial && debit.signum() < 0) return null;
        if (groups.isEmpty()) return AuxiliaryRuleImpactCombinations.assessKnown(List.of(Map.of()), subject.dimensions(), initial);
        var totalDebit = BigDecimal.ZERO;
        var totalCredit = BigDecimal.ZERO;
        var values = new ArrayList<Map<String, String>>();
        var distinct = new HashSet<Map<String, String>>();
        for (var group : groups) {
            if (group.values() == null || !distinct.add(group.values()) || !sameDirection(debit, group.debit())
                || !sameDirection(credit, group.credit())) return null;
            totalDebit = totalDebit.add(group.debit());
            totalCredit = totalCredit.add(group.credit());
            values.add(group.values());
        }
        if (totalDebit.compareTo(debit) != 0 || totalCredit.compareTo(credit) != 0) return null;
        return AuxiliaryRuleImpactCombinations.assessKnown(values, subject.dimensions(), initial);
    }

    private static boolean addValue(Map<String, String> values, String dimension, String id) {
        return dimension != null && !dimension.isBlank() && id != null && id.matches("[1-9][0-9]{0,18}")
            && values.putIfAbsent(dimension, id) == null;
    }

    private static boolean sameDirection(BigDecimal original, BigDecimal amount) {
        return amount != null && (amount.signum() == 0 || amount.signum() == original.signum());
    }

    private static boolean affected(AuxiliaryRuleImpactCombinations.Assessment impact) {
        return impact == null || !impact.missingByCombination().isEmpty() || !impact.tooMany().isEmpty();
    }

    private static List<AuxiliaryRuleImpactItemResponse.MissingCombination> missing(AuxiliaryRuleImpactCombinations.Assessment impact) {
        return impact == null ? List.of() : impact.missingByCombination();
    }

    private static List<String> multiple(AuxiliaryRuleImpactCombinations.Assessment impact) {
        return impact == null ? List.of() : impact.tooMany();
    }

    private static String text(JsonNode node, String field) {
        var value = node.path(field);
        return value.isTextual() ? value.textValue() : null;
    }

    private static boolean zero(BigDecimal amount) { return amount != null && amount.signum() == 0; }

    private static String plain(BigDecimal amount) { return amount == null ? null : amount.toPlainString(); }

    private static BigDecimal decimal(String amount) {
        try {
            return amount == null ? null : new BigDecimal(amount);
        } catch (NumberFormatException invalid) {
            return null;
        }
    }
}
