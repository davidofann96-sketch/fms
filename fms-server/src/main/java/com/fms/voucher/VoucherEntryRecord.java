package com.fms.voucher;

import java.math.BigDecimal;
import java.util.List;

public record VoucherEntryRecord(
    long entryId,
    long voucherId,
    int lineNo,
    String subjectCode,
    String subjectName,
    String summary,
    BigDecimal debitAmount,
    BigDecimal creditAmount,
    List<VoucherEntryAuxiliaryRecord> auxiliaries,
    String cashFlowItemKey,
    /** 外部业务单据明细行号；整单或跨多行聚合时为空。 */
    String sourceLineNo,
    /** 外部金额聚合键：整单为 DOCUMENT，逐行为行号，分组为稳定分组键。 */
    String sourceAggregationKey,
    Integer sourceRuleEntrySequence,
    List<String> sourceLineNos,
    List<VoucherEntryCombination> combinations
) {
    public VoucherEntryRecord {
        sourceLineNos = sourceLineNos == null ? List.of() : List.copyOf(sourceLineNos);
        combinations = combinations == null ? null : List.copyOf(combinations);
    }

    public VoucherEntryRecord(long entryId, long voucherId, int lineNo, String subjectCode, String subjectName,
        String summary, BigDecimal debitAmount, BigDecimal creditAmount, List<VoucherEntryAuxiliaryRecord> auxiliaries,
        String cashFlowItemKey, String sourceLineNo, String sourceAggregationKey, Integer sourceRuleEntrySequence,
        List<String> sourceLineNos) {
        this(entryId, voucherId, lineNo, subjectCode, subjectName, summary, debitAmount, creditAmount, auxiliaries,
            cashFlowItemKey, sourceLineNo, sourceAggregationKey, sourceRuleEntrySequence, sourceLineNos, null);
    }

    VoucherEntryRecord(
        long entryId, long voucherId, int lineNo, String subjectCode, String subjectName,
        String summary, BigDecimal debitAmount, BigDecimal creditAmount,
        List<VoucherEntryAuxiliaryRecord> auxiliaries, String cashFlowItemKey,
        String sourceLineNo, String sourceAggregationKey
    ) {
        this(entryId, voucherId, lineNo, subjectCode, subjectName, summary, debitAmount, creditAmount,
            auxiliaries, cashFlowItemKey, sourceLineNo, sourceAggregationKey, null,
            sourceLineNo == null || sourceLineNo.isBlank() ? List.of() : List.of(sourceLineNo));
    }

    /** 兼容历史 JSON 和手工凭证夹具；无外部逐分录来源追溯信息。 */
    VoucherEntryRecord(
        long entryId,
        long voucherId,
        int lineNo,
        String subjectCode,
        String subjectName,
        String summary,
        BigDecimal debitAmount,
        BigDecimal creditAmount,
        List<VoucherEntryAuxiliaryRecord> auxiliaries,
        String cashFlowItemKey
    ) {
        this(entryId, voucherId, lineNo, subjectCode, subjectName, summary, debitAmount, creditAmount,
            auxiliaries, cashFlowItemKey, null, null, null, List.of());
    }

    VoucherEntryResponse toResponse() {
        return toResponse(false);
    }

    VoucherEntryResponse toResponse(boolean preserveAuxiliaryNull) {
        return toResponse(preserveAuxiliaryNull, true);
    }

    VoucherEntryResponse toResponse(boolean preserveAuxiliaryNull, boolean includeCombinations) {
        return new VoucherEntryResponse(
            entryId,
            lineNo,
            subjectCode,
            subjectName,
            summary,
            debitAmount,
            creditAmount,
            auxiliaries == null ? (preserveAuxiliaryNull ? null : List.of())
                : auxiliaries.stream().map(VoucherEntryAuxiliaryRecord::toResponse).toList(),
            cashFlowItemKey,
            sourceLineNo,
            sourceAggregationKey,
            sourceRuleEntrySequence,
            sourceLineNos,
            includeCombinations ? combinations : null
        );
    }
}
