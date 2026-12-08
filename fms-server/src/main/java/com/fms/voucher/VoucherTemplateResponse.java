package com.fms.voucher;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fms.businessvoucher.VoucherTemplateChangeLog.SourcePreset;
import java.time.LocalDateTime;
import java.util.List;

public record VoucherTemplateResponse(
    long templateId,
    String tenantCode,
    int year,
    String versionCode,
    String templateName,
    List<VoucherTemplateEntryResponse> entries,
    String createdBy,
    LocalDateTime createdAt,
    LocalDateTime updatedAt,
    String templateVersionNo,
    SourcePreset sourcePreset
) {
    public VoucherTemplateResponse(long templateId, String tenantCode, int year, String versionCode,
        String templateName, List<VoucherTemplateEntryResponse> entries, String createdBy,
        LocalDateTime createdAt, LocalDateTime updatedAt) {
        this(templateId, tenantCode, year, versionCode, templateName, entries, createdBy, createdAt, updatedAt, null, null);
    }

    @JsonProperty("entryTemplateRef")
    public EntryTemplateRef entryTemplateRef() {
        return new EntryTemplateRef(Long.toString(templateId), templateVersionNo);
    }

    public record EntryTemplateRef(String templateId, String templateVersionNo) { }
}
