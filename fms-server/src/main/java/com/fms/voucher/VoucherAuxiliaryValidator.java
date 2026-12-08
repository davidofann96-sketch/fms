package com.fms.voucher;

import com.fms.auxiliary.AuxiliaryService;
import com.fms.common.exception.BusinessException;
import com.fms.subject.AccountingSubjectResponse;
import com.fms.subject.AccountingSubjectService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;

/** Shared auxiliary rules for voucher writes and closing checks. */
final class VoucherAuxiliaryValidator {
    private final AccountingSubjectService subjectService;
    private final AuxiliaryService auxiliaryService;

    VoucherAuxiliaryValidator(AccountingSubjectService subjectService, AuxiliaryService auxiliaryService) {
        this.subjectService = subjectService;
        this.auxiliaryService = auxiliaryService;
    }

    Map<String, AuxiliaryService.VoucherDimensionRequirement> businessVoucherRequirements(
        AccountingBusinessReadScope readScope, AccountingSubjectResponse subject) {
        if (auxiliaryService == null) throw new IllegalStateException("辅助核算固定读取服务未初始化");
        var rules = auxiliaryService.rules(readScope, readScope.getVersionCode()).stream()
            .filter(rule -> "启用".equals(rule.status()) && rule.applicableBusinesses().contains("凭证"))
            .toList();
        if (rules.isEmpty()) return Map.of();
        if (rules.stream().anyMatch(AuxiliaryService.BusinessRule::completeDefinitionRequired)) {
            var complete = AuxiliaryService.resolveCompleteRequirements("凭证", subject,
                subjectService.findBusinessSubjects(readScope), rules)
                .orElseThrow(() -> new TenantLifecycleFenceException("凭证完整辅助规则的适用要求无法核实"));
            Map<String, AuxiliaryService.VoucherDimensionRequirement> requirements = new LinkedHashMap<>();
            for (var dimension : complete.values()) {
                requirements.put(dimension.dimTypeId(), voucherDimensionRequirement(readScope,
                    dimension.dimTypeId(), dimension.required(), dimension.multiValue()));
            }
            return requirements;
        }
        Map<String, Integer> subjectRanks = new LinkedHashMap<>();
        for (AccountingSubjectResponse node = subject; node != null;) {
            if (node.subjectCode() == null || node.subjectCode().isBlank()
                || !readScope.getVersionCode().equals(node.versionCode()) || node.year() != readScope.getYear()
                || !readScope.getTenantCode().equals(node.tenantCode())
                || subjectRanks.putIfAbsent(node.subjectCode(), subjectRanks.size()) != null) {
                throw new TenantLifecycleFenceException("凭证辅助规则科目父链无法核实");
            }
            String parent = node.parentCode();
            node = parent == null || parent.isBlank() ? null : subjectService.findBusinessSubject(readScope, parent);
        }
        Map<String, AuxiliaryService.BusinessRule> effective = new LinkedHashMap<>();
        Set<List<String>> scopesSeen = new java.util.HashSet<>();
        for (var rule : rules) {
            String scopeCode = rule.subjectScope().trim();
            Integer rank = subjectRanks.get(scopeCode);
            if (rank == null) {
                if (appliesToSubject(scopeCode, subject.subjectCode())) {
                    throw new TenantLifecycleFenceException("旧凭证辅助规则的科目范围缺少已核父链");
                }
                continue;
            }
            if ((!"必填".equals(rule.required()) && !"选填".equals(rule.required())) || rule.dimTypes().isEmpty()) {
                throw new TenantLifecycleFenceException("凭证辅助规则的填写要求或维度无法核实");
            }
            for (String dimType : rule.dimTypes()) {
                if (!scopesSeen.add(List.of(scopeCode, dimType))) {
                    throw new BusinessException(2420, "同一科目范围存在重复辅助规则：" + dimType, HttpStatus.CONFLICT);
                }
                var previous = effective.get(dimType);
                if (previous == null || rank < subjectRanks.get(previous.subjectScope().trim())) effective.put(dimType, rule);
            }
        }
        Map<String, AuxiliaryService.VoucherDimensionRequirement> requirements = new LinkedHashMap<>();
        for (var entry : effective.entrySet()) {
            String dimCode = entry.getKey();
            var rule = entry.getValue();
            requirements.put(dimCode, voucherDimensionRequirement(readScope, dimCode,
                "必填".equals(rule.required()), rule.allowMulti()));
        }
        return requirements;
    }

