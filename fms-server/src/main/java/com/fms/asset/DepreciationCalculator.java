package com.fms.asset;

import com.fms.common.exception.BusinessException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class DepreciationCalculator {
    private static final BigDecimal TWELVE = new BigDecimal("12");

    public DepreciationCalculation calculate(DepreciationCalculationInput input) {
        BigDecimal maximumAccumulated = input.capitalizationValue().subtract(input.residualValue());
        BigDecimal remainingDepreciable = maximumAccumulated.subtract(input.accumulatedDepreciation()).max(BigDecimal.ZERO);
        int usefulMonths = input.usefulYears() * 12;
        if (remainingDepreciable.signum() == 0 || input.usedMonths() >= usefulMonths) {
            return result(input, BigDecimal.ZERO, maximumAccumulated);
        }

        BigDecimal candidate = switch (input.method()) {
            case "平均年限法" -> maximumAccumulated.divide(BigDecimal.valueOf(usefulMonths), 12, RoundingMode.HALF_UP);
            case "工作量法" -> workloadAmount(input, maximumAccumulated);
            case "双倍余额递减法" -> doubleDecliningAmount(input, remainingDepreciable, usefulMonths);
            case "年数总和法" -> sumOfYearsAmount(input, maximumAccumulated);
            default -> throw new BusinessException(4650, "不支持的折旧方法：" + input.method(), HttpStatus.BAD_REQUEST);
        };
        BigDecimal amount = candidate.min(remainingDepreciable).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
        if (amount.compareTo(remainingDepreciable) > 0) amount = remainingDepreciable.setScale(2, RoundingMode.HALF_UP);
        return result(input, amount, maximumAccumulated);
    }

    private BigDecimal workloadAmount(DepreciationCalculationInput input, BigDecimal maximumAccumulated) {
        if (input.totalWorkload() == null || input.totalWorkload().signum() <= 0 || input.currentWorkload() == null) {
            throw new BusinessException(4651, "工作量法缺少有效工作量", HttpStatus.BAD_REQUEST);
        }
        return maximumAccumulated.multiply(input.currentWorkload())
            .divide(input.totalWorkload(), 12, RoundingMode.HALF_UP);
    }

    private BigDecimal doubleDecliningAmount(
        DepreciationCalculationInput input,
        BigDecimal remainingDepreciable,
        int usefulMonths
    ) {
        int remainingMonths = usefulMonths - input.usedMonths();
        if (remainingMonths <= 24) {
            return remainingDepreciable.divide(BigDecimal.valueOf(remainingMonths), 12, RoundingMode.HALF_UP);
        }
        BigDecimal netValue = input.capitalizationValue().subtract(input.accumulatedDepreciation());
        return netValue.multiply(new BigDecimal("2"))
            .divide(BigDecimal.valueOf(input.usefulYears()), 12, RoundingMode.HALF_UP)
            .divide(TWELVE, 12, RoundingMode.HALF_UP);
    }

    private BigDecimal sumOfYearsAmount(DepreciationCalculationInput input, BigDecimal maximumAccumulated) {
        int depreciationYear = Math.min(input.usedMonths() / 12, input.usefulYears() - 1);
        int remainingYears = input.usefulYears() - depreciationYear;
        int sumOfYears = input.usefulYears() * (input.usefulYears() + 1) / 2;
        return maximumAccumulated.multiply(BigDecimal.valueOf(remainingYears))
            .divide(BigDecimal.valueOf(sumOfYears), 12, RoundingMode.HALF_UP)
            .divide(TWELVE, 12, RoundingMode.HALF_UP);
    }

    private DepreciationCalculation result(
        DepreciationCalculationInput input,
        BigDecimal amount,
        BigDecimal maximumAccumulated
    ) {
        BigDecimal accumulatedAfter = input.accumulatedDepreciation().add(amount).min(maximumAccumulated)
            .setScale(2, RoundingMode.HALF_UP);
        BigDecimal netValueAfter = input.capitalizationValue().subtract(accumulatedAfter).setScale(2, RoundingMode.HALF_UP);
        return new DepreciationCalculation(amount.setScale(2, RoundingMode.HALF_UP), accumulatedAfter, netValueAfter,
            accumulatedAfter.compareTo(maximumAccumulated.setScale(2, RoundingMode.HALF_UP)) >= 0);
    }
}
