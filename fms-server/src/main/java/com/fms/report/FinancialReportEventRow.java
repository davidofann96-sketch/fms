package com.fms.report;

/** 正式报表状态事件的不可变业务事实。 */
record FinancialReportEventRow(
    String eventId,
    String eventKey,
    String snapshotId,
    String eventType,
    String beforeStatus,
    String afterStatus,
    String operatorName,
    String occurredAtIso,
    String reason,
    String sourceAuditScope,
    Long sourceAuditEventId,
    String contentSha256
) { }
