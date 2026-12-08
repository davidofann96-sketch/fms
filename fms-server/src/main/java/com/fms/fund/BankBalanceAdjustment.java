package com.fms.fund;

import java.math.BigDecimal;

public record BankBalanceAdjustment(
    long reconciliationId,
    BigDecimal companyBookBalance,
    BigDecimal bankStatementBalance,
    BigDecimal bankReceivedCompanyUnreceived,
    BigDecimal bankPaidCompanyUnpaid,
    BigDecimal companyReceivedBankUnreceived,
    BigDecimal companyPaidBankUnpaid,
    BigDecimal adjustedCompanyBalance,
    BigDecimal adjustedBankBalance,
    BigDecimal difference
) {
}
