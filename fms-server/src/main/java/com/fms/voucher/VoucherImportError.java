package com.fms.voucher;

public record VoucherImportError(
    int rowNumber,
    String message,
    String importGroupNo,
    String sourceLineNo
) {
    public VoucherImportError(int rowNumber, String message) {
        this(rowNumber, message, null, null);
    }
}
