package com.fms.external;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

class ExternalRuleSimulator {
    ExternalRuleSimulationResult simulate(ExternalRuleVersion rule, ExternalRuleSample sample) {
        if (rule == null || sample == null || sample.amount() == null || sample.amount().signum() <= 0) {
            throw new IllegalArgumentException("规则模拟样例不完整");
        }
        ExternalMappingAmountCalculator calculator = new ExternalMappingAmountCalculator();
        List<ExternalRuleSimulationEntry> output = new ArrayList<>();
        BigDecimal debit = BigDecimal.ZERO;
        BigDecimal credit = BigDecimal.ZERO;
        for (ExternalMappingEntry entry : rule.entries().stream()
            .sorted(Comparator.comparingInt(ExternalMappingEntry::sequence)).toList()) {
            if (!entry.direction().equals("DEBIT") && !entry.direction().equals("CREDIT")) {
                throw new IllegalArgumentException("规则分录方向不合法");
            }
            List<ExternalCalculatedAmount> amounts = calculator.calculateLines(
                entry.amountSource(), entry.aggregation(), entry.groupBy(), sample.details(),
                sample.amount(), sample.taxAmount(), entry.fixedAmount()
            );
            for (ExternalCalculatedAmount calculated : amounts) {
                if (calculated.amount() == null || calculated.amount().signum() < 0) {
                    throw new IllegalArgumentException("规则模拟金额不能为负数");
                }
                output.add(new ExternalRuleSimulationEntry(
                    entry.sequence(), entry.subjectCode(), entry.direction(), calculated.key(), calculated.amount()
                ));
                if (entry.direction().equals("DEBIT")) {
                    debit = debit.add(calculated.amount());
                } else {
                    credit = credit.add(calculated.amount());
                }
            }
        }
        return new ExternalRuleSimulationResult(
            output, debit, credit, debit.compareTo(credit) == 0 && !output.isEmpty()
        );
    }
}
