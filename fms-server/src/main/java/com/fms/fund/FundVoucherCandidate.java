package com.fms.fund;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record FundVoucherCandidate(
    long voucherId,
    String voucherNo,
    LocalDate voucherDate,
    String summary,
    String voucherStatus,
    BigDecimal amount,
    List<String> matchReasons
) {
    public FundVoucherCandidate { matchReasons = List.copyOf(matchReasons); }
}
