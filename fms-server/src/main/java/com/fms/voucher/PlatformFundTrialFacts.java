package com.fms.voucher;

import static com.fms.voucher.AccountingRuleTrial.Side.CREDIT;
import static com.fms.voucher.AccountingRuleTrial.Side.DEBIT;

import com.fms.tenant.AccountingStandard;
import com.fms.voucher.AccountingRuleTrial.Side;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 平台资金试算的归一化 12 原事实。事件版与实际字典由调用方绑定。 */
final class PlatformFundTrialFacts {
    enum Action { RECEIPT, PAYMENT, TRANSFER }
    enum Direction { IN, OUT }
    enum Authority { FUND_SOURCE, LINKED_UPSTREAM, LINKED_VOUCHER, UNRESOLVED, EXCEPTION }
    enum Role {
        RECEIPT_ACCOUNT, PAYMENT_ACCOUNT, TRANSFER_IN_ACCOUNT, TRANSFER_OUT_ACCOUNT, CONFIRMED_COUNTERPART;

        String sourceScope() { return "FUND_" + name(); }
    }

    static Map<Role, String> scopeByRole(Action action) {
        return switch (action) {
            case RECEIPT -> Map.of(Role.RECEIPT_ACCOUNT, Role.RECEIPT_ACCOUNT.sourceScope(),
                Role.CONFIRMED_COUNTERPART, Role.CONFIRMED_COUNTERPART.sourceScope());
            case PAYMENT -> Map.of(Role.PAYMENT_ACCOUNT, Role.PAYMENT_ACCOUNT.sourceScope(),
                Role.CONFIRMED_COUNTERPART, Role.CONFIRMED_COUNTERPART.sourceScope());
            case TRANSFER -> Map.of(Role.TRANSFER_IN_ACCOUNT, Role.TRANSFER_IN_ACCOUNT.sourceScope(),
                Role.TRANSFER_OUT_ACCOUNT, Role.TRANSFER_OUT_ACCOUNT.sourceScope());
        };
    }
    enum Rejection { CONFIRMATION_UNVERIFIED, ACCOUNT_LEGS_MISMATCH, LEG_DIRECTION, ACCOUNT_NOT_DISTINCT,
        LEG_CURRENCY_MISMATCH, LEG_AMOUNT_MISMATCH, AMOUNT_PRECISION, AMOUNT_MISMATCH, COUNTERPART_UNPROVEN,
        SUBJECT_VERSION_MISMATCH, AUXILIARY_UNVERIFIED, SOURCE_UNPROVEN, SOURCE_EXCEPTION, ACCOUNTING_SOURCE_MISMATCH }

    record Confirmation(String eventId, String version, LocalDate accountingDate, AccountingStandard standard, Action action,
                        String confirmationEvidenceRef, Money money, List<Leg> legs, Counterpart counterpart, Resolution resolution) { }

    record Leg(String key, String accountId, String accountEvidenceRef, String accountCurrency, boolean active, Direction direction,
               Money money, Selection selection) { }

    record Counterpart(String key, String counterpartyId, String evidenceRef, Selection selection) { }

    record Selection(int subjectYear, String subjectVersionCode, String subjectCode, String subjectEvidenceRef,
                     String auxiliaryVersionNo, String auxiliaryEvidenceRef, Set<String> requiredDimensions,
                     Map<String, String> auxiliaryValues) { }

    record Money(String currency, BigDecimal amount, String functionalCurrency, BigDecimal functionalAmount,
                 String amountEvidenceRef) {
        BigDecimal functionalSix() { return functionalAmount.setScale(6, RoundingMode.UNNECESSARY); }
    }

    record Resolution(Authority authority, String eventId, String eventVersion, String evidenceRef, Link link) { }

    record Link(String objectId, String objectVersion, Map<String, String> matchedLegs) { }

    record Effect(Role role, Side side, String sourceKey, String evidenceRef, Selection selection, Money money) { }

