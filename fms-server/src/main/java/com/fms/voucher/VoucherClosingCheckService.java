package com.fms.voucher;

import com.fms.auxiliary.AuxiliaryService;
import com.fms.common.exception.BusinessException;
import com.fms.period.ClosingCheckItemResponse;
import com.fms.subject.AccountingSubjectService;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class VoucherClosingCheckService {
    private final VoucherRepository fixtureVoucherRepository;
    private final VoucherClosingCheckMapper mapper;
    private final VoucherCoreMapper vouchers;
    private final TenantTableRouteService routes;
    private final VoucherAuxiliaryValidator auxiliaryValidator;

    @Autowired
    public VoucherClosingCheckService(VoucherClosingCheckMapper mapper, VoucherCoreMapper vouchers,
            TenantTableRouteService routes, AccountingSubjectService subjects, AuxiliaryService auxiliaryService) {
        this.fixtureVoucherRepository = null;
        this.mapper = Objects.requireNonNull(mapper);
        this.vouchers = Objects.requireNonNull(vouchers);
        this.routes = Objects.requireNonNull(routes);
        this.auxiliaryValidator = new VoucherAuxiliaryValidator(subjects, auxiliaryService);
    }

    /** 仅供现有固定行夹具使用。 */
    VoucherClosingCheckService(VoucherClosingCheckMapper mapper) {
        this.fixtureVoucherRepository = null;
        this.mapper = Objects.requireNonNull(mapper);
        this.vouchers = null;
        this.routes = null;
        this.auxiliaryValidator = null;
    }

    /** 仅供显式构造的旧内存夹具保留；Spring生产装配只注入固定表Mapper。 */
    public VoucherClosingCheckService(VoucherRepository fixtureVoucherRepository) {
        this.fixtureVoucherRepository = fixtureVoucherRepository;
        this.mapper = null;
        this.vouchers = null;
        this.routes = null;
        this.auxiliaryValidator = null;
    }

    /** 兼容旧内存测试夹具，不用于生产期间读取。 */
    public List<ClosingCheckItemResponse> check(String tenantCode, int year, int month) {
        return check(tenantCode, year, month, true);
    }

    public List<ClosingCheckItemResponse> check(String tenantCode, int year, int month, boolean preliminary) {
        if (fixtureVoucherRepository == null) {
            throw new IllegalStateException("生产结账检查必须使用期间固定表作用域");
        }
        List<VoucherRecord> records = fixtureVoucherRepository.findByTenantAndPeriod(tenantCode, year, month);
        var vouchers = records.stream().map(VoucherClosingCheckService::projectFixture).toList();
        return checkProjected(vouchers, formalNumberContinuity(vouchers), preliminary, false);
    }

    /** 使用期间当前业务动作的同一固定表作用域读取凭证与分录。 */
    public List<ClosingCheckItemResponse> check(PeriodBusinessScope scope, int year, int month) {
        return check(scope, year, month, true);
    }

    public List<ClosingCheckItemResponse> check(PeriodBusinessScope scope, int year, int month, boolean preliminary) {
        if (scope == null) throw new IllegalArgumentException("期间固定表作用域无效");
        if (mapper == null) throw new IllegalStateException("凭证结账检查固定表Mapper未配置");
        var rows = mapper.findClosingCheckRows(scope, year, month);
        var projected = readFixedVouchers(scope, year, rows);
        return checkProjected(projected,
            numberContinuity(scope, year, month), preliminary, vouchers != null);
    }

    private List<ClosingVoucher> readFixedVouchers(PeriodBusinessScope scope, int year, List<VoucherClosingCheckRow> rows) {
        var combinations = vouchers == null ? Map.<Long, List<VoucherCoreRow.EntryCombination>>of()
            : combinationsByEntry(scope, rows);
        if (routes == null) return projectFixedRows(rows, combinations, Map.of(), null);
        var pendingEntries = rows.stream().filter(row -> !row.periodMismatch && row.entryId != null && isUnpostedUnderReview(row.status)
            && validSubject(row)).map(row -> row.entryId).toList();
        if (pendingEntries.isEmpty()) return projectFixedRows(rows, combinations, Map.of(), null);
        try (var ruleScope = routes.currentPeriodClosingVoucherRead(scope, year)) {
            Map<Long, List<VoucherEntryAuxiliaryRequest>> flat = new LinkedHashMap<>();
            for (var row : vouchers.findLedgerEntryAuxiliaryRows(ruleScope, pendingEntries)) {
                flat.computeIfAbsent(row.entryId, ignored -> new ArrayList<>())
                    .add(new VoucherEntryAuxiliaryRequest(row.dimCode, row.valueCode));
            }
            return projectFixedRows(rows, combinations, flat, ruleScope);
        }
    }

    public ClosingCheckItemResponse numberContinuity(PeriodBusinessScope scope, int year, int month) {
        if (scope == null || mapper == null) throw invalidVoucherData();
        var periodIds = mapper.findClosingPeriodIds(scope, year, month);
        if (periodIds == null || periodIds.size() != 1 || !VoucherFormalNumber.knownPeriodId(periodIds.getFirst())) {
            return continuityResult(List.of("目标会计期间标识待核实"));
        }
        byte[] periodId = periodIds.getFirst();
        var vouchers = mapper.findClosingNumberRows(scope, year, month, periodId);
        if (vouchers == null) throw invalidVoucherData();
        Map<String, TreeMap<Integer, String>> sequences = new TreeMap<>();
        Map<String, Map<String, Integer>> firstSequenceByFormalNumber = new LinkedHashMap<>();
        List<String> refs = new ArrayList<>();
        for (var row : vouchers) {
            if (row == null || row.voucherId == null || row.voucherId <= 0) throw invalidVoucherData();
            if (VoucherFormalNumber.unposted(row)) continue;
            String reference = row.formalNo == null || row.formalNo.isBlank() ? "凭证 " + row.voucherId : row.formalNo;
            if (!Objects.equals(row.year, year) || !Objects.equals(row.month, month) || !VoucherFormalNumber.verified(row, periodId)) {
                refs.add(reference + " 的正式编号占用待核实");
                continue;
            }
            var typeNumbers = sequences.computeIfAbsent(row.voucherTypeId, ignored -> new TreeMap<>());
            String earlier = typeNumbers.putIfAbsent(row.sequenceNo, reference);
            if (earlier != null) refs.add(row.voucherTypeId + " 第" + row.sequenceNo + "号重复（" + earlier + "、" + reference + "）");
            Integer firstSequence = firstSequenceByFormalNumber.computeIfAbsent(row.voucherTypeId, ignored -> new LinkedHashMap<>())
                .putIfAbsent(row.formalNo, row.sequenceNo);
            if (firstSequence != null && !firstSequence.equals(row.sequenceNo)) {
                refs.add(row.voucherTypeId + " 正式号 " + row.formalNo + " 同时对应第" + firstSequence + "号和第" + row.sequenceNo + "号");
            }
        }
        for (var entry : sequences.entrySet()) {
            long expected = 1;
            for (int sequence : entry.getValue().keySet()) {
                if (sequence != expected) {
                    refs.add(entry.getKey() + " 缺少第" + expected + "号");
                    break;
                }
                expected++;
            }
        }
        return continuityResult(refs);
    }

    private List<ClosingCheckItemResponse> checkProjected(List<ClosingVoucher> vouchers, ClosingCheckItemResponse numberCheck,
            boolean preliminary, boolean subjectFactsLoaded) {
        var included = vouchers.stream().filter(voucher -> isClosingCheckStatus(voucher.status())).toList();
        List<ClosingCheckItemResponse> items = new ArrayList<>();
        items.add(noPendingReviewVouchers(included, preliminary));
        items.add(noReviewedUnpostedVouchers(included));
        items.add(voucherBalance(included));
        items.add(trialBalance(included));
        items.add(numberCheck);
        if (subjectFactsLoaded) {
            items.add(checkSubjects(included));
            items.add(checkCombinations(included));
            items.add(checkEntryIssues(included, ClosingVoucher::requiredAuxiliaryIssues, "待复核及已复核凭证辅助核算",
                "适用的辅助维度和组合已核对", "辅助维度、值或必填组合不符合当前规则"));
        }
        if (included.stream().anyMatch(voucher -> "已记账".equals(voucher.status()))) {
            items.add(new ClosingCheckItemResponse("已记账凭证的历史辅助规则", "提醒项", false,
                "已保存组合已按原记录核对，历史必填规则仍待来源证明", List.of()));
        }
        return items;
    }

    private static boolean isClosingCheckStatus(String status) {
        if ("草稿".equals(status) || "已作废".equals(status)) return false;
        if ("待复核".equals(status) || "已审核".equals(status) || "已记账".equals(status)) return true;
        throw invalidVoucherData();
    }

    private static boolean isUnpostedUnderReview(String status) {
        return "待复核".equals(status) || "已审核".equals(status);
    }

    private static ClosingVoucher projectFixture(VoucherRecord voucher) {
        BigDecimal debit = voucher.entries().stream()
            .map(VoucherEntryRecord::debitAmount)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal credit = voucher.entries().stream()
            .map(VoucherEntryRecord::creditAmount)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new ClosingVoucher(voucher.voucherId(), voucher.internalNo(), voucher.formalNo(), voucher.status(),
            voucher.voucherType(), debit, credit, voucher.entries().size(), List.of(), List.of(), List.of(), List.of());
    }

    private Map<Long, List<VoucherCoreRow.EntryCombination>> combinationsByEntry(PeriodBusinessScope scope,
            List<VoucherClosingCheckRow> rows) {
        if (rows == null) throw invalidVoucherData();
        List<Long> ids = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (var row : rows) {
            if (row == null) throw invalidVoucherData();
            if (!isClosingCheckStatus(row.status) || row.entryId == null) continue;
            if (row.entryId <= 0 || !seen.add(row.entryId)) throw invalidVoucherOwnership();
            ids.add(row.entryId);
        }
        Map<Long, List<VoucherCoreRow.EntryCombination>> byEntry = new LinkedHashMap<>();
        for (var combination : vouchers.findEntryCombinationRows(scope, ids)) {
            byEntry.computeIfAbsent(combination.entryId, ignored -> new ArrayList<>()).add(combination);
        }
        return byEntry;
    }

    private List<ClosingVoucher> projectFixedRows(List<VoucherClosingCheckRow> rows,
            Map<Long, List<VoucherCoreRow.EntryCombination>> combinationsByEntry,
            Map<Long, List<VoucherEntryAuxiliaryRequest>> flat, AccountingBusinessReadScope ruleScope) {
        if (rows == null) throw invalidVoucherData();
        Map<Long, ClosingVoucherAccumulator> vouchers = new LinkedHashMap<>();
        Set<Long> entryIds = new HashSet<>();
        for (VoucherClosingCheckRow row : rows) {
            if (row == null || row.voucherId == null || row.voucherId <= 0) throw invalidVoucherData();
            if (!isClosingCheckStatus(row.status)) continue;
            ClosingVoucherAccumulator voucher = vouchers.computeIfAbsent(row.voucherId,
                ignored -> new ClosingVoucherAccumulator(row));
            if (!voucher.matches(row)) throw invalidVoucherData();
            // 年月和原期间 ID 指向不同对象时，不把该凭证算入任一期间的合计。
            if (row.periodMismatch) {
                if (voucher.projectionIssues.isEmpty()) voucher.projectionIssues.add("凭证年月与原期间标识不符");
                continue;
            }

            if (row.entryId == null) {
                if (row.entryVoucherId != null || row.debitAmount != null || row.creditAmount != null
                    || voucher.noEntryJoinRow || voucher.entryCount > 0) {
                    throw invalidVoucherData();
                }
                voucher.noEntryJoinRow = true;
                continue;
            }

            if (row.entryId <= 0 || row.entryVoucherId == null || !row.voucherId.equals(row.entryVoucherId)) {
                throw invalidVoucherOwnership();
            }
            if (voucher.noEntryJoinRow || !entryIds.add(row.entryId)) throw invalidVoucherOwnership();
            voucher.entryCount++;
            if (!representable(row.debitAmount) || !representable(row.creditAmount)) {
                throw new IllegalStateException("凭证结账检查发现无效分录金额，拒绝继续");
            }
            if ((row.debitAmount.signum() == 0) == (row.creditAmount.signum() == 0)) {
                voucher.projectionIssues.add(entryLabel(row) + "须有且仅有一侧发生额");
                continue;
            }
            if (row.debitAmount.signum() < 0 || row.creditAmount.signum() < 0) {
                // 历史红字须由原来源证明；普通凭证行的符号本身不能证明其合法。
                voucher.projectionIssues.add(entryLabel(row) + "负金额的原始红字或更正依据待核实");
                continue;
            }
            voucher.debitTotal = voucher.debitTotal.add(row.debitAmount);
            voucher.creditTotal = voucher.creditTotal.add(row.creditAmount);
            boolean subjectValid = validSubject(row);
            if (!subjectValid) {
                voucher.subjectIssues.add(entryLabel(row));
            }
            final List<VoucherEntryCombination> combinations;
            try {
                combinations = readCombinations(row, combinationsByEntry.get(row.entryId));
            } catch (IllegalStateException invalid) {
                voucher.combinationIssues.add(entryLabel(row));
                continue;
            }
            if (ruleScope != null && isUnpostedUnderReview(row.status) && subjectValid
                && !validCurrentAuxiliary(ruleScope, row, flat.getOrDefault(row.entryId, List.of()), combinations)) {
                voucher.requiredAuxiliaryIssues.add(entryLabel(row));
            }
        }
        return vouchers.values().stream().map(ClosingVoucherAccumulator::toRecord).toList();
    }

    private static String entryLabel(VoucherClosingCheckRow row) {
        return row.entryOrdinal != null && row.entryOrdinal > 0 ? "第 " + row.entryOrdinal + " 行" : "分录 " + row.entryId;
    }

    private static List<VoucherEntryCombination> readCombinations(VoucherClosingCheckRow row,
            List<VoucherCoreRow.EntryCombination> stored) {
        var entry = new VoucherCoreRow.Entry();
        entry.debitAmount = row.debitAmount;
        entry.creditAmount = row.creditAmount;
        var combinations = VoucherService.readEntryCombinations(entry, stored);
        if (combinations != null) {
            Set<String> keys = new HashSet<>();
            for (var group : combinations) {
                // 已记账组合按保存时的稳定身份和原分录方向核对；异号相抵不能证明分配正确。
                if (!keys.add(group.key()) || !validAllocation(group.debit(), row.debitAmount)
                    || !validAllocation(group.credit(), row.creditAmount)) {
                    throw new IllegalStateException("凭证组合重复或金额分配方向不符");
                }
            }
        }
        return combinations;
    }

    private static boolean validAllocation(BigDecimal value, BigDecimal original) {
        return representable(value) && (value.signum() == 0 || value.signum() == original.signum());
    }

    private boolean validCurrentAuxiliary(AccountingBusinessReadScope scope, VoucherClosingCheckRow row,
            List<VoucherEntryAuxiliaryRequest> flat, List<VoucherEntryCombination> combinations) {
        if (!scope.getVersionCode().equals(row.versionCode)) return false;
        try {
            auxiliaryValidator.validateStored(scope, row.subjectCode, row.debitAmount, row.creditAmount, flat, combinations);
            return true;
        } catch (BusinessException rejected) {
            if (Set.of(2004, 2405, 2406, 2417, 2418, 2419, 2420).contains(rejected.code())) return false;
            throw rejected;
        }
    }

    private static boolean validSubject(VoucherClosingCheckRow row) {
        if (!Integer.valueOf(0).equals(row.subjectVersionRetired)) return false;
        if ("已记账".equals(row.status)) {
            // 历史科目变为非末级或停用，不会抹去其在原年度版本内已记账的发生额。
            return (Integer.valueOf(0).equals(row.subjectLeaf) || Integer.valueOf(1).equals(row.subjectLeaf))
                && (Integer.valueOf(0).equals(row.subjectEnabled) || Integer.valueOf(1).equals(row.subjectEnabled))
                && ("启用".equals(row.subjectYearStatus) || "停用".equals(row.subjectYearStatus))
                && ("ACTIVE".equals(row.subjectVersionStatus) || "ARCHIVED".equals(row.subjectVersionStatus));
        }
        return Integer.valueOf(1).equals(row.subjectLeaf) && Integer.valueOf(1).equals(row.subjectEnabled)
            && "启用".equals(row.subjectYearStatus)
            && "ACTIVE".equals(row.subjectVersionStatus);
    }

    private ClosingCheckItemResponse checkSubjects(List<ClosingVoucher> vouchers) {
        return checkEntryIssues(vouchers, ClosingVoucher::subjectIssues, "分录科目", "分录科目及其年度版本可核实",
            "分录科目缺失、不可用或版本不符");
    }

    private ClosingCheckItemResponse checkCombinations(List<ClosingVoucher> vouchers) {
        return checkEntryIssues(vouchers, ClosingVoucher::combinationIssues, "已保存的辅助组合",
            "现有组合的身份和分录金额一致", "辅助组合身份或借贷分配不一致");
    }

    private ClosingCheckItemResponse checkEntryIssues(List<ClosingVoucher> vouchers,
            Function<ClosingVoucher, List<String>> issues, String item, String success, String failure) {
        List<String> references = new ArrayList<>();
        List<String> descriptions = new ArrayList<>();
        for (var voucher : vouchers) {
            var entries = issues.apply(voucher);
            if (entries.isEmpty()) continue;
            String reference = voucherRef(voucher);
            references.add(reference);
            descriptions.add(reference + "（" + String.join("、", entries) + "）");
        }
        return new ClosingCheckItemResponse(item, "阻断项", references.isEmpty(),
            references.isEmpty() ? success : failure + "：" + String.join("、", descriptions), references);
    }

    private static boolean representable(BigDecimal amount) {
        return amount != null && amount.stripTrailingZeros().scale() <= 6
            && amount.precision() - amount.scale() <= 12;
    }

    private static IllegalStateException invalidVoucherData() {
        return new IllegalStateException("凭证结账检查发现凭证或分录数据无效，拒绝继续");
    }

    private static IllegalStateException invalidVoucherOwnership() {
        return new IllegalStateException("凭证结账检查发现分录归属不一致，拒绝继续");
    }

    private ClosingCheckItemResponse noPendingReviewVouchers(List<ClosingVoucher> vouchers, boolean preliminary) {
        List<String> refs = vouchers.stream()
            .filter(voucher -> "待复核".equals(voucher.status()))
            .map(this::voucherRef)
            .toList();
        return new ClosingCheckItemResponse(
            "无待复核凭证",
            preliminary ? "提醒项" : "阻断项",
            refs.isEmpty(),
            refs.isEmpty() ? "无待复核凭证" : "存在 " + refs.size() + " 张待复核凭证：" + String.join("、", refs),
            refs
        );
    }

    private ClosingCheckItemResponse noReviewedUnpostedVouchers(List<ClosingVoucher> vouchers) {
        List<String> refs = vouchers.stream()
            .filter(voucher -> "已审核".equals(voucher.status()))
            .map(this::voucherRef)
            .toList();
        return new ClosingCheckItemResponse(
            "无已复核未记账凭证",
            "阻断项",
            refs.isEmpty(),
            refs.isEmpty() ? "无已复核未记账凭证" : "存在已复核未记账凭证：" + String.join("、", refs),
            refs
        );
    }

    private ClosingCheckItemResponse voucherBalance(List<ClosingVoucher> vouchers) {
        List<String> refs = vouchers.stream()
            .filter(voucher -> !voucher.projectionIssues().isEmpty()
                || voucher.entryCount() < 2 || voucher.debitTotal().compareTo(voucher.creditTotal()) != 0)
            .map(this::voucherRef)
            .toList();
        return new ClosingCheckItemResponse(
            "凭证借贷平衡",
            "阻断项",
            refs.isEmpty(),
            refs.isEmpty() ? "凭证借贷金额平衡" : "以下凭证分录不足、金额无法核实或借贷不平：" + String.join("、", refs),
            refs
        );
    }

    private ClosingCheckItemResponse trialBalance(List<ClosingVoucher> vouchers) {
        var inputs = checkEntryIssues(vouchers, ClosingVoucher::projectionIssues, "试算平衡", "",
            "期间或分录金额无法核实，无法计算本期借贷合计");
        if (!inputs.passed()) return inputs;
        BigDecimal debit = vouchers.stream()
            .map(ClosingVoucher::debitTotal)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal credit = vouchers.stream()
            .map(ClosingVoucher::creditTotal)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        boolean passed = debit.compareTo(credit) == 0;
        return new ClosingCheckItemResponse(
            "试算平衡",
            "阻断项",
            passed,
            passed ? "本期凭证借贷合计平衡"
                : "本期借方 " + debit.toPlainString() + "，贷方 " + credit.toPlainString()
                    + "，差额 " + debit.subtract(credit).abs().toPlainString(),
            List.of()
        );
    }

    private ClosingCheckItemResponse formalNumberContinuity(List<ClosingVoucher> vouchers) {
        Map<String, List<ClosingVoucher>> postedByType = new TreeMap<>();
        vouchers.stream()
            .filter(voucher -> "已记账".equals(voucher.status()))
            .forEach(voucher -> postedByType.computeIfAbsent(voucher.voucherType(), key -> new ArrayList<>()).add(voucher));
        List<String> refs = new ArrayList<>();
        for (Map.Entry<String, List<ClosingVoucher>> entry : postedByType.entrySet()) {
            List<Integer> sequences = entry.getValue().stream()
                .map(ClosingVoucher::formalNo)
                .map(this::parseFormalSequence)
                .sorted(Comparator.naturalOrder())
                .toList();
            for (int index = 0; index < sequences.size(); index++) {
                int expected = index + 1;
                if (sequences.get(index) != expected) {
                    refs.add(entry.getKey() + "字缺少第" + expected + "号");
                    break;
                }
            }
        }
        return continuityResult(refs);
    }

    private static ClosingCheckItemResponse continuityResult(List<String> refs) {
        return new ClosingCheckItemResponse(
            "正式凭证编号连续",
            "阻断项",
            refs.isEmpty(),
            refs.isEmpty() ? "正式凭证编号连续" : "正式凭证编号不连续：" + String.join("、", refs),
            refs
        );
    }

    private int parseFormalSequence(String formalNo) {
        if (formalNo == null || formalNo.isBlank()) {
            return 0;
        }
        int index = formalNo.lastIndexOf('-');
        if (index < 0 || index == formalNo.length() - 1) {
            return 0;
        }
        try {
            return Integer.parseInt(formalNo.substring(index + 1));
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private String voucherRef(ClosingVoucher voucher) {
        if (voucher.formalNo() != null && !voucher.formalNo().isBlank()) return voucher.formalNo();
        if (voucher.internalNo() != null && !voucher.internalNo().isBlank()) return voucher.internalNo();
        return Long.toString(voucher.id());
    }

    private record ClosingVoucher(long id, String internalNo, String formalNo, String status, String voucherType,
        BigDecimal debitTotal, BigDecimal creditTotal, int entryCount, List<String> subjectIssues,
        List<String> combinationIssues, List<String> requiredAuxiliaryIssues, List<String> projectionIssues) {
    }

    private static final class ClosingVoucherAccumulator {
        private final Long id;
        private final String internalNo;
        private final String formalNo;
        private final String status;
        private final String voucherType;
        private BigDecimal debitTotal = BigDecimal.ZERO;
        private BigDecimal creditTotal = BigDecimal.ZERO;
        private int entryCount;
        private boolean noEntryJoinRow;
        private final List<String> subjectIssues = new ArrayList<>();
        private final List<String> combinationIssues = new ArrayList<>();
        private final List<String> requiredAuxiliaryIssues = new ArrayList<>();
        private final List<String> projectionIssues = new ArrayList<>();

        private ClosingVoucherAccumulator(VoucherClosingCheckRow row) {
            this.id = row.voucherId;
            this.internalNo = row.internalNo;
            this.formalNo = row.formalNo;
            this.status = row.status;
            this.voucherType = row.voucherType;
        }

        private boolean matches(VoucherClosingCheckRow row) {
            return Objects.equals(id, row.voucherId)
                && Objects.equals(internalNo, row.internalNo)
                && Objects.equals(formalNo, row.formalNo)
                && Objects.equals(status, row.status)
                && Objects.equals(voucherType, row.voucherType);
        }

        private ClosingVoucher toRecord() {
            return new ClosingVoucher(id, internalNo, formalNo, status, voucherType, debitTotal, creditTotal, entryCount,
                List.copyOf(subjectIssues), List.copyOf(combinationIssues), List.copyOf(requiredAuxiliaryIssues),
                List.copyOf(projectionIssues));
        }
    }
}
