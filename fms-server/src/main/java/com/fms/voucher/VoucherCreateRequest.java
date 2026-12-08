package com.fms.voucher;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.util.List;

public record VoucherCreateRequest(
    @NotBlank String tenantCode,
    @Min(VoucherPeriodInput.FIRST_DATED_YEAR) @Max(VoucherPeriodInput.LAST_YEAR)
    @JsonDeserialize(using = VoucherPeriodInput.class) int year,
    @Min(VoucherPeriodInput.FIRST_MONTH) @Max(VoucherPeriodInput.LAST_MONTH)
    @JsonDeserialize(using = VoucherPeriodInput.class) int month,
    String versionCode,
    @NotBlank String voucherType,
    @NotNull LocalDate voucherDate,
    String summary,
    String source,
    String sourceNo,
    Integer sourceVersion,
    @Valid @NotEmpty List<VoucherEntryRequest> entries,
    String voucherTypeId,
    JsonNode entryTemplateRef,
    JsonNode expectedDraftRevision,
    JsonNode attachmentCount
) {
    String normalizedSummary() {
        return summary == null ? null : summary.trim();
    }

    public VoucherCreateRequest(String tenantCode, int year, int month, String versionCode, String voucherType,
        LocalDate voucherDate, String summary, String source, String sourceNo, Integer sourceVersion,
        List<VoucherEntryRequest> entries, String voucherTypeId, JsonNode entryTemplateRef, JsonNode expectedDraftRevision) {
        this(tenantCode, year, month, versionCode, voucherType, voucherDate, summary, source, sourceNo, sourceVersion,
            entries, voucherTypeId, entryTemplateRef, expectedDraftRevision, null);
    }

    public VoucherCreateRequest(String tenantCode, int year, int month, String versionCode, String voucherType,
        LocalDate voucherDate, String summary, String source, String sourceNo, Integer sourceVersion,
        List<VoucherEntryRequest> entries, String voucherTypeId, JsonNode entryTemplateRef) {
        this(tenantCode, year, month, versionCode, voucherType, voucherDate, summary, source, sourceNo, sourceVersion,
            entries, voucherTypeId, entryTemplateRef, null);
    }

    public VoucherCreateRequest(String tenantCode, int year, int month, String versionCode, String voucherType,
        LocalDate voucherDate, String summary, String source, String sourceNo, Integer sourceVersion,
        List<VoucherEntryRequest> entries, String voucherTypeId) {
        this(tenantCode, year, month, versionCode, voucherType, voucherDate, summary, source, sourceNo, sourceVersion,
            entries, voucherTypeId, null);
    }

    public VoucherCreateRequest(String tenantCode, int year, int month, String versionCode, String voucherType,
        LocalDate voucherDate, String summary, String source, String sourceNo, Integer sourceVersion,
        List<VoucherEntryRequest> entries) {
        this(tenantCode, year, month, versionCode, voucherType, voucherDate, summary, source, sourceNo, sourceVersion,
            entries, null);
    }

    /** 兼容手工凭证和历史调用方；外部单据可通过 sourceVersion 传递来源版本。 */
    public VoucherCreateRequest(
        String tenantCode,
        int year,
        int month,
        String versionCode,
        String voucherType,
        LocalDate voucherDate,
        String summary,
        String source,
        String sourceNo,
        List<VoucherEntryRequest> entries
    ) {
        this(tenantCode, year, month, versionCode, voucherType, voucherDate, summary, source, sourceNo, null, entries);
    }
}
