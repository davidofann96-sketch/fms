package com.fms.common.context;

public record RequestContext(String requestId, String tenantCode, Long userId) {
}
