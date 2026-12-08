package com.fms.voucher;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

record VoucherRecord(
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
    String createdBy,
    String reviewedBy,
    String postedBy,
    LocalDateTime createdAt,
    LocalDateTime reviewedAt,
    LocalDateTime postedAt,
    List<VoucherEntryRecord> entries,
    int submissionVersion,
    Boolean everPosted,
    String businessNo,
    String voucherTypeId,
    Integer sequenceNo,
    Integer attachmentCount
) {
    VoucherRecord(long voucherId, String tenantCode, int year, int month, String versionCode, String voucherType,
        String internalNo, String formalNo, LocalDate voucherDate, String summary, String source, String sourceNo,
        Integer sourceVersion, String status, String createdBy, String reviewedBy, String postedBy, LocalDateTime createdAt,
        LocalDateTime reviewedAt, LocalDateTime postedAt, List<VoucherEntryRecord> entries, int submissionVersion,
        Boolean everPosted, String businessNo, String voucherTypeId, Integer sequenceNo) {
        this(voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, formalNo, voucherDate, summary,
            source, sourceNo, sourceVersion, status, createdBy, reviewedBy, postedBy, createdAt, reviewedAt, postedAt,
            entries, submissionVersion, everPosted, businessNo, voucherTypeId, sequenceNo, null);
    }

    /** 兼容已有测试夹具和历史 JSON；新的凭证从第 0 次提交开始。 */
    VoucherRecord(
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
        String createdBy,
        String reviewedBy,
        String postedBy,
        LocalDateTime createdAt,
        LocalDateTime reviewedAt,
        LocalDateTime postedAt,
        List<VoucherEntryRecord> entries
    ) {
        this(voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, formalNo, voucherDate, summary,
            source, sourceNo, null, status, createdBy, reviewedBy, postedBy, createdAt, reviewedAt, postedAt, entries, 0);
    }

    /** 新建外部凭证时使用结构化来源版本；旧字段仍由上面的构造方式兼容。 */
    VoucherRecord(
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
        String createdBy,
        String reviewedBy,
        String postedBy,
        LocalDateTime createdAt,
        LocalDateTime reviewedAt,
        LocalDateTime postedAt,
        List<VoucherEntryRecord> entries
    ) {
        this(voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, formalNo, voucherDate, summary,
            source, sourceNo, sourceVersion, status, createdBy, reviewedBy, postedBy, createdAt, reviewedAt, postedAt, entries, 0);
    }

    /** 旧来源没有对应历史事实时保留未知。 */
    VoucherRecord(long voucherId, String tenantCode, int year, int month, String versionCode, String voucherType,
        String internalNo, String formalNo, LocalDate voucherDate, String summary, String source, String sourceNo,
        Integer sourceVersion, String status, String createdBy, String reviewedBy, String postedBy, LocalDateTime createdAt,
        LocalDateTime reviewedAt, LocalDateTime postedAt, List<VoucherEntryRecord> entries, int submissionVersion) {
        this(voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, formalNo, voucherDate, summary,
            source, sourceNo, sourceVersion, status, createdBy, reviewedBy, postedBy, createdAt, reviewedAt, postedAt,
            entries, submissionVersion, null, null, null, null);
    }

    VoucherRecord(long voucherId, String tenantCode, int year, int month, String versionCode, String voucherType,
        String internalNo, String formalNo, LocalDate voucherDate, String summary, String source, String sourceNo,
        Integer sourceVersion, String status, String createdBy, String reviewedBy, String postedBy, LocalDateTime createdAt,
        LocalDateTime reviewedAt, LocalDateTime postedAt, List<VoucherEntryRecord> entries, int submissionVersion,
        Boolean everPosted) {
        this(voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, formalNo, voucherDate, summary,
            source, sourceNo, sourceVersion, status, createdBy, reviewedBy, postedBy, createdAt, reviewedAt, postedAt,
            entries, submissionVersion, everPosted, null, null, null);
    }

    VoucherRecord withBusinessNo(String number) {
        if (businessNo != null) throw new IllegalStateException("凭证业务编号已签发");
        return new VoucherRecord(voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, formalNo,
            voucherDate, summary, source, sourceNo, sourceVersion, status, createdBy, reviewedBy, postedBy, createdAt,
            reviewedAt, postedAt, entries, submissionVersion, everPosted, number, voucherTypeId, sequenceNo, attachmentCount);
    }

    VoucherRecord withEverPosted(boolean value) {
        if (Boolean.TRUE.equals(everPosted) && !value) throw new IllegalStateException("曾记账事实不可撤销");
        return new VoucherRecord(voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, formalNo,
            voucherDate, summary, source, sourceNo, sourceVersion, status, createdBy, reviewedBy, postedBy, createdAt,
            reviewedAt, postedAt, entries, submissionVersion, value, businessNo, voucherTypeId, sequenceNo, attachmentCount);
    }

    VoucherRecord withStatus(String nextStatus, String operator) {
        LocalDateTime now = LocalDateTime.now();
        if ("待复核".equals(nextStatus)) {
            return submittedForReview();
        }
        if ("已审核".equals(nextStatus)) {
            return new VoucherRecord(
                voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, formalNo, voucherDate, summary, source, sourceNo, sourceVersion,
                nextStatus, createdBy, operator, postedBy, createdAt, now, postedAt, entries, submissionVersion, everPosted, businessNo, voucherTypeId, sequenceNo, attachmentCount
            );
        }
        if ("已记账".equals(nextStatus)) {
            return new VoucherRecord(
                voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, formalNo, voucherDate, summary, source, sourceNo, sourceVersion,
                nextStatus, createdBy, reviewedBy, operator, createdAt, reviewedAt, now, entries, submissionVersion, true, businessNo, voucherTypeId, sequenceNo, attachmentCount
            );
        }
        return new VoucherRecord(
            voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, formalNo, voucherDate, summary, source, sourceNo, sourceVersion,
            nextStatus, createdBy, reviewedBy, postedBy, createdAt, reviewedAt, postedAt, entries, submissionVersion, everPosted, businessNo, voucherTypeId, sequenceNo, attachmentCount
        );
    }

    VoucherRecord submittedForReview() {
        return new VoucherRecord(
            voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, formalNo, voucherDate, summary, source, sourceNo, sourceVersion,
            "待复核", createdBy, "", postedBy, createdAt, null, postedAt, entries, submissionVersion + 1, everPosted, businessNo, voucherTypeId, sequenceNo, attachmentCount
        );
    }

    VoucherRecord withStableVoucherType(String typeId) {
        return new VoucherRecord(voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, formalNo,
            voucherDate, summary, source, sourceNo, sourceVersion, status, createdBy, reviewedBy, postedBy, createdAt,
            reviewedAt, postedAt, entries, submissionVersion, everPosted, businessNo, typeId, sequenceNo, attachmentCount);
    }

    VoucherRecord withFormalNo(String nextFormalNo, Integer nextSequence) {
        return new VoucherRecord(
            voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, nextFormalNo, voucherDate, summary, source, sourceNo, sourceVersion,
            status, createdBy, reviewedBy, postedBy, createdAt, reviewedAt, postedAt, entries, submissionVersion, everPosted, businessNo, voucherTypeId, nextSequence, attachmentCount
        );
    }

    VoucherRecord withInternalNo(String nextInternalNo) {
        return new VoucherRecord(
            voucherId, tenantCode, year, month, versionCode, voucherType, nextInternalNo, formalNo, voucherDate, summary,
            source, sourceNo, sourceVersion, status, createdBy, reviewedBy, postedBy, createdAt, reviewedAt, postedAt,
            entries, submissionVersion, everPosted, businessNo, voucherTypeId, sequenceNo, attachmentCount
        );
    }

    VoucherRecord withPersistedIdentifiers(long nextVoucherId, List<VoucherEntryRecord> nextEntries) {
        return new VoucherRecord(
            nextVoucherId, tenantCode, year, month, versionCode, voucherType, internalNo, formalNo, voucherDate,
            summary, source, sourceNo, sourceVersion, status, createdBy, reviewedBy, postedBy, createdAt,
            reviewedAt, postedAt, nextEntries, submissionVersion, everPosted, businessNo, voucherTypeId, sequenceNo, attachmentCount
        );
    }

    VoucherRecord withDraftContent(VoucherCreateRequest request, String nextVersionCode, String nextInternalNo, List<VoucherEntryRecord> nextEntries) {
        return withDraftContent(request, nextVersionCode, nextInternalNo, nextEntries, false);
    }

    VoucherRecord withDraftContent(VoucherCreateRequest request, String nextVersionCode, String nextInternalNo,
        List<VoucherEntryRecord> nextEntries, boolean preserveSource) {
        return new VoucherRecord(
            voucherId,
            tenantCode,
            request.year(),
            request.month(),
            nextVersionCode,
            request.voucherType().trim(),
            nextInternalNo,
            formalNo,
            request.voucherDate(),
            request.normalizedSummary(),
            preserveSource || request.source() == null || request.source().isBlank() ? source : request.source().trim(),
            preserveSource ? sourceNo : request.sourceNo() == null ? "" : request.sourceNo().trim(),
            preserveSource || request.sourceVersion() == null ? sourceVersion : request.sourceVersion(),
            status,
            createdBy,
            reviewedBy,
            postedBy,
            createdAt,
            reviewedAt,
            postedAt,
            nextEntries,
            submissionVersion, everPosted, businessNo,
            java.util.Objects.equals(voucherType, request.voucherType().trim()) ? voucherTypeId : null, sequenceNo, attachmentCount
        );
    }

    VoucherRecord returnedToDraft() {
        return new VoucherRecord(
            voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, formalNo, voucherDate, summary, source, sourceNo, sourceVersion,
            "草稿", createdBy, "", postedBy, createdAt, null, postedAt, entries, submissionVersion, everPosted, businessNo, voucherTypeId, sequenceNo, attachmentCount
        );
    }

    VoucherRecord voided() {
        return new VoucherRecord(
            voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, formalNo, voucherDate, summary, source, sourceNo, sourceVersion,
            "已作废", createdBy, reviewedBy, postedBy, createdAt, reviewedAt, postedAt, entries, submissionVersion, everPosted, businessNo, voucherTypeId, sequenceNo, attachmentCount
        );
    }

    VoucherRecord restoredToDraft() {
        return new VoucherRecord(
            voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, businessNo == null ? "" : null,
            voucherDate, summary, source, sourceNo, sourceVersion,
            "草稿", createdBy, "", "", createdAt, null, null, entries, submissionVersion, everPosted, businessNo, voucherTypeId, sequenceNo, attachmentCount
        );
    }

    VoucherRecord withAttachmentCount(Integer count) {
        return new VoucherRecord(voucherId, tenantCode, year, month, versionCode, voucherType, internalNo, formalNo,
            voucherDate, summary, source, sourceNo, sourceVersion, status, createdBy, reviewedBy, postedBy, createdAt,
            reviewedAt, postedAt, entries, submissionVersion, everPosted, businessNo, voucherTypeId, sequenceNo, count);
    }

    VoucherResponse toResponse() {
        return toResponse(true);
    }

    VoucherResponse toResponse(boolean includeCombinations) {
        BigDecimal totalDebit = entries.stream()
            .map(VoucherEntryRecord::debitAmount)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalCredit = entries.stream()
            .map(VoucherEntryRecord::creditAmount)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new VoucherResponse(
            voucherId,
            tenantCode,
            year,
            month,
            versionCode,
            voucherType,
            internalNo,
            formalNo,
            voucherDate,
            summary,
            source,
            sourceNo,
            sourceVersion,
            null,
            null,
            status,
            totalDebit,
            totalCredit,
            entries.stream().map(entry -> entry.toResponse(false, includeCombinations)).toList(),
            businessNo, voucherTypeId, sequenceNo, null, attachmentCount
        );
    }
}
