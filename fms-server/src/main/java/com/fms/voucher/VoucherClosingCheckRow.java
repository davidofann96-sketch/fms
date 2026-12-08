package com.fms.voucher;

import java.math.BigDecimal;

/** 结账预检的凭证主档与分录左联接原始行，NULL金额和无分录行须由业务层显式判别。 */
public final class VoucherClosingCheckRow {
    public Long voucherId;
    public String internalNo;
    public String formalNo;
    public String status;
    public String voucherType;
    public String versionCode;
    public boolean periodMismatch;
    public String subjectCode;
    public Long entryId;
    public Long entryVoucherId;
    public Integer entryOrdinal;
    public BigDecimal debitAmount;
    public BigDecimal creditAmount;
    public Integer subjectLeaf;
    public Integer subjectEnabled;
    public String subjectYearStatus;
    public String subjectVersionStatus;
    public Integer subjectVersionRetired;
}
