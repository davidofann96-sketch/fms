package com.fms.voucher;

import java.math.BigDecimal;
import java.util.List;

record VoucherTemplateEntryRecord(
    int lineNo,
    String subjectCode,
    String subjectName,
    String summary,
    String direction,
    BigDecimal amount,
    List<VoucherEntryAuxiliaryRecord> auxiliaries,
    List<VoucherEntryRequest.Combination> combinations
) {
    VoucherTemplateEntryRecord(int lineNo, String subjectCode, String subjectName, String summary, String direction,
        BigDecimal amount, List<VoucherEntryAuxiliaryRecord> auxiliaries) {
        this(lineNo, subjectCode, subjectName, summary, direction, amount, auxiliaries, null);
    }

    VoucherTemplateEntryResponse toResponse() {
        return new VoucherTemplateEntryResponse(
            lineNo,
            subjectCode,
            subjectName,
            summary,
            direction,
            amount,
            auxiliaries == null ? List.of() : auxiliaries.stream().map(VoucherEntryAuxiliaryRecord::toResponse).toList(),
            combinations
        );
    }
}
