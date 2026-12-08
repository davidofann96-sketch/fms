package com.fms.voucher;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.List;

public record VoucherEntryRequest(
    @NotBlank String subjectCode,
    String summary,
    @NotNull BigDecimal debitAmount,
    @NotNull BigDecimal creditAmount,
    List<VoucherEntryAuxiliaryRequest> auxiliaries,
    String cashFlowItemKey,
    /** 外部业务单据明细行号；整单或跨多行聚合时为空。 */
    String sourceLineNo,
    /** 外部金额聚合键：整单为 DOCUMENT，逐行为行号，分组为稳定分组键。 */
    String sourceAggregationKey,
    /** 命中的规则分录序号。 */
    Integer sourceRuleEntrySequence,
    /** 本凭证分录实际汇总的外部明细行号集合。 */
    List<String> sourceLineNos,
    List<Combination> combinations
) {
    public VoucherEntryRequest {
        sourceLineNos = sourceLineNos == null ? List.of() : List.copyOf(sourceLineNos);
    }

    public record Combination(String debit, String credit, List<Item> items) { }
    public record Item(String dimTypeId, String valueId) { }

    public VoucherEntryRequest(String subjectCode, String summary, BigDecimal debitAmount, BigDecimal creditAmount,
        List<VoucherEntryAuxiliaryRequest> auxiliaries, String cashFlowItemKey,
        String sourceLineNo, String sourceAggregationKey, Integer sourceRuleEntrySequence, List<String> sourceLineNos) {
        this(subjectCode, summary, debitAmount, creditAmount, auxiliaries, cashFlowItemKey,
            sourceLineNo, sourceAggregationKey, sourceRuleEntrySequence, sourceLineNos, null);
    }

    /** 兼容已有逐分录来源字段。 */
    public VoucherEntryRequest(
        String subjectCode, String summary, BigDecimal debitAmount, BigDecimal creditAmount,
        List<VoucherEntryAuxiliaryRequest> auxiliaries, String cashFlowItemKey,
        String sourceLineNo, String sourceAggregationKey
    ) {
        this(subjectCode, summary, debitAmount, creditAmount, auxiliaries, cashFlowItemKey,
            sourceLineNo, sourceAggregationKey, null,
            sourceLineNo == null || sourceLineNo.isBlank() ? List.of() : List.of(sourceLineNo));
    }

    /** 兼容手工凭证及历史调用方；无外部逐分录来源追溯信息。 */
    public VoucherEntryRequest(
        String subjectCode,
        String summary,
        BigDecimal debitAmount,
        BigDecimal creditAmount,
        List<VoucherEntryAuxiliaryRequest> auxiliaries,
        String cashFlowItemKey
    ) {
        this(subjectCode, summary, debitAmount, creditAmount, auxiliaries, cashFlowItemKey,
            null, null, null, List.of());
    }
}
