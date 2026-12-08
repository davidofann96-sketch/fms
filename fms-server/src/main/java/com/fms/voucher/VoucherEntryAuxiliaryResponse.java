package com.fms.voucher;

public record VoucherEntryAuxiliaryResponse(
    String dimCode,
    String dimName,
    String valueCode,
    String valueName
) {
}