    AuxiliaryService.VoucherDimensionRequirement voucherDimensionRequirement(AccountingBusinessReadScope scope,
        String dimCode, boolean required, boolean allowMultiple) {
        var dimension = auxiliaryService.findBusinessDimension(scope, dimCode)
            .filter(AuxiliaryService.BusinessDimension::enabled)
            .orElseThrow(() -> new BusinessException(2420, "辅助核算维度不可用：" + dimCode, HttpStatus.BAD_REQUEST));
        return new AuxiliaryService.VoucherDimensionRequirement(dimension, required, allowMultiple);
    }

    List<VoucherEntryAuxiliaryRecord> resolveBusinessAuxiliaries(AccountingSubjectResponse subject,
        List<VoucherEntryAuxiliaryRequest> selections, AccountingBusinessReadScope readScope, BigDecimal debit, BigDecimal credit) {
        var requirements = businessVoucherRequirements(readScope, subject);
        var selectedByDim = auxiliarySelectionsByDimension(selections);
        List<VoucherEntryAuxiliaryRecord> resolved = new ArrayList<>();
        List<AuxiliaryService.BusinessValue> values = new ArrayList<>();
        for (var selected : selectedByDim.entrySet()) {
            String dimCode = selected.getKey();
            var requirement = requirements.get(dimCode);
            if (requirement == null) {
                throw new BusinessException(2418, subject.subjectCode() + " 不需要填写该辅助核算维度：" + dimCode,
                    HttpStatus.BAD_REQUEST);
            }
            var selection = selected.getValue();
            if (selection.valueCode() == null || selection.valueCode().isBlank()) continue;
            String valueCode = selection.valueCode().trim();
            AuxiliaryService.BusinessValue value = auxiliaryService.findBusinessValue(readScope, dimCode, valueCode)
                .orElseThrow(() -> new BusinessException(2419, "辅助核算值不存在：" + selection.valueCode(),
                    HttpStatus.BAD_REQUEST));
            if (!value.enabled()) {
                throw new BusinessException(2419, "停用的辅助核算值不能用于凭证：" + value.valueName(),
                    HttpStatus.BAD_REQUEST);
            }
            values.add(value);
            resolved.add(new VoucherEntryAuxiliaryRecord(dimCode, requirement.dimension().displayName(), value.valueCode(), value.valueName()));
        }
        auxiliaryService.validateVoucherCombinations(requirements, debit, credit,
            List.of(new AuxiliaryService.VoucherCombination(debit, credit, values)));
        return resolved;
    }

    List<VoucherEntryCombination> resolveEntryCombinations(VoucherEntryRequest entry, AccountingSubjectResponse subject,
        AccountingBusinessReadScope scope, BigDecimal debit, BigDecimal credit) {
        if (scope == null) throw new TenantLifecycleFenceException("凭证组合须使用固定企业表组");
        return resolveEntryCombinations(entry, scope, debit, credit, () -> businessVoucherRequirements(scope, subject));
    }

    List<VoucherEntryCombination> resolveEntryCombinations(VoucherEntryRequest entry, AccountingBusinessReadScope scope,
        BigDecimal debit, BigDecimal credit,
        Supplier<Map<String, AuxiliaryService.VoucherDimensionRequirement>> requirementsSupplier) {
        if (entry.auxiliaries() != null && !entry.auxiliaries().isEmpty()) {
            throw new BusinessException(2418, "凭证分录不能同时提交辅助明细和完整组合", HttpStatus.BAD_REQUEST);
        }
        if (!sameAmount(debit, entry.debitAmount()) || !sameAmount(credit, entry.creditAmount())) {
            throw new BusinessException(2405, "凭证组合分配须与确认的原分录金额一致", HttpStatus.BAD_REQUEST);
        }
        var requirements = requirementsSupplier.get();
        List<VoucherEntryCombination> resolved = new ArrayList<>();
        List<AuxiliaryService.VoucherCombination> allocations = new ArrayList<>();
        for (var selection : entry.combinations()) {
            if (selection == null || selection.items() == null) {
                throw new BusinessException(2418, "凭证组合须提供明确的值集合", HttpStatus.BAD_REQUEST);
            }
            BigDecimal allocatedDebit = combinationAmount(selection.debit());
            BigDecimal allocatedCredit = combinationAmount(selection.credit());
            List<AuxiliaryService.BusinessValue> values = new ArrayList<>();
            List<VoucherEntryCombination.Item> items = new ArrayList<>();
            for (var item : selection.items()) {
                var requirement = item == null || item.dimTypeId() == null ? null : requirements.get(item.dimTypeId());
                if (requirement == null || item.valueId() == null || !item.valueId().matches("[1-9][0-9]{0,18}")) {
                    throw new BusinessException(2418, "凭证组合的稳定维度或值ID无效", HttpStatus.BAD_REQUEST);
                }
                long valueId;
                try { valueId = Long.parseLong(item.valueId()); }
                catch (NumberFormatException invalid) {
                    throw new BusinessException(2418, "凭证组合的值ID超出范围", HttpStatus.BAD_REQUEST);
                }
                var dimension = requirement.dimension();
                var value = auxiliaryService.findSelectableBusinessValueById(scope, dimension.dimCode(), valueId)
                    .orElseThrow(() -> new BusinessException(2419, "凭证组合的辅助值在该维度不可用", HttpStatus.BAD_REQUEST));
                values.add(value);
                items.add(new VoucherEntryCombination.Item(dimension.dimCode(), value.valueId(), dimension.dimCode(),
                    dimension.displayName(), value.valueCode(), value.valueName()));
            }
            allocations.add(new AuxiliaryService.VoucherCombination(allocatedDebit, allocatedCredit, values));
            items.sort(java.util.Comparator.comparing(VoucherEntryCombination.Item::dimTypeId));
            resolved.add(new VoucherEntryCombination(allocatedDebit, allocatedCredit, items));
        }
        auxiliaryService.validateVoucherCombinations(requirements, debit, credit, allocations);
        return resolved;
    }

