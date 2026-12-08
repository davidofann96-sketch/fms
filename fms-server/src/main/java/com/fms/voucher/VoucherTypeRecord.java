package com.fms.voucher;

record VoucherTypeRecord(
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
    VoucherTypeResponse toResponse() {
        return new VoucherTypeResponse(
            tenantCode, typeCode, typeName, voucherWord, numberPrefix, numberRule, defaultType, enabled, systemPreset
        );
    }

    VoucherTypeRecord withDefaultType(boolean value) {
        return new VoucherTypeRecord(
            tenantCode, typeCode, typeName, voucherWord, numberPrefix, numberRule, value, enabled, systemPreset
        );
    }
}
