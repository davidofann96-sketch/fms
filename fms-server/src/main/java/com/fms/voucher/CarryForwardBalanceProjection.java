package com.fms.voucher;

import com.fms.voucher.CarryForwardAccountingSource.Snapshot;
import com.fms.voucher.CarryForwardOpeningSource.OpeningFact;
import com.fms.voucher.CarryForwardPostedSource.Combination;
import com.fms.voucher.CarryForwardPostedSource.Header;
import com.fms.voucher.CarryForwardPostedSource.Line;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 基于同一次原账事实读取。阶段资格和原币仍须按实际来源证明，余额观察不能替代执行证明。 */
public final class CarryForwardBalanceProjection {
    private CarryForwardBalanceProjection() { }

    public enum SourceKind { SEALED_OPENING, POSTED_ENTRY }
    public enum GapKind { SUBJECT_IDENTITY, AMOUNT, OPENING_BOUNDARY, COMBINATION, CURRENCY }

    public record Subject(String versionCode, String rowId, String stableId, String subjectCode) { }
    public record Member(String dimTypeId, String valueId) { }
    public record NativeFact(SourceKind kind, String periodId, String objectKey, String itemKey) { }
    public record Gap(NativeFact fact, Subject subject, GapKind kind) { }

    public record Sides(BigDecimal debit, BigDecimal credit) {
        static final Sides ZERO = new Sides(BigDecimal.ZERO, BigDecimal.ZERO);

        Sides add(Sides other) {
            return new Sides(debit.add(other.debit), credit.add(other.credit));
        }

        boolean sameValue(Sides other) {
            return debit.compareTo(other.debit) == 0 && credit.compareTo(other.credit) == 0;
        }
    }

    public record Balance(Subject subject, List<Member> members, Sides opening, Sides posted, BigDecimal netDebit,
                          List<NativeFact> sources) { }

    public record Observation(String tenantCode, String periodId, LocalDate accountingDate,
                              List<Balance> subjects, List<Balance> combinations, List<Gap> unresolved) { }

    static Observation from(Snapshot input) {
        var projection = new Builder(input.opening().periodStart());
        for (OpeningFact row : input.opening().facts()) {
            if (row.leaf()) projection.opening(input.opening().periodId(), row);
        }
        for (var voucher : input.posted().vouchers()) {
            for (Line line : voucher.lines()) projection.posted(voucher.voucher(), line);
        }
        return new Observation(input.tenantCode(), input.periodId(), input.accountingDate(),
            projection.balances(projection.subjects), projection.balances(projection.combinations),
            List.copyOf(projection.unresolved));
    }

    private record BalanceKey(Subject subject, List<Member> members) { }

    private record Split(List<Member> members, Sides amount, String itemKey) { }

    private static final class Sum {
        private Sides opening = Sides.ZERO;
        private Sides posted = Sides.ZERO;
        private final List<NativeFact> sources = new ArrayList<>();

        private void add(NativeFact source, Sides amount) {
            if (source.kind() == SourceKind.SEALED_OPENING) opening = opening.add(amount);
            else posted = posted.add(amount);
            sources.add(source);
        }

        private Balance balance(BalanceKey key) {
            Sides total = opening.add(posted);
            return new Balance(key.subject(), key.members(), opening, posted, total.debit().subtract(total.credit()), List.copyOf(sources));
        }
    }

    private static final class Builder {
        private final LocalDate openingDate;
        private final Map<BalanceKey, Sum> subjects = new LinkedHashMap<>();
        private final Map<BalanceKey, Sum> combinations = new LinkedHashMap<>();
        private final List<Gap> unresolved = new ArrayList<>();

        private Builder(LocalDate openingDate) {
            this.openingDate = openingDate;
        }

        private void opening(String periodId, OpeningFact row) {
            var subject = new Subject(row.subjectVersionCode(), row.subjectId(), row.stableSubjectId(), row.subjectCode());
            var fact = new NativeFact(SourceKind.SEALED_OPENING, periodId, row.subjectCode(), null);
            Sides amount = amount(row.debit(), row.credit());
            if (amount == null) {
                unresolved.add(new Gap(fact, subject, GapKind.AMOUNT));
                return;
            }
            add(subjects, subject, List.of(), fact, amount);
            // 封存借贷列只证明本位币数值。原账币种和原币金额跟随独立有据来源。
            if (row.currencyCode() == null || row.originalAmount() == null) {
                unresolved.add(new Gap(fact, subject, GapKind.CURRENCY));
            }
            addSplits(fact, subject, amount, openingSplits(row, amount));
        }

        private void posted(Header header, Line row) {
            var fact = new NativeFact(SourceKind.POSTED_ENTRY, header.periodId(), Long.toString(header.voucherId()),
                Long.toString(row.entryId()));
            var identity = row.subjectIdentity();
            if (identity == null) {
                unresolved.add(new Gap(fact, null, GapKind.SUBJECT_IDENTITY));
                return;
            }
            var subject = new Subject(header.subjectVersion(), identity.rowId(), identity.stableId(), row.subjectCode());
            if (header.accountingDate().isBefore(openingDate)) {
                // 启用前凭证可能已包含在期初中。待实际迁移承接证据核实后再决定计算范围。
                unresolved.add(new Gap(fact, subject, GapKind.OPENING_BOUNDARY));
                return;
            }
            Sides amount = amount(row.debit(), row.credit());
            if (amount == null) {
                unresolved.add(new Gap(fact, subject, GapKind.AMOUNT));
                return;
            }
            add(subjects, subject, List.of(), fact, amount);
            unresolved.add(new Gap(fact, subject, GapKind.CURRENCY));
            addSplits(fact, subject, amount, postedSplits(row, amount));
        }

