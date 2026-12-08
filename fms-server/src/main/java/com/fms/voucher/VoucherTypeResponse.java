package com.fms.voucher;

public record VoucherTypeResponse(
    String tenantCode,
    String typeCode,
    String typeName,
    String voucherWord,
    String numberPrefix,
    String numberRule,
    boolean defaultType,
    boolean enabled,
    boolean systemPreset
) {
}
