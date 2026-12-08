package com.fms.voucher;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record VoucherResponse(
    @com.fasterxml.jackson.databind.annotation.JsonSerialize(using = com.fasterxml.jackson.databind.ser.std.ToStringSerializer.class)
    long voucherId,
    String tenantCode,
    int year,
    int month,
    String versionCode,
    String voucherType,
    String internalNo,
    String formalNo,
    LocalDate voucherDate,
    String summary,
    String source,
    String sourceNo,
    Integer sourceVersion,
    String sourceRequestId,
    String sourceDocumentType,
    String status,
    BigDecimal totalDebit,
    BigDecimal totalCredit,
    List<VoucherEntryResponse> entries,
    String businessNo,
    String voucherTypeId,
    Integer sequenceNo,
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    String draftRevision,
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
    Integer attachmentCount
) {
    public VoucherResponse(long voucherId, String tenantCode, int year, int month, String versionCode, String voucherType,
        String internalNo, String formalNo, LocalDate voucherDate, String summary, String source, String sourceNo,
        Integer sourceVersion, String sourceRequestId, String sourceDocumentType, String status, BigDecimal totalDebit,
        BigDecimal totalCredit, List<VoucherEntryResponse> entries, String businessNo, String voucherTypeId, Integer sequenceNo,
        String draftRevision) {
        this(voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, formalNo, voucherDate, summary,
            source, sourceNo, sourceVersion, sourceRequestId, sourceDocumentType, status, totalDebit, totalCredit,
            entries, businessNo, voucherTypeId, sequenceNo, draftRevision, null);
    }

    public VoucherResponse(long voucherId, String tenantCode, int year, int month, String versionCode, String voucherType,
        String internalNo, String formalNo, LocalDate voucherDate, String summary, String source, String sourceNo,
        Integer sourceVersion, String sourceRequestId, String sourceDocumentType, String status, BigDecimal totalDebit,
        BigDecimal totalCredit, List<VoucherEntryResponse> entries, String businessNo, String voucherTypeId, Integer sequenceNo) {
        this(voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, formalNo, voucherDate, summary,
            source, sourceNo, sourceVersion, sourceRequestId, sourceDocumentType, status, totalDebit, totalCredit,
            entries, businessNo, voucherTypeId, sequenceNo, null);
    }

    public VoucherResponse(long voucherId, String tenantCode, int year, int month, String versionCode, String voucherType,
        String internalNo, String formalNo, LocalDate voucherDate, String summary, String source, String sourceNo,
        Integer sourceVersion, String sourceRequestId, String sourceDocumentType, String status, BigDecimal totalDebit,
        BigDecimal totalCredit, List<VoucherEntryResponse> entries) {
        this(voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, formalNo, voucherDate, summary,
            source, sourceNo, sourceVersion, sourceRequestId, sourceDocumentType, status, totalDebit, totalCredit, entries, null, null, null);
    }

    /** 保留旧响应构造方式；历史手工凭证没有外部来源版本。 */
    public VoucherResponse(
        long voucherId,
        String tenantCode,
        int year,
        int month,
        String versionCode,
        String voucherType,
        String internalNo,
        String formalNo,
        LocalDate voucherDate,
        String summary,
        String source,
        String sourceNo,
        String status,
        BigDecimal totalDebit,
        BigDecimal totalCredit,
        List<VoucherEntryResponse> entries
    ) {
        this(voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, formalNo, voucherDate,
            summary, source, sourceNo, null, null, null, status, totalDebit, totalCredit, entries);
    }

    /** 兼容已有结构化来源版本响应；请求号和单据类型由外部血缘读模型补齐。 */
    public VoucherResponse(
        long voucherId,
        String tenantCode,
        int year,
        int month,
        String versionCode,
        String voucherType,
        String internalNo,
        String formalNo,
        LocalDate voucherDate,
        String summary,
        String source,
        String sourceNo,
        Integer sourceVersion,
        String status,
        BigDecimal totalDebit,
        BigDecimal totalCredit,
        List<VoucherEntryResponse> entries
    ) {
        this(voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, formalNo, voucherDate,
            summary, source, sourceNo, sourceVersion, null, null, status, totalDebit, totalCredit, entries);
    }

    public VoucherResponse withExternalTrace(String requestId, String documentType) {
        return new VoucherResponse(
            voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, formalNo, voucherDate,
            summary, source, sourceNo, sourceVersion, requestId, documentType, status, totalDebit, totalCredit,
            entries, businessNo, voucherTypeId, sequenceNo, draftRevision, attachmentCount
        );
    }

    public VoucherResponse withDraftRevision(long revision) {
        if (revision <= 0) throw new IllegalArgumentException("凭证草稿修订无效");
        return new VoucherResponse(voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, formalNo,
            voucherDate, summary, source, sourceNo, sourceVersion, sourceRequestId, sourceDocumentType, status,
            totalDebit, totalCredit, entries, businessNo, voucherTypeId, sequenceNo, Long.toString(revision), attachmentCount);
    }
}
