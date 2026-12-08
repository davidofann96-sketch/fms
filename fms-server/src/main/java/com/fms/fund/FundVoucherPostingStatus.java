package com.fms.fund;

import java.time.LocalDate;

public record FundVoucherPostingStatus(
    String transactionNo,
    String postingStatus,
    long voucherId,
    String voucherNo,
    String voucherStatus,
    LocalDate voucherDate
) {
}
