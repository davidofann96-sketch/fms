package com.fms.voucher;

import java.math.BigDecimal;
import java.time.LocalDate;

/** 凭证固定表组的原始行；保留可空事实及数组NULL标志，避免映射时折叠历史值。 */
public final class VoucherCoreRow {
    private VoucherCoreRow() { }

    public static final class NumberReservation {
        public Long reservationId;
    }

    public static final class Voucher {
        public String businessNo;
        public String voucherTypeId;
        public Integer sequenceNo;
        public Long voucherId;
        public Integer year;
        public Integer month;
        public byte[] periodId;
        public String versionCode;
        public String voucherType;
        public String internalNo;
        public String formalNo;
        public LocalDate voucherDate;
        public String summary;
        public String source;
        public String sourceNo;
        public Integer sourceVersion;
        public String status;
        public String createdBy;
        public Long creatorUserId;
        public String reviewedBy;
        public String postedBy;
        public String createdAt;
        public String reviewedAt;
        public String postedAt;
        public Integer submissionVersion;
        public Long draftRevision;
        public Integer attachmentCount;
        public Integer manualOriginVerified;
        public VoucherController.ManualDraftCreation manualDraftCreation;
        public Long expectedDraftRevision;
        public boolean advanceDraftRevision;
        public Integer everPosted;
        public Integer entriesIsNull;
        public Integer ledgerPeriodMatches;

        public Integer requireAttachmentCount() {
            if (attachmentCount != null && (attachmentCount < 0 || attachmentCount > 999)) {
                throw new IllegalStateException("凭证附单据数超出有效范围");
            }
            return attachmentCount;
        }
    }

    public static final class Entry {
        public Long entryId;
        public Long voucherId;
        public Integer entryOrdinal;
        public Integer lineNo;
        public String subjectCode;
        public String subjectName;
        public String summary;
        public BigDecimal debitAmount;
        public BigDecimal creditAmount;
        public String cashFlowItemKey;
        public String sourceLineNo;
        public String sourceAggregationKey;
        public Integer sourceRuleEntrySequence;
        public Integer auxiliariesIsNull;
        public Integer sourceLineNosIsNull;
    }

    public static final class EntryAuxiliary {
        public Long entryId;
        public Integer auxiliaryOrdinal;
        public String dimCode;
        public String dimName;
        public String valueCode;
        public String valueName;
    }

    public static final class EntrySourceLine {
        public Long entryId;
        public Integer sourceOrdinal;
        public String sourceLineNo;
    }

    public static final class EntryCombination {
        public Long entryId;
        public Long combinationId;
        public Integer combinationOrdinal;
        public String combinationKey;
        public BigDecimal debit;
        public BigDecimal credit;
        public String dimTypeId;
        public Long valueId;
        public String dimCode;
        public String dimName;
        public String valueCode;
        public String valueName;
    }

    public static final class Correction {
        public Long correctionId;
        public Long originalVoucherId;
        public Long originalVoucherVersion;
        public String commandKey;
        public String commandContent;
        public String sourceProof;
        public String correctionMethod;
        public String reason;
        public LocalDate accountingDate;
        public Long verifiedBy;
        public java.time.LocalDateTime verifiedAt;
    }

    public static final class CorrectionRange {
        public Long rangeId;
        public Long correctionId;
        public Long originalEntryId;
        public Long originalEntryVersion;
        public Long originalVoucherId;
        public Long originalVoucherVersion;
        public String partitionSha256;
        public String partitionContent;
        public BigDecimal originalDebit;
        public BigDecimal originalCredit;
        public BigDecimal originalAmount;
        public BigDecimal functionalAmount;
        public String originalProof;
        public BigDecimal originalCapacity;
        public BigDecimal reservedAmount;
        public BigDecimal completedAmount;
        public BigDecimal releasedAmount;
        public Long reversalVoucherId;
        public Long reversalEntryId;
        public String subjectProof;
        public String releaseProof;
    }

    public static final class CashFlowEntry {
        public String cashFlowItemKey;
        public BigDecimal debitAmount;
        public BigDecimal creditAmount;
    }

    /** Asset/fund business actions read only the voucher fields needed for their fixed workflow. */
    public static final class BusinessReference {
        public Long voucherId;
        public Integer year;
        public Integer month;
        public String internalNo;
        public String formalNo;
        public LocalDate voucherDate;
        public String summary;
        public String status;
        public Integer entriesIsNull;
        public Integer entryCount;
        public BigDecimal totalDebit;
        public BigDecimal totalCredit;
    }

    public static final class EntryTemplate {
        public Long templateId;
        public Integer year;
        public String versionCode;
        public String templateName;
        public String createdBy;
        public Long creatorUserId;
        public String createdAt;
        public String updatedAt;
        public Integer entriesIsNull;
        public Integer enabled;
        public Integer archived;
    }

    public static final class EntryTemplateLine {
        public Long templateId;
        public Integer entryOrdinal;
        public Integer lineNo;
        public String subjectCode;
        public String subjectName;
        public String summary;
        public String direction;
        public BigDecimal amount;
        public Integer auxiliariesIsNull;
    }

    public static final class EntryTemplateAuxiliary {
        public Long templateId;
        public Integer entryOrdinal;
        public Integer auxiliaryOrdinal;
        public String dimCode;
        public String dimName;
        public String valueCode;
        public String valueName;
    }

    public static final class Summary {
        public Long summaryId;
        public String category;
        public String summaryText;
        public Integer usageCount;
        public Integer enabled;
        public String updatedAt;
    }

    public static final class Type {
        public String typeCode;
        public String typeName;
        public String voucherWord;
        public String numberPrefix;
        public String numberRule;
        public Integer defaultType;
        public Integer enabled;
        public Integer systemPreset;
    }
}
