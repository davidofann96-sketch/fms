package com.fms.report;

import java.math.BigDecimal;

record CashFlowManualItemChangeRow(
    String eventId,
    String eventKey,
    Integer year,
    Integer month,
    String itemKey,
    BigDecimal beforeAmount,
    BigDecimal afterAmount,
    String operatorName,
    String occurredAtIso,
    String reason,
    String sourceAuditScope,
    Long sourceAuditEventId,
    String contentSha256
) { }
