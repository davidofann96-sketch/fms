package com.fms.audit;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import java.time.LocalDateTime;

public record AuditEvent(
    @JsonSerialize(using = ToStringSerializer.class) long eventId,
    String tenantCode,
    String action,
    String targetType,
    String targetCode,
    String beforeSnapshot,
    String afterSnapshot,
    String operator,
    boolean crossTenant,
    String sourceTenantCode,
    LocalDateTime createTime,
    String moduleCode,
    String changeSummary,
    String occurredAtIso,
    String eventRef,
    @JsonIgnore Integer eventSchemaVersion,
    @JsonIgnore ReadFacts readFacts
) {
    /** 只随查询投影传递的原始元数据。 */
    public record ReadFacts(String actorKind, Long userId, String username, String tenantName, String ip,
        String archiveBatchId) { }

    public AuditEvent(long eventId, String tenantCode, String action, String targetType, String targetCode,
        String beforeSnapshot, String afterSnapshot, String operator, boolean crossTenant,
        String sourceTenantCode, LocalDateTime createTime, String moduleCode, String changeSummary,
        String occurredAtIso, String eventRef, Integer eventSchemaVersion) {
        this(eventId, tenantCode, action, targetType, targetCode, beforeSnapshot, afterSnapshot, operator,
            crossTenant, sourceTenantCode, createTime, moduleCode, changeSummary, occurredAtIso, eventRef,
            eventSchemaVersion, null);
    }

    public AuditEvent withReadFacts(ReadFacts facts) {
        return new AuditEvent(eventId, tenantCode, action, targetType, targetCode, beforeSnapshot, afterSnapshot,
            operator, crossTenant, sourceTenantCode, createTime, moduleCode, changeSummary, occurredAtIso,
            eventRef, eventSchemaVersion, facts);
    }

    public AuditEvent(long eventId, String tenantCode, String action, String targetType, String targetCode,
        String beforeSnapshot, String afterSnapshot, String operator, boolean crossTenant,
        String sourceTenantCode, LocalDateTime createTime, String moduleCode, String changeSummary,
        String occurredAtIso, String eventRef) {
        this(eventId, tenantCode, action, targetType, targetCode, beforeSnapshot, afterSnapshot, operator,
            crossTenant, sourceTenantCode, createTime, moduleCode, changeSummary, occurredAtIso, eventRef, null);
    }

    public AuditEvent(long eventId, String tenantCode, String action, String targetType, String targetCode,
        String beforeSnapshot, String afterSnapshot, String operator, boolean crossTenant,
        String sourceTenantCode, LocalDateTime createTime, String moduleCode, String changeSummary,
        String occurredAtIso) {
        this(eventId, tenantCode, action, targetType, targetCode, beforeSnapshot, afterSnapshot, operator,
            crossTenant, sourceTenantCode, createTime, moduleCode, changeSummary, occurredAtIso, null);
    }

    AuditEvent withReference(String reference) {
        if (reference == null || reference.isBlank()) throw new IllegalArgumentException("审计事件定位值缺失");
        return new AuditEvent(eventId, tenantCode, action, targetType, targetCode, beforeSnapshot, afterSnapshot,
            operator, crossTenant, sourceTenantCode, createTime, moduleCode, changeSummary, occurredAtIso, reference,
            eventSchemaVersion, readFacts);
    }

    AuditEvent withSnapshots(String before, String after) {
        return new AuditEvent(eventId, tenantCode, action, targetType, targetCode, before, after, operator, crossTenant,
            sourceTenantCode, createTime, moduleCode, changeSummary, occurredAtIso, eventRef, eventSchemaVersion, readFacts);
    }

    public AuditEvent(
        long eventId,
        String tenantCode,
        String action,
        String targetType,
        String targetCode,
        String beforeSnapshot,
        String afterSnapshot,
        String operator,
        boolean crossTenant,
        String sourceTenantCode,
        LocalDateTime createTime
    ) {
        this(eventId, tenantCode, action, targetType, targetCode, beforeSnapshot, afterSnapshot,
            operator, crossTenant, sourceTenantCode, createTime, null, null, null);
    }

    public AuditEvent(
        long eventId,
        String tenantCode,
        String action,
        String targetType,
        String targetCode,
        String beforeSnapshot,
        String afterSnapshot,
        String operator,
        LocalDateTime createTime
    ) {
        this(eventId, tenantCode, action, targetType, targetCode, beforeSnapshot, afterSnapshot, operator, false, null, createTime);
    }
}