        private void addSplits(NativeFact fact, Subject subject, Sides total, List<Split> splits) {
            Sides combined = Sides.ZERO;
            if (splits != null) {
                for (Split split : splits) combined = combined.add(split.amount());
            }
            // 辅助组合必须覆盖原借贷两侧，旧扁平字段以及只核实净额都不足以重建组合。
            if (splits == null || !combined.sameValue(total)) {
                unresolved.add(new Gap(fact, subject, GapKind.COMBINATION));
                return;
            }
            for (Split split : splits) {
                var source = new NativeFact(fact.kind(), fact.periodId(), fact.objectKey(), split.itemKey());
                add(combinations, subject, split.members(), source, split.amount());
            }
        }

        private static void add(Map<BalanceKey, Sum> book, Subject subject, List<Member> members, NativeFact fact, Sides amount) {
            book.computeIfAbsent(new BalanceKey(subject, members), key -> new Sum()).add(fact, amount);
        }

        private List<Balance> balances(Map<BalanceKey, Sum> facts) {
            return facts.entrySet().stream().map(row -> row.getValue().balance(row.getKey())).toList();
        }
    }

    private static List<Split> openingSplits(OpeningFact row, Sides total) {
        if (row.combinations().isEmpty()) {
            return row.detailsWereNull() || !row.flatDetails().isEmpty() ? null : List.of(new Split(List.of(), total, null));
        }
        boolean debit = "借".equals(row.balanceDirection());
        boolean credit = "贷".equals(row.balanceDirection());
        if (!debit && !credit || debit && total.credit().signum() != 0 || credit && total.debit().signum() != 0) return null;
        var splits = new ArrayList<Split>();
        var keys = new HashSet<String>();
        for (var combination : row.combinations()) {
            if (combination == null || missing(combination.key()) || !keys.add(combination.key()) || combination.amount() == null) return null;
            List<Member> members = members(combination.items().stream().map(item -> new Member(item.dimTypeId(), item.valueId())).toList());
            if (members == null) return null;
            Sides amounts = debit ? new Sides(combination.amount(), BigDecimal.ZERO) : new Sides(BigDecimal.ZERO, combination.amount());
            splits.add(new Split(members, amounts, combination.key()));
        }
        return splits;
    }

    private static List<Split> postedSplits(Line row, Sides total) {
        if (row.combinations().isEmpty()) {
            return !Integer.valueOf(0).equals(row.auxiliariesWereNull()) || !row.flatAuxiliaries().isEmpty()
                ? null : List.of(new Split(List.of(), total, Long.toString(row.entryId())));
        }
        var byId = new LinkedHashMap<Long, List<Combination>>();
        for (Combination combination : row.combinations()) {
            if (combination.id() == null || combination.id() <= 0 || combination.ordinal() == null
                || combination.ordinal() < 1 || missing(combination.key())) return null;
            byId.computeIfAbsent(combination.id(), key -> new ArrayList<>()).add(combination);
        }
        var splits = new ArrayList<Split>();
        var usedKeys = new HashSet<String>();
        var usedOrdinals = new HashSet<Integer>();
        for (var values : byId.values()) {
            var first = values.getFirst();
            Sides amounts = amount(first.debit(), first.credit());
            if (amounts == null || !usedKeys.add(first.key()) || !usedOrdinals.add(first.ordinal())) return null;
            var parts = new ArrayList<Member>();
            for (var value : values) {
                Sides actual = amount(value.debit(), value.credit());
                if (!first.key().equals(value.key()) || !first.ordinal().equals(value.ordinal())
                    || actual == null || !amounts.sameValue(actual)) return null;
                if (value.dimTypeId() != null || value.valueId() != null) {
                    parts.add(new Member(value.dimTypeId(), value.valueId() == null ? null : value.valueId().toString()));
                } else if (values.size() != 1) {
                    return null;
                }
            }
            List<Member> members = members(parts);
            if (members == null) return null;
            splits.add(new Split(members, amounts, row.entryId() + ":" + first.id()));
        }
        return splits;
    }

    private static List<Member> members(List<Member> original) {
        var dimensions = new HashSet<String>();
        var canonical = new ArrayList<Member>();
        for (Member member : original) {
            if (missing(member.dimTypeId()) || !positiveValueId(member.valueId()) || !dimensions.add(member.dimTypeId())) return null;
            canonical.add(member);
        }
        canonical.sort(Comparator.comparing(Member::dimTypeId));
        return List.copyOf(canonical);
    }

    private static boolean positiveValueId(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,18}")) return false;
        try {
            return Long.parseLong(value) > 0;
        } catch (NumberFormatException outOfRange) {
            return false;
        }
    }

    private static Sides amount(BigDecimal debit, BigDecimal credit) {
        return debit == null || credit == null ? null : new Sides(debit, credit);
    }

    private static boolean missing(String value) {
        return value == null || value.isBlank();
    }
}
