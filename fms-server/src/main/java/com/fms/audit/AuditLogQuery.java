package com.fms.audit;

import java.time.LocalDateTime;

/** 审计中心的列表筛选条件，未指定时间范围时默认最近 30 天。 */
public record AuditLogQuery(
    LocalDateTime from,
    LocalDateTime to,
    String operator,
    String module,
    String action,
    String keyword,
    Long userId,
    String ip,
    java.time.Instant fromInstant,
    java.time.Instant toInstant
) {
    public AuditLogQuery(LocalDateTime from, LocalDateTime to, String operator, String module, String action, String keyword) {
        this(from, to, operator, module, action, keyword, null, "", null, null);
    }
}
