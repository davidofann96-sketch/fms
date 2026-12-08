package com.fms.voucher;

record VoucherEntryAuxiliaryRecord(
    String dimCode,
    String dimName,
    String valueCode,
    String valueName
) {
    VoucherEntryAuxiliaryResponse toResponse() {
        return new VoucherEntryAuxiliaryResponse(dimCode, dimName, valueCode, valueName);
    }
}
