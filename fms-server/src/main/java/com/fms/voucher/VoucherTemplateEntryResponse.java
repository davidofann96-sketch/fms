package com.fms.voucher;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.util.List;

public record VoucherTemplateEntryResponse(
    int lineNo,
    String subjectCode,
    String subjectName,
    String summary,
    String direction,
    BigDecimal amount,
    List<VoucherEntryAuxiliaryResponse> auxiliaries,
    @JsonInclude(JsonInclude.Include.NON_NULL) List<VoucherEntryRequest.Combination> combinations
) {
    public VoucherTemplateEntryResponse(int lineNo, String subjectCode, String subjectName, String summary,
        String direction, BigDecimal amount, List<VoucherEntryAuxiliaryResponse> auxiliaries) {
        this(lineNo, subjectCode, subjectName, summary, direction, amount, auxiliaries, null);
    }
}
