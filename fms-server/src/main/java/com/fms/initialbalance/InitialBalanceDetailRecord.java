package com.fms.initialbalance;

import java.math.BigDecimal;

record InitialBalanceDetailRecord(
    String dimCode,
    String valueCode,
    String dimensionName,
    String dimensionValue,
    BigDecimal debitAmount,
    BigDecimal creditAmount,
    String remark
) {
    /** 兼容旧 JSON 记录与测试夹具；期初表组的新写入必须提供稳定编码。 */
    InitialBalanceDetailRecord(String dimensionName, String dimensionValue, BigDecimal debitAmount,
        BigDecimal creditAmount, String remark) {
        this(null, null, dimensionName, dimensionValue, debitAmount, creditAmount, remark);
    }

    InitialBalanceDetailResponse toResponse() {
        return new InitialBalanceDetailResponse(dimensionName, dimensionValue, debitAmount, creditAmount, remark);
    }
}