    record Trial(List<Effect> effects, Link linked, Rejection rejection) { }

    private static final BigDecimal MAX_AMOUNT = new BigDecimal("999999999999.999999");

    private PlatformFundTrialFacts() { }

    static Trial read(Confirmation confirmation) {
        try {
            return verified(confirmation);
        } catch (Unverified failure) {
            return new Trial(List.of(), null, failure.reason);
        }
    }

    private static Trial verified(Confirmation confirmation) {
        require(confirmation != null && complete(confirmation.eventId(), confirmation.version(),
                confirmation.confirmationEvidenceRef()) && confirmation.accountingDate() != null
                && confirmation.standard() != null && confirmation.action() != null, Rejection.CONFIRMATION_UNVERIFIED);
        requireMoney(confirmation.money());
        Action action = confirmation.action();
        List<Leg> legs = confirmation.legs();
        require(legs != null && legs.size() == (action == Action.TRANSFER ? 2 : 1)
            && (confirmation.counterpart() == null) == (action == Action.TRANSFER), Rejection.ACCOUNT_LEGS_MISMATCH);
        for (Leg leg : legs) {
            require(leg != null && leg.active() && complete(leg.key(), leg.accountId(), leg.accountEvidenceRef()),
                Rejection.ACCOUNT_LEGS_MISMATCH);
            require(leg.direction() != null, Rejection.LEG_DIRECTION);
            requireMoney(leg.money());
            requireSelection(leg.selection(), confirmation.accountingDate().getYear());
        }
        for (Leg leg : legs) {
            var expected = confirmation.money();
            var actual = leg.money();
            require(expected.currency().equals(actual.currency()) && actual.currency().equals(leg.accountCurrency())
                && expected.functionalCurrency().equals(actual.functionalCurrency()),
                Rejection.LEG_CURRENCY_MISMATCH);
            require(expected.amount().compareTo(actual.amount()) == 0
                && expected.functionalAmount().compareTo(actual.functionalAmount()) == 0, Rejection.LEG_AMOUNT_MISMATCH);
        }
        List<Effect> effects;
        if (action == Action.TRANSFER) {
            Leg first = legs.getFirst();
            Leg second = legs.getLast();
            require(!first.key().equals(second.key()) && !first.accountId().equals(second.accountId()),
                Rejection.ACCOUNT_NOT_DISTINCT);
            require(first.direction() != second.direction(), Rejection.LEG_DIRECTION);
            Leg incoming = first.direction() == Direction.IN ? first : second;
            Leg outgoing = first.direction() == Direction.OUT ? first : second;
            effects = List.of(effect(incoming, Role.TRANSFER_IN_ACCOUNT, DEBIT), effect(outgoing, Role.TRANSFER_OUT_ACCOUNT, CREDIT));
        } else {
            Leg leg = legs.getFirst();
            Counterpart counterpart = confirmation.counterpart();
            boolean receipt = action == Action.RECEIPT;
            require(leg.direction() == (receipt ? Direction.IN : Direction.OUT), Rejection.LEG_DIRECTION);
            require(complete(counterpart.key(), counterpart.counterpartyId(), counterpart.evidenceRef())
                && !leg.key().equals(counterpart.key()), Rejection.COUNTERPART_UNPROVEN);
            requireSelection(counterpart.selection(), confirmation.accountingDate().getYear());
            var other = new Effect(Role.CONFIRMED_COUNTERPART, receipt ? CREDIT : DEBIT, counterpart.key(),
                counterpart.evidenceRef(), counterpart.selection(), leg.money());
            effects = receipt ? List.of(effect(leg, Role.RECEIPT_ACCOUNT, DEBIT), other)
                : List.of(other, effect(leg, Role.PAYMENT_ACCOUNT, CREDIT));
        }
        require(effects.getFirst().selection().subjectVersionCode().equals(effects.getLast().selection().subjectVersionCode()),
            Rejection.SUBJECT_VERSION_MISMATCH);
        require(effects.getFirst().selection().auxiliaryVersionNo().equals(effects.getLast().selection().auxiliaryVersionNo()),
            Rejection.AUXILIARY_UNVERIFIED);
        return resolve(confirmation, effects);
    }

