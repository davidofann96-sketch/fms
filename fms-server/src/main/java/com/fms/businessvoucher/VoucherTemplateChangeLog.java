package com.fms.businessvoucher;

import java.time.LocalDateTime;

public record VoucherTemplateChangeLog(
    long changeId,
    long templateId,
    String operationType,
    BusinessVoucherTemplate beforeTemplate,
    BusinessVoucherTemplate afterTemplate,
    LocalDateTime createdAt,
    String templateVersionNo,
    SourcePreset sourcePreset
) {
    public VoucherTemplateChangeLog(long changeId, long templateId, String operationType,
        BusinessVoucherTemplate beforeTemplate, BusinessVoucherTemplate afterTemplate, LocalDateTime createdAt) {
        this(changeId, templateId, operationType, beforeTemplate, afterTemplate, createdAt, null, null);
    }

    public record SourcePreset(String owner, String recordType, String templateId, String versionNo) { }
}
