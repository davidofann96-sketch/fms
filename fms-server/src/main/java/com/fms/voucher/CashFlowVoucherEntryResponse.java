package com.fms.voucher;

import java.math.BigDecimal;

/** 已记账且已关联现金流量项目的凭证分录，供财务报表模块汇总。 */
public record CashFlowVoucherEntryResponse(
    String cashFlowItemKey,
    BigDecimal amount
) {
}
