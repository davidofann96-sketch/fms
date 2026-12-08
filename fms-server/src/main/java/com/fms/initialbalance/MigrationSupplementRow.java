package com.fms.initialbalance;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 首次余额迁移中一个用途明细的已保存版本及该次提交的原结果依据。 */
record MigrationSupplementRow(
    long headerId, long supplementId, long revision, String purpose, String metricCode, int businessYear,
    LocalDate rangeStart, LocalDate rangeEnd, String direction, String functionalCurrency, String originalCurrency,
    BigDecimal functionalAmount, BigDecimal originalAmount, String basisJson, byte[] factKeySha256,
    long actorUserId, long actorMemberTenantId, byte[] operationId, byte[] requestSha256, String requestJson,
    LocalDateTime operatedAt
) {}
