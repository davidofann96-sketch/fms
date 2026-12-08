package com.fms.voucher;

import java.math.BigDecimal;
import java.util.List;

public record VoucherTemplateEntryRequest(
    String subjectCode,
    String summary,
    String direction,
    BigDecimal amount,
    List<VoucherEntryAuxiliaryRequest> auxiliaries,
    List<VoucherEntryRequest.Combination> combinations
) {
    public VoucherTemplateEntryRequest(String subjectCode, String summary, String direction, BigDecimal amount,
        List<VoucherEntryAuxiliaryRequest> auxiliaries) {
        this(subjectCode, summary, direction, amount, auxiliaries, null);
    }
}
