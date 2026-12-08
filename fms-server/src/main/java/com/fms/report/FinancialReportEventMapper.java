package com.fms.report;

import com.fms.tenant.TenantTableRouteService.ReportReadScope;
import com.fms.tenant.TenantTableRouteService.ReportWriteScope;
import java.time.Instant;
import java.util.UUID;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;

/** 正式报表追加事件固定企业表读写。 */
@Mapper
interface FinancialReportEventMapper {
    String EVENT_COLUMNS = "event_id,event_key,snapshot_id,event_type,before_status,after_status,operator_name,"
        + "occurred_at_iso,reason,source_audit_scope,source_audit_event_id,content_sha256";

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportReadScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('financial_report_event'))"/>
        <bind name="table" value="checked.getFinancialReportEventTable()"/>
        SELECT event_id AS eventId, content_sha256 AS contentSha256
        FROM `${table}` WHERE BINARY event_key=BINARY #{eventKey}
        </script>
        """)
    @Results(id = "financialReportEventFingerprintColumns")
    @ConstructorArgs({
        @Arg(column = "eventId", javaType = String.class),
        @Arg(column = "contentSha256", javaType = String.class)
    })
    FinancialReportEventFingerprint selectRawEventFingerprintForRead(@Param("scope") ReportReadScope scope,
        @Param("eventKey") String eventKey);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('financial_report_event'))"/>
        <bind name="table" value="checked.getFinancialReportEventTable()"/>
        SELECT event_id AS eventId, content_sha256 AS contentSha256
        FROM `${table}` WHERE BINARY event_key=BINARY #{eventKey}
        </script>
        """)
    @ResultMap("financialReportEventFingerprintColumns")
    FinancialReportEventFingerprint selectRawEventFingerprintForWrite(@Param("scope") ReportWriteScope scope,
        @Param("eventKey") String eventKey);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.tenant.TenantTableRouteService$ReportReadScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('financial_report_event'))\"/>"
        + " SELECT " + EVENT_COLUMNS + " FROM `${checked.financialReportEventTable}` WHERE BINARY event_id=BINARY #{eventId}</script>")
    @Results(id = "financialReportEventColumns")
    @ConstructorArgs({
        @Arg(column = "event_id", javaType = String.class, id = true),
        @Arg(column = "event_key", javaType = String.class),
        @Arg(column = "snapshot_id", javaType = String.class),
        @Arg(column = "event_type", javaType = String.class),
        @Arg(column = "before_status", javaType = String.class),
        @Arg(column = "after_status", javaType = String.class),
        @Arg(column = "operator_name", javaType = String.class),
        @Arg(column = "occurred_at_iso", javaType = String.class),
        @Arg(column = "reason", javaType = String.class),
        @Arg(column = "source_audit_scope", javaType = String.class),
        @Arg(column = "source_audit_event_id", javaType = Long.class),
        @Arg(column = "content_sha256", javaType = String.class)
    })
    FinancialReportEventRow selectWrittenEventForRead(@Param("scope") ReportReadScope scope,
        @Param("eventId") String eventId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('financial_report_event'))\"/>"
        + " SELECT " + EVENT_COLUMNS + " FROM `${checked.financialReportEventTable}` WHERE BINARY event_id=BINARY #{eventId}</script>")
    @ResultMap("financialReportEventColumns")
    FinancialReportEventRow selectWrittenEventForWrite(@Param("scope") ReportWriteScope scope,
        @Param("eventId") String eventId);

    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportReadScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('financial_report_event'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('financial_report_event'))"/>
        INSERT INTO `${table}`
          (event_id, event_key, snapshot_id, event_type, before_status, after_status, operator_name,
           occurred_at_iso, reason, source_audit_scope, source_audit_event_id, content_sha256)
        VALUES
          (#{row.eventId}, #{row.eventKey}, #{row.snapshotId}, #{row.eventType}, #{row.beforeStatus},
           #{row.afterStatus}, #{row.operatorName}, #{row.occurredAtIso}, #{row.reason}, #{row.sourceAuditScope},
           #{row.sourceAuditEventId}, #{row.contentSha256})
        </script>
        """)
    int insertRawEventForRead(@Param("scope") ReportReadScope scope, @Param("row") FinancialReportEventRow row);

    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('financial_report_event'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('financial_report_event'))"/>
        INSERT INTO `${table}`
          (event_id, event_key, snapshot_id, event_type, before_status, after_status, operator_name,
           occurred_at_iso, reason, source_audit_scope, source_audit_event_id, content_sha256)
        VALUES
          (#{row.eventId}, #{row.eventKey}, #{row.snapshotId}, #{row.eventType}, #{row.beforeStatus},
           #{row.afterStatus}, #{row.operatorName}, #{row.occurredAtIso}, #{row.reason}, #{row.sourceAuditScope},
           #{row.sourceAuditEventId}, #{row.contentSha256})
        </script>
        """)
    int insertRawEventForWrite(@Param("scope") ReportWriteScope scope, @Param("row") FinancialReportEventRow row);

    /** 新事件返回实际读回行，存量幂等命中返回空。 */
    default FinancialReportEventRow appendEvent(ReportReadScope scope, FinancialReportEventRow row) {
        validate(row);
        scope.beforeSql();
        FinancialReportEventFingerprint existing = selectRawEventFingerprintForRead(scope, row.eventKey());
        scope.afterSql();
        if (existing != null) {
            if (row.eventId().equals(existing.eventId()) && row.contentSha256().equals(existing.contentSha256())) return null;
            throw invalidEvent();
        }
        scope.beforeSql();
        int inserted = insertRawEventForRead(scope, row);
        scope.afterSql();
        if (inserted != 1) throw invalidEvent();
        scope.beforeSql();
        var actual = selectWrittenEventForRead(scope, row.eventId());
        scope.afterSql();
        if (!row.equals(actual)) throw invalidEvent();
        return actual;
    }

    default FinancialReportEventRow appendEvent(ReportWriteScope scope, FinancialReportEventRow row) {
        validate(row);
        scope.beforeSql();
        FinancialReportEventFingerprint existing = selectRawEventFingerprintForWrite(scope, row.eventKey());
        scope.afterSql();
        if (existing != null) {
            if (row.eventId().equals(existing.eventId()) && row.contentSha256().equals(existing.contentSha256())) return null;
            throw invalidEvent();
        }
        scope.beforeSql();
        int inserted = insertRawEventForWrite(scope, row);
        scope.afterSql();
        if (inserted != 1) throw invalidEvent();
        scope.beforeSql();
        var actual = selectWrittenEventForWrite(scope, row.eventId());
        scope.afterSql();
        if (!row.equals(actual)) throw invalidEvent();
        return actual;
    }

    private static void validate(FinancialReportEventRow row) {
        if (row == null || !validUuid(row.eventId())
            || row.eventKey() == null || !row.eventKey().matches("[0-9a-f]{64}")
            || row.snapshotId() == null || row.snapshotId().isBlank() || row.snapshotId().length() > 160
            || !row.eventKey().equals(FinancialReportIntegrity.financialReportEventKey(row.eventId(), row.snapshotId()))
            || row.eventType() == null || row.eventType().isBlank() || row.eventType().length() > 32
            || (row.beforeStatus() != null && row.beforeStatus().length() > 32)
            || row.afterStatus() == null || row.afterStatus().isBlank() || row.afterStatus().length() > 32
            || row.operatorName() == null || row.operatorName().isBlank()
            || row.operatorName().codePointCount(0, row.operatorName().length()) > 1024
            || !validInstant(row.occurredAtIso())
            || (row.sourceAuditScope() != null && !row.sourceAuditScope().matches("[0-9a-f]{64}"))
            || row.contentSha256() == null || !row.contentSha256().matches("[0-9a-f]{64}")
            || !row.contentSha256().equals(FinancialReportIntegrity.financialReportEventContentSha256(row))) {
            throw invalidEvent();
        }
    }

    private static boolean validUuid(String value) {
        try {
            return value != null && UUID.fromString(value).toString().equals(value);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private static boolean validInstant(String value) {
        try {
            if (value == null || value.length() > 64) return false;
            Instant.parse(value);
            return true;
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private static IllegalArgumentException invalidEvent() {
        return new IllegalArgumentException("正式报表事件不符合结构约束");
    }
}
