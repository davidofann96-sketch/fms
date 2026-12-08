package com.fms.asset;

import com.fms.voucher.VoucherEntryAuxiliaryRequest;
import java.math.BigDecimal;
import java.util.List;

public record FixedAssetPostingEntry(
    String subjectCode,
    String subjectName,
    String summary,
    BigDecimal debitAmount,
    BigDecimal creditAmount,
    List<VoucherEntryAuxiliaryRequest> auxiliaries
) {
}
