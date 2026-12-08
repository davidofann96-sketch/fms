package com.fms.voucher;

import java.util.List;

public record VoucherImportResult(
    int successCount,
    int failureCount,
    List<VoucherImportError> errors,
    List<VoucherResponse> importedVouchers,
    int validatedGroupCount,
    int validatedRowCount,
    int importedRowCount
) {
    public VoucherImportResult(int successCount, int failureCount, List<VoucherImportError> errors,
        List<VoucherResponse> importedVouchers) {
        this(successCount, failureCount, errors, importedVouchers, successCount,
            importedVouchers.stream().mapToInt(voucher -> voucher.entries().size()).sum(),
            importedVouchers.stream().mapToInt(voucher -> voucher.entries().size()).sum());
    }
}
