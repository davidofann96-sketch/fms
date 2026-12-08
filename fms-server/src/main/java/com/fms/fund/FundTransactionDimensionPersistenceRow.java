package com.fms.fund;

import java.time.LocalDateTime;

record FundTransactionDimensionPersistenceRow(
    Long id,
    Long transactionId,
    String dimensionCode,
    String valueCode,
    LocalDateTime createTime
) {
    FundTransactionDimensionPersistenceRow checked() {
        if ((id != null && id <= 0) || transactionId == null || transactionId <= 0
            || dimensionCode == null || valueCode == null) throw invalid();
        FundCodeBytes.text(dimensionCode, 64);
        FundCodeBytes.text(valueCode, 64);
        return this;
    }

    static FundTransactionDimensionPersistenceRow supplier(long transactionId, String valueCode) {
        return new FundTransactionDimensionPersistenceRow(null, transactionId, "SUPPLIER", valueCode, null).checked();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("企业资金流水维度存储事实不符合完整性约束");
    }
}
