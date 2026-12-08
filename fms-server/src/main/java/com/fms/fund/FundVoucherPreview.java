package com.fms.fund;

import java.time.LocalDate;
import java.util.List;

public record FundVoucherPreview(
    String transactionNo,
    String businessType,
    Long templateId,
    String templateName,
    LocalDate voucherDate,
    String voucherType,
    String summary,
    List<FundVoucherPreviewEntry> entries,
    List<String> warnings
) {
}
