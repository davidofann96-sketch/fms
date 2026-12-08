package com.fms.fund;

import java.math.BigDecimal;
import java.util.List;
import com.fms.voucher.VoucherEntryAuxiliaryRequest;

public record FundVoucherPreviewEntry(
    String subjectCode,
    String subjectName,
    String summary,
    BigDecimal debitAmount,
    BigDecimal creditAmount,
    List<VoucherEntryAuxiliaryRequest> auxiliaries
) {
}
