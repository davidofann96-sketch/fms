package com.fms.tenant;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;

/** 平台企业创建失败事件的固定列值，不承载异常、凭据、摘要或事务资源。 */
final class TenantCreationFailureAuditRow {
    private final Long eventId;
    private final Long operatorUserId;
    private final byte[] operatorUsername;
    private final String operatorRealName;
    private final String clientIp;
    private final String targetType;
    private final byte[] targetCode;
    private final String changeSummary;
    private final String occurredAtIso;

    TenantCreationFailureAuditRow(Long eventId, Long operatorUserId, byte[] operatorUsername,
        String operatorRealName, String clientIp, String targetType, byte[] targetCode,
        String changeSummary, String occurredAtIso) {
        if (eventId == null || eventId <= 0 || operatorUserId == null || operatorUserId <= 0
            || operatorUsername == null || operatorUsername.length == 0 || operatorUsername.length > 256
            || clientIp == null || clientIp.isBlank() || utf8(clientIp).length > 128
            || !"TENANT_CREATION_RESERVATION".equals(targetType) && !"TENANT_CREATE_REQUEST".equals(targetType)
            || targetCode != null && targetCode.length > 256
            || changeSummary == null || changeSummary.isBlank() || utf8(changeSummary).length > 1024
            || occurredAtIso == null || occurredAtIso.length() != 20) {
            throw new IllegalArgumentException("企业创建失败审计行无效");
        }
        if (operatorRealName != null && !StandardCharsets.UTF_8.newEncoder().canEncode(operatorRealName)) {
            throw new IllegalArgumentException("平台操作者姓名不是合法UTF-8");
        }
        try {
            if (!Instant.parse(occurredAtIso).truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
                .toString().equals(occurredAtIso)) throw new IllegalArgumentException("事件时刻无效");
        } catch (DateTimeParseException invalid) {
            throw new IllegalArgumentException("事件时刻无效");
        }
        this.eventId = eventId;
        this.operatorUserId = operatorUserId;
        this.operatorUsername = operatorUsername.clone();
        this.operatorRealName = operatorRealName;
        this.clientIp = clientIp;
        this.targetType = targetType;
        this.targetCode = targetCode == null ? null : targetCode.clone();
        this.changeSummary = changeSummary;
        this.occurredAtIso = occurredAtIso;
    }

    public Long getEventId() { return eventId; }
    public Long getOperatorUserId() { return operatorUserId; }
    public byte[] getOperatorUsername() { return operatorUsername.clone(); }
    public String getOperatorRealName() { return operatorRealName; }
    public String getClientIp() { return clientIp; }
    public String getTargetType() { return targetType; }
    public byte[] getTargetCode() { return targetCode == null ? null : targetCode.clone(); }
    public String getChangeSummary() { return changeSummary; }
    public String getOccurredAtIso() { return occurredAtIso; }

    private static byte[] utf8(String value) {
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(value)) throw new IllegalArgumentException("文本不是合法UTF-8");
        return value.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public String toString() { return "TenantCreationFailureAuditRow[审计事实不回显]"; }
}
