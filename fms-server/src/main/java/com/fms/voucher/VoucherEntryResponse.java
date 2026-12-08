package com.fms.voucher;

import java.math.BigDecimal;
import java.util.List;

public record VoucherEntryResponse(
    @com.fasterxml.jackson.databind.annotation.JsonSerialize(using = com.fasterxml.jackson.databind.ser.std.ToStringSerializer.class)
    long entryId,
    int lineNo,
    String subjectCode,
    String subjectName,
    String summary,
    BigDecimal debitAmount,
    BigDecimal creditAmount,
    List<VoucherEntryAuxiliaryResponse> auxiliaries,
    String cashFlowItemKey,
    /** 外部业务单据明细行号；整单或跨多行聚合时为空。 */
    String sourceLineNo,
    /** 外部金额聚合键：整单为 DOCUMENT，逐行为行号，分组为稳定分组键。 */
    String sourceAggregationKey,
    Integer sourceRuleEntrySequence,
    List<String> sourceLineNos,
    List<VoucherEntryCombination> combinations
) {
    public VoucherEntryResponse {
        sourceLineNos = sourceLineNos == null ? List.of() : List.copyOf(sourceLineNos);
        combinations = combinations == null ? null : List.copyOf(combinations);
    }

    public VoucherEntryResponse(long entryId, int lineNo, String subjectCode, String subjectName, String summary,
        BigDecimal debitAmount, BigDecimal creditAmount, List<VoucherEntryAuxiliaryResponse> auxiliaries,
        String cashFlowItemKey, String sourceLineNo, String sourceAggregationKey, Integer sourceRuleEntrySequence,
        List<String> sourceLineNos) {
        this(entryId, lineNo, subjectCode, subjectName, summary, debitAmount, creditAmount, auxiliaries,
            cashFlowItemKey, sourceLineNo, sourceAggregationKey, sourceRuleEntrySequence, sourceLineNos, null);
    }

    public VoucherEntryResponse(
        long entryId, int lineNo, String subjectCode, String subjectName, String summary,
        BigDecimal debitAmount, BigDecimal creditAmount, List<VoucherEntryAuxiliaryResponse> auxiliaries,
        String cashFlowItemKey, String sourceLineNo, String sourceAggregationKey
    ) {
        this(entryId, lineNo, subjectCode, subjectName, summary, debitAmount, creditAmount, auxiliaries,
            cashFlowItemKey, sourceLineNo, sourceAggregationKey, null,
            sourceLineNo == null || sourceLineNo.isBlank() ? List.of() : List.of(sourceLineNo));
    }

    /** 兼容历史响应构造方式；手工凭证没有外部逐分录来源追溯信息。 */
    public VoucherEntryResponse(
        long entryId,
        int lineNo,
        String subjectCode,
        String subjectName,
        String summary,
        BigDecimal debitAmount,
        BigDecimal creditAmount,
        List<VoucherEntryAuxiliaryResponse> auxiliaries,
        String cashFlowItemKey
    ) {
        this(entryId, lineNo, subjectCode, subjectName, summary, debitAmount, creditAmount, auxiliaries,
            cashFlowItemKey, null, null, null, List.of());
    }
}
