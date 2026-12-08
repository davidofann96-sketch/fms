package com.fms.voucher;

import java.util.List;

/** 返回原导入动作可见的收据及定位，不携带凭证金额或分录正文。 */
public record VoucherImportBatchResult(String batchId, String status, int successCount, int failureCount,
    int validatedGroupCount, int validatedRowCount, int importedRowCount, List<VoucherImportError> errors,
    List<String> voucherIds, List<Group> groups) {

    public record Group(String importGroupNo, int ordinal, String status, int validatedRowCount,
        int importedRowCount, String voucherId, List<Row> rows, List<VoucherImportError> errors) { }

    public record Row(int rowNumber, String worksheet, String sourceLineNo, boolean validated) { }

    VoucherImportBatchResult withGroups(List<Group> results) {
        return new VoucherImportBatchResult(batchId, status, successCount, failureCount, validatedGroupCount,
            validatedRowCount, importedRowCount, errors, voucherIds, List.copyOf(results));
    }
}
