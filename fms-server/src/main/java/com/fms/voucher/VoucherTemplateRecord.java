package com.fms.voucher;

import java.time.LocalDateTime;
import java.util.List;

record VoucherTemplateRecord(
    long templateId,
    String tenantCode,
    int year,
    String versionCode,
    String templateName,
    List<VoucherTemplateEntryRecord> entries,
    String createdBy,
    LocalDateTime createdAt,
    LocalDateTime updatedAt
) {
    VoucherTemplateResponse toResponse() {
        return new VoucherTemplateResponse(
            templateId,
            tenantCode,
            year,
            versionCode,
            templateName,
            entries.stream().map(VoucherTemplateEntryRecord::toResponse).toList(),
            createdBy,
            createdAt,
            updatedAt
        );
    }
}
