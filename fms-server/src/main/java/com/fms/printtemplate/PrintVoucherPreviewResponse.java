package com.fms.printtemplate;

import com.fms.voucher.VoucherEntryResponse;
import java.time.LocalDate;
import java.util.List;

public record PrintVoucherPreviewResponse(
    @com.fasterxml.jackson.databind.annotation.JsonSerialize(using = com.fasterxml.jackson.databind.ser.std.ToStringSerializer.class)
    long voucherId,
    String companyName,
    String voucherNo,
    LocalDate voucherDate,
    String voucherType,
    String summary,
    String createdBy,
    String reviewedBy,
    String postedBy,
    List<VoucherEntryResponse> entries,
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
    Integer attachmentCount,
    String voucherInternalNo,
    String debitSubject,
    String creditSubject
) {
    public PrintVoucherPreviewResponse(long voucherId, String companyName, String voucherNo, LocalDate voucherDate,
        String voucherType, String summary, String createdBy, String reviewedBy, String postedBy,
        List<VoucherEntryResponse> entries, Integer attachmentCount) {
        this(voucherId, companyName, voucherNo, voucherDate, voucherType, summary, createdBy, reviewedBy,
            postedBy, entries, attachmentCount, null, null, null);
    }

    public PrintVoucherPreviewResponse(long voucherId, String companyName, String voucherNo, LocalDate voucherDate,
        String voucherType, String summary, String createdBy, String reviewedBy, String postedBy,
        List<VoucherEntryResponse> entries) {
        this(voucherId, companyName, voucherNo, voucherDate, voucherType, summary, createdBy, reviewedBy, postedBy, entries, null);
    }
}