    private static BigDecimal combinationAmount(String text) {
        if (text == null || !text.matches("[0-9]{1,12}(\\.[0-9]{1,6})?")) {
            throw new BusinessException(2405, "凭证组合金额须为可保存的非负十进制金额", HttpStatus.BAD_REQUEST);
        }
        return new BigDecimal(text).setScale(6);
    }

    static Map<String, VoucherEntryAuxiliaryRequest> auxiliarySelectionsByDimension(
        List<VoucherEntryAuxiliaryRequest> selections) {
        if (selections == null || selections.isEmpty()) return Map.of();
        Map<String, VoucherEntryAuxiliaryRequest> selectedByDim = new LinkedHashMap<>();
        for (VoucherEntryAuxiliaryRequest selection : selections) {
            if (selection == null) continue;
            if (selection.dimCode() == null || selection.dimCode().isBlank()) {
                if (selection.valueCode() != null && !selection.valueCode().isBlank()) {
                    throw new BusinessException(2418, "辅助核算值必须指定所属维度", HttpStatus.BAD_REQUEST);
                }
                continue;
            }
            if (selectedByDim.putIfAbsent(selection.dimCode().trim(), selection) != null) {
                throw new BusinessException(2418, "同一辅助组合不能重复选择维度", HttpStatus.BAD_REQUEST);
            }
        }
        return selectedByDim;
    }

    static boolean appliesToSubject(String subjectScope, String subjectCode) {
        return subjectScope != null && !subjectScope.isBlank()
            && (subjectCode.equals(subjectScope.trim()) || subjectCode.startsWith(subjectScope.trim()));
    }

    void validateStored(AccountingBusinessReadScope scope, String subjectCode, BigDecimal debit, BigDecimal credit,
            List<VoucherEntryAuxiliaryRequest> flat, List<VoucherEntryCombination> stored) {
        var subject = subjectService.findBusinessSubject(scope, subjectCode);
        if (!subject.enabled() || !subject.leaf()) {
            throw new BusinessException(2406, "凭证分录须使用当前可用的末级科目", HttpStatus.BAD_REQUEST);
        }
        validateStored(scope, subject, debit, credit, flat, stored);
    }

    void validateStored(AccountingBusinessReadScope scope, AccountingSubjectResponse subject, BigDecimal debit, BigDecimal credit,
            List<VoucherEntryAuxiliaryRequest> flat, List<VoucherEntryCombination> stored) {
        if (stored == null) {
            resolveBusinessAuxiliaries(subject, flat, scope, debit, credit);
            return;
        }
        var groups = stored.stream().map(group -> new VoucherEntryRequest.Combination(
            group.debit().toPlainString(), group.credit().toPlainString(), group.items().stream()
                .map(item -> new VoucherEntryRequest.Item(item.dimTypeId(), item.valueId())).toList())).toList();
        var request = new VoucherEntryRequest(subject.subjectCode(), null, debit, credit, flat,
            null, null, null, null, List.of(), groups);
        resolveEntryCombinations(request, subject, scope, debit, credit);
    }

    private static boolean sameAmount(BigDecimal left, BigDecimal right) {
        return left == null ? right == null : right != null && left.compareTo(right) == 0;
    }
}
