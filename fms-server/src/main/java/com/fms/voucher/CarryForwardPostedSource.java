package com.fms.voucher;

import com.fms.subject.AccountingSubjectService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** 当前企业的已记账原凭证事实。金额、辅助组合和来源身份均保留持久原值。 */
@Service
public class CarryForwardPostedSource {
    private final VoucherService vouchers;
    private final AccountingSubjectService subjects;

    public CarryForwardPostedSource(VoucherService vouchers, AccountingSubjectService subjects) {
        this.vouchers = vouchers;
        this.subjects = subjects;
    }

    public record Header(long voucherId, String periodId, LocalDate accountingDate, String subjectVersion,
                         Integer submissionVersion, String formalNo, String postedAt, Integer everPosted,
                         String source, String sourceNo, Integer sourceVersion) { }

    public record FlatAuxiliary(Integer ordinal, String dimCode, String valueCode) { }
    public record Combination(Long id, Integer ordinal, String key, BigDecimal debit, BigDecimal credit,
                              String dimTypeId, Long valueId, String dimCode, String valueCode) { }

    public record SubjectIdentity(String rowId, String stableId) { }

    public record Line(long entryId, int ordinal, String subjectCode, BigDecimal debit, BigDecimal credit,
                       Integer auxiliariesWereNull, List<FlatAuxiliary> flatAuxiliaries,
                       List<Combination> combinations, SubjectIdentity subjectIdentity) { }

    public record Fact(Header voucher, List<Line> lines) { }

    public record Snapshot(int year, LocalDate throughDate, List<Fact> vouchers) { }

    public Snapshot read(AccountingBusinessReadScope scope, LocalDate throughDate) {
        if (scope == null) throw unknown();
        scope.requireCarryForwardFacts();
        if (throughDate == null || throughDate.getYear() != scope.getYear()) throw unknown();
        var source = vouchers.readLedgerSource(scope, scope.getYear(), throughDate.getMonthValue(), false, throughDate);
        var facts = source.facts();
        var auxiliaries = new LinkedHashMap<Long, List<FlatAuxiliary>>();
        var combinations = new LinkedHashMap<Long, List<Combination>>();
        var lines = new LinkedHashMap<Long, List<Line>>();
        var versionsByVoucher = new LinkedHashMap<Long, String>();
        for (var voucher : facts.vouchers()) {
            if (voucher == null || !positive(voucher.voucherId) || voucher.versionCode == null || voucher.versionCode.isBlank()
                || versionsByVoucher.putIfAbsent(voucher.voucherId, voucher.versionCode) != null) throw unknown();
        }
        var identitiesByVersion = new LinkedHashMap<String, Map<String, SubjectIdentity>>();
        for (var original : facts.auxiliaries()) {
            if (original == null || !positive(original.entryId)) throw unknown();
            append(auxiliaries, original.entryId,
                new FlatAuxiliary(original.auxiliaryOrdinal, original.dimCode, original.valueCode));
        }
        for (var original : facts.combinations()) {
            if (original == null || !positive(original.entryId)) throw unknown();
            append(combinations, original.entryId, new Combination(original.combinationId, original.combinationOrdinal,
                original.combinationKey, original.debit, original.credit, original.dimTypeId, original.valueId,
                original.dimCode, original.valueCode));
        }
        for (var original : facts.entries()) {
            if (original == null || !positive(original.entryId) || !positive(original.voucherId)
                || original.entryOrdinal == null || original.entryOrdinal < 1) throw unknown();
            String version = versionsByVoucher.get(original.voucherId);
            if (version == null) throw unknown();
            var identities = identitiesByVersion.computeIfAbsent(version, code -> subjectIdentities(scope, code));
            // 原事实按凭证留存版本解析。缺证保留原科目码和金额，调用方不能据此生成分录或证明为零。
            SubjectIdentity subject = original.subjectCode == null ? null : identities.get(original.subjectCode);
            append(lines, original.voucherId, new Line(original.entryId, original.entryOrdinal,
                original.subjectCode, original.debitAmount, original.creditAmount, original.auxiliariesIsNull,
                take(auxiliaries, original.entryId), take(combinations, original.entryId), subject));
        }
        var result = new ArrayList<Fact>();
        for (var original : facts.vouchers()) {
            if (original == null || !positive(original.voucherId) || !"已记账".equals(original.status)
                || original.voucherDate == null || original.voucherDate.isAfter(throughDate)
                || !Integer.valueOf(1).equals(original.ledgerPeriodMatches) || !Integer.valueOf(0).equals(original.entriesIsNull)) {
                throw unknown();
            }
            List<Line> entries = take(lines, original.voucherId);
            if (entries.isEmpty()) throw unknown();
            var header = new Header(original.voucherId, periodId(original.periodId),
                original.voucherDate, original.versionCode, original.submissionVersion, original.formalNo, original.postedAt,
                original.everPosted, original.source, original.sourceNo, original.sourceVersion);
            result.add(new Fact(header, entries));
        }
        if (!lines.isEmpty() || !auxiliaries.isEmpty() || !combinations.isEmpty()) throw unknown();
        scope.checkCurrentAction();
        return new Snapshot(scope.getYear(), throughDate, List.copyOf(result));
    }

    private Map<String, SubjectIdentity> subjectIdentities(AccountingBusinessReadScope scope, String version) {
        var result = new LinkedHashMap<String, SubjectIdentity>();
        var seen = new java.util.HashSet<String>();
        for (var subject : subjects.findBusinessSubjects(scope, version)) {
            if (!scope.getTenantCode().equals(subject.tenantCode()) || scope.getYear() != subject.year()
                || !version.equals(subject.versionCode()) || subject.subjectCode() == null
                || !seen.add(subject.subjectCode())) throw unknown();
            if (persistenceId(subject.subjectId()) && persistenceId(subject.stableSubjectId())) {
                result.put(subject.subjectCode(), new SubjectIdentity(subject.subjectId(), subject.stableSubjectId()));
            }
        }
        return result;
    }

    private static <T> void append(Map<Long, List<T>> data, long id, T fact) {
        data.computeIfAbsent(id, key -> new ArrayList<>()).add(fact);
    }

    private static <T> List<T> take(Map<Long, List<T>> data, long id) {
        var stored = data.remove(id);
        return stored == null ? List.of() : List.copyOf(stored);
    }

    private static boolean positive(Long id) {
        return id != null && id > 0;
    }

    private static boolean persistenceId(String id) {
        if (id == null || !id.matches("[1-9][0-9]{0,18}")) return false;
        try {
            return Long.parseLong(id) > 0;
        } catch (NumberFormatException outOfRange) {
            return false;
        }
    }

    private static String periodId(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > 256) throw unknown();
        String id = new String(bytes, StandardCharsets.UTF_8);
        if (!Arrays.equals(bytes, id.getBytes(StandardCharsets.UTF_8))) throw unknown();
        return id;
    }

    private static TenantLifecycleFenceException unknown() {
        return new TenantLifecycleFenceException("期末结转无法核实已记账凭证及其原分录覆盖");
    }
}
