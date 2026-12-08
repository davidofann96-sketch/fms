package com.fms.subject;

import java.time.LocalDateTime;

/** 仅追加事件的原始读取行；未知历史生效时刻及来源快照保持NULL，不推定补值。 */
record AccountingSubjectYearEventRow(
    long eventId,
    int year,
    String versionCode,
    String actionCode,
    String effectiveAtIso,
    String sourceSnapshotJson,
    String operatorIdentifier,
    String changeReason,
    LocalDateTime createTime
) {
}