    private static Trial resolve(Confirmation confirmation, List<Effect> effects) {
        Resolution resolution = confirmation.resolution();
        require(resolution != null && resolution.authority() != null
            && resolution.authority() != Authority.UNRESOLVED, Rejection.SOURCE_UNPROVEN);
        require(resolution.authority() != Authority.EXCEPTION, Rejection.SOURCE_EXCEPTION);
        require(confirmation.eventId().equals(resolution.eventId()) && confirmation.version().equals(resolution.eventVersion())
            && complete(resolution.evidenceRef()), Rejection.ACCOUNTING_SOURCE_MISMATCH);
        Link link = resolution.link();
        if (resolution.authority() == Authority.FUND_SOURCE) {
            require(link == null, Rejection.ACCOUNTING_SOURCE_MISMATCH);
            return new Trial(effects, null, null);
        }
        var sourceLegs = confirmation.legs().stream().map(Leg::key).collect(java.util.stream.Collectors.toSet());
        require(link != null && complete(link.objectId(), link.objectVersion())
            && link.matchedLegs() != null && sourceLegs.equals(link.matchedLegs().keySet())
            && link.matchedLegs().values().stream().allMatch(PlatformFundTrialFacts::complete)
            && link.matchedLegs().values().stream().distinct().count() == sourceLegs.size(),
            Rejection.ACCOUNTING_SOURCE_MISMATCH);
        return new Trial(List.of(), link, null);
    }

    private static Effect effect(Leg leg, Role role, Side side) {
        return new Effect(role, side, leg.key(), leg.accountEvidenceRef(), leg.selection(), leg.money());
    }

    private static void requireSelection(Selection selection, int year) {
        require(selection != null && selection.subjectYear() == year && complete(selection.subjectVersionCode(),
            selection.subjectCode(), selection.subjectEvidenceRef()), Rejection.SUBJECT_VERSION_MISMATCH);
        require(complete(selection.auxiliaryVersionNo(), selection.auxiliaryEvidenceRef())
            && selection.requiredDimensions() != null && selection.auxiliaryValues() != null
            && selection.auxiliaryValues().keySet().containsAll(selection.requiredDimensions())
            && selection.auxiliaryValues().entrySet().stream().allMatch(entry -> complete(entry.getKey(), entry.getValue())),
            Rejection.AUXILIARY_UNVERIFIED);
    }

    private static void requireMoney(Money money) {
        require(money != null && complete(money.currency(), money.functionalCurrency(), money.amountEvidenceRef())
            && money.amount() != null && money.functionalAmount() != null, Rejection.AMOUNT_MISMATCH);
        require(money.amount().stripTrailingZeros().scale() <= 2, Rejection.AMOUNT_PRECISION);
        require(positive(money.amount(), 2) && positive(money.functionalAmount(), 6)
            && (!money.currency().equals(money.functionalCurrency()) || money.amount().compareTo(money.functionalAmount()) == 0),
            Rejection.AMOUNT_MISMATCH);
    }

    private static boolean positive(BigDecimal amount, int scale) {
        return amount != null && amount.signum() > 0 && amount.stripTrailingZeros().scale() <= scale
            && amount.compareTo(MAX_AMOUNT) <= 0;
    }

    private static boolean complete(String... values) {
        for (String value : values) if (value == null || value.isBlank()) return false;
        return true;
    }

    private static void require(boolean condition, Rejection reason) {
        if (!condition) throw new Unverified(reason);
    }

    private static final class Unverified extends RuntimeException {
        private final Rejection reason;
        private Unverified(Rejection reason) { this.reason = reason; }
    }
}
