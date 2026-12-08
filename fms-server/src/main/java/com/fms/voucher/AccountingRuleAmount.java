package com.fms.voucher;

import com.fms.common.exception.BusinessException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import org.springframework.http.HttpStatus;

/** 统一制证的中间金额。只有规则显式 ROUND 或业务确认点才可舍入。 */
final class AccountingRuleAmount implements Comparable<AccountingRuleAmount> {
    private static final int MAX_COMPONENT_BITS = 4096;
    // 10^1233 能放进4096位。先核指数再构造幂，避免超大输入先耗尽内存。
    private static final int MAX_DECIMAL_EXPONENT = 1233;
    private static final BigInteger TEN = BigInteger.TEN;
    static final AccountingRuleAmount ZERO = new AccountingRuleAmount(BigInteger.ZERO, BigInteger.ONE);

    private final BigInteger numerator;
    private final BigInteger denominator;

    private AccountingRuleAmount(BigInteger numerator, BigInteger denominator) {
        this.numerator = numerator;
        this.denominator = denominator;
    }

    static AccountingRuleAmount of(BigDecimal value) {
        if (value == null) throw amountError("制证规则缺少数值");
        if (value.signum() == 0) return ZERO;
        if (value.scale() < -MAX_DECIMAL_EXPONENT) throw capacity();
        var normalized = value.stripTrailingZeros();
        BigInteger unscaled = normalized.unscaledValue();
        int scale = normalized.scale();
        if (scale < 0) {
            // 负scale的十进制数是整数。先判断指数，避免对Integer.MIN_VALUE取反。
            if (scale < -MAX_DECIMAL_EXPONENT || unscaled.abs().bitLength() > MAX_COMPONENT_BITS) throw capacity();
            return reduced(unscaled.multiply(TEN.pow(-scale)), BigInteger.ONE);
        }
        // 非零末位不可能同时含2和5，约分后至少保留一侧的完整scale次幂。
        if (scale > MAX_COMPONENT_BITS || (long) unscaled.abs().bitLength() > (long) MAX_COMPONENT_BITS + 4L * scale) {
            throw capacity();
        }
        return reduced(unscaled, TEN.pow(scale));
    }

    AccountingRuleAmount add(AccountingRuleAmount other) {
        BigInteger common = denominator.gcd(other.denominator);
        BigInteger left = denominator.divide(common);
        BigInteger right = other.denominator.divide(common);
        return reduced(numerator.multiply(right).add(other.numerator.multiply(left)), left.multiply(other.denominator));
    }

    AccountingRuleAmount subtract(AccountingRuleAmount other) {
        return add(other.negate());
    }

    AccountingRuleAmount negate() {
        return new AccountingRuleAmount(numerator.negate(), denominator);
    }

    AccountingRuleAmount abs() {
        return numerator.signum() < 0 ? negate() : this;
    }

    AccountingRuleAmount multiply(AccountingRuleAmount other) {
        return reduced(numerator.multiply(other.numerator), denominator.multiply(other.denominator));
    }

    AccountingRuleAmount divide(AccountingRuleAmount other) {
        if (other.numerator.signum() == 0) throw amountError("制证规则金额表达式不能除以零");
        return reduced(numerator.multiply(other.denominator), denominator.multiply(other.numerator));
    }

    AccountingRuleAmount round(int scale) {
        return of(confirm(scale));
    }

    BigDecimal confirm(int scale) {
        requireScale(scale);
        // HALF_UP在恰好一半时远离零，负金额与正金额遵循同一口径。
        return new BigDecimal(numerator).divide(new BigDecimal(denominator), scale, RoundingMode.HALF_UP);
    }

    BigDecimal exactDecimal() {
        try {
            return new BigDecimal(numerator).divide(new BigDecimal(denominator));
        } catch (ArithmeticException nonTerminating) {
            throw amountError("该业务金额无法无损表示为十进制，请核对规则的显式舍入口径");
        }
    }

    static void requireScale(int scale) {
        if (scale < -MAX_COMPONENT_BITS || scale > MAX_COMPONENT_BITS) throw capacity();
    }

    @Override
    public int compareTo(AccountingRuleAmount other) {
        return numerator.multiply(other.denominator).compareTo(other.numerator.multiply(denominator));
    }

    private static AccountingRuleAmount reduced(BigInteger numerator, BigInteger denominator) {
        if (numerator.signum() == 0) return ZERO;
        BigInteger common = numerator.gcd(denominator);
        if (denominator.signum() < 0) common = common.negate();
        BigInteger reducedNumerator = numerator.divide(common);
        BigInteger reducedDenominator = denominator.divide(common);
        if (reducedNumerator.abs().bitLength() > MAX_COMPONENT_BITS
            || reducedDenominator.bitLength() > MAX_COMPONENT_BITS) throw capacity();
        return new AccountingRuleAmount(reducedNumerator, reducedDenominator);
    }

    private static BusinessException capacity() {
        return amountError("制证规则金额计算超出精确数值容量");
    }

    private static BusinessException amountError(String message) {
        return new BusinessException(2403, message, HttpStatus.BAD_REQUEST);
    }
}
