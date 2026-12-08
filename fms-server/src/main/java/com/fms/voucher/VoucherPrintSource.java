package com.fms.voucher;

import java.util.List;

/** 07在本企逐张打印授权下读取的来源。历史签字取当时主档快照，缺失时保留未知。 */
public final class VoucherPrintSource {
    private final VoucherResponse voucher;
    private final Long draftRevision;
    private final String createdBy;
    private final String reviewedBy;
    private final String postedBy;

    VoucherPrintSource(VoucherResponse voucher, VoucherCoreRow.Voucher header) {
        this.voucher = voucher;
        this.draftRevision = header.draftRevision;
        this.createdBy = header.createdBy;
        this.reviewedBy = header.reviewedBy;
        this.postedBy = header.postedBy;
    }

    public VoucherResponse voucher() { return voucher; }
    public Long draftRevision() { return draftRevision; }
    public String createdBy() { return createdBy; }
    public String reviewedBy() { return reviewedBy; }
    public String postedBy() { return postedBy; }

    public List<Long> entryIds() {
        return voucher.entries() == null ? List.of() : voucher.entries().stream().map(VoucherEntryResponse::entryId).toList();
    }

    public String debitSubject() { return directionSubject(true); }
    public String creditSubject() { return directionSubject(false); }

    /** 同一凭证的企业、年度、版本固定，原分录编码定位版内科目。红字仍属原金额列，多科目或快照不一致时留空。 */
    private String directionSubject(boolean debit) {
        if (voucher.year() <= 0 || voucher.versionCode() == null || voucher.versionCode().isBlank()
            || voucher.entries() == null) return null;
        String code = null;
        String name = null;
        for (VoucherEntryResponse entry : voucher.entries()) {
            if (entry.debitAmount() == null || entry.creditAmount() == null) return null;
            if ((debit ? entry.debitAmount() : entry.creditAmount()).signum() == 0) continue;
            if ((debit ? entry.creditAmount() : entry.debitAmount()).signum() != 0
                || entry.subjectCode() == null || entry.subjectCode().isBlank()
                || entry.subjectName() == null || entry.subjectName().isBlank()) return null;
            if (code != null && (!code.equals(entry.subjectCode()) || !name.equals(entry.subjectName()))) return null;
            code = entry.subjectCode();
            name = entry.subjectName();
        }
        return code == null ? null : code + " " + name;
    }
}
