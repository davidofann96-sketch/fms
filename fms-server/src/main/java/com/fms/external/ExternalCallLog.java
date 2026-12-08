package com.fms.external;

import java.time.LocalDateTime;

public record ExternalCallLog(
    long logId, String tenantCode, String source, String callType, String path,
    String requestInfo, int httpStatus, String failureReason, LocalDateTime createTime
) { }
