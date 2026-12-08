package com.fms.report;

import java.math.BigDecimal;
import java.util.Map;

interface CashFlowManualItemRepository {
    Map<String, BigDecimal> findByPeriod(String tenantCode, int year, int month);

    BigDecimal save(String tenantCode, int year, int month, String itemKey, BigDecimal amount, String remark);

    /** 是否存在该租户的任一现金流手工项；查询必须限定 tenantCode。 */
    boolean existsByTenant(String tenantCode);
}
