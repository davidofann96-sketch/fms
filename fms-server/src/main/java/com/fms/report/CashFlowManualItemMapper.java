package com.fms.report;

import com.fms.tenant.TenantTableRouteService.ReportReadScope;
import com.fms.tenant.TenantTableRouteService.ReportWriteScope;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 现金流手工补录固定企业表读写。 */
@Mapper
interface CashFlowManualItemMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportReadScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('cash_flow_manual_item'))"/>
        <bind name="table" value="checked.getCashFlowManualItemTable()"/>
        SELECT fiscal_year AS year, fiscal_month AS month, item_key AS itemKey,
          period_amount AS periodAmount, remark
        FROM `${table}`
        WHERE fiscal_year=#{year} AND fiscal_month=#{month}
        ORDER BY BINARY item_key
        </script>
        """)
    @Results(id = "cashFlowManualItemColumns")
    @ConstructorArgs({
        @Arg(column = "year", javaType = Integer.class),
        @Arg(column = "month", javaType = Integer.class),
        @Arg(column = "itemKey", javaType = String.class),
        @Arg(column = "periodAmount", javaType = BigDecimal.class),
        @Arg(column = "remark", javaType = String.class)
    })
    List<CashFlowManualItemRow> selectRawManualItems(@Param("scope") ReportReadScope scope,
        @Param("year") int year, @Param("month") int month);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('cash_flow_manual_item'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('cash_flow_manual_item'))"/>
        SELECT fiscal_year AS year, fiscal_month AS month, item_key AS itemKey,
          period_amount AS periodAmount, remark
        FROM `${table}`
        WHERE fiscal_year=#{year} AND fiscal_month=#{month}
        ORDER BY BINARY item_key
        </script>
        """)
    @Results(id = "cashFlowManualItemWritePeriodColumns")
    @ConstructorArgs({
        @Arg(column = "year", javaType = Integer.class),
        @Arg(column = "month", javaType = Integer.class),
        @Arg(column = "itemKey", javaType = String.class),
        @Arg(column = "periodAmount", javaType = BigDecimal.class),
        @Arg(column = "remark", javaType = String.class)
    })
    List<CashFlowManualItemRow> selectRawManualItemsForWrite(@Param("scope") ReportWriteScope scope,
        @Param("year") int year, @Param("month") int month);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('cash_flow_manual_item'))"/>
        <bind name="table" value="checked.getCashFlowManualItemTable()"/>
        SELECT fiscal_year AS year, fiscal_month AS month, item_key AS itemKey,
          period_amount AS periodAmount, remark
        FROM `${table}`
        WHERE fiscal_year=#{year} AND fiscal_month=#{month} AND item_key=#{itemKey}
        FOR UPDATE
        </script>
        """)
    @Results(id = "cashFlowManualItemWriteColumns")
    @ConstructorArgs({
        @Arg(column = "year", javaType = Integer.class),
        @Arg(column = "month", javaType = Integer.class),
        @Arg(column = "itemKey", javaType = String.class),
        @Arg(column = "periodAmount", javaType = BigDecimal.class),
        @Arg(column = "remark", javaType = String.class)
    })
    CashFlowManualItemRow selectRawManualItemForUpdate(@Param("scope") ReportWriteScope scope,
        @Param("year") int year, @Param("month") int month, @Param("itemKey") String itemKey);

    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('cash_flow_manual_item'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('cash_flow_manual_item'))"/>
        INSERT INTO `${table}` (fiscal_year, fiscal_month, item_key, period_amount, remark)
        VALUES (#{row.year}, #{row.month}, #{row.itemKey}, #{row.periodAmount}, #{row.remark})
        </script>
        """)
    int insertRawManualItem(@Param("scope") ReportWriteScope scope, @Param("row") CashFlowManualItemRow row);

    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('cash_flow_manual_item'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('cash_flow_manual_item'))"/>
        UPDATE `${table}` SET period_amount=#{row.periodAmount}, remark=#{row.remark}, update_time=CURRENT_TIMESTAMP(6)
        WHERE fiscal_year=#{row.year} AND fiscal_month=#{row.month} AND item_key=#{row.itemKey}
        </script>
        """)
    int updateRawManualItem(@Param("scope") ReportWriteScope scope, @Param("row") CashFlowManualItemRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('cash_flow_manual_item_change'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('cash_flow_manual_item_change'))"/>
        SELECT event_id AS eventId, content_sha256 AS contentSha256
        FROM `${table}` WHERE BINARY event_key=BINARY #{eventKey}
        </script>
        """)
    @Results(id = "cashFlowManualItemChangeFingerprintColumns")
    @ConstructorArgs({
        @Arg(column = "eventId", javaType = String.class),
        @Arg(column = "contentSha256", javaType = String.class)
    })
    CashFlowManualItemChangeFingerprint selectRawChangeFingerprint(@Param("scope") ReportWriteScope scope,
        @Param("eventKey") String eventKey);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="access" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('cash_flow_manual_item_change')"/>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, access)"/>
        SELECT event_id,event_key,fiscal_year,fiscal_month,item_key,before_amount,after_amount,operator_name,
            occurred_at_iso,reason,source_audit_scope,source_audit_event_id,content_sha256
        FROM `${checked.getTable(access)}` WHERE BINARY event_id=BINARY #{eventId}
        </script>
        """)
    @ConstructorArgs({
        @Arg(column = "event_id", javaType = String.class, id = true),
        @Arg(column = "event_key", javaType = String.class),
        @Arg(column = "fiscal_year", javaType = Integer.class),
        @Arg(column = "fiscal_month", javaType = Integer.class),
        @Arg(column = "item_key", javaType = String.class),
        @Arg(column = "before_amount", javaType = BigDecimal.class),
        @Arg(column = "after_amount", javaType = BigDecimal.class),
        @Arg(column = "operator_name", javaType = String.class),
        @Arg(column = "occurred_at_iso", javaType = String.class),
        @Arg(column = "reason", javaType = String.class),
        @Arg(column = "source_audit_scope", javaType = String.class),
        @Arg(column = "source_audit_event_id", javaType = Long.class),
        @Arg(column = "content_sha256", javaType = String.class)
    })
    CashFlowManualItemChangeRow selectWrittenChange(@Param("scope") ReportWriteScope scope,
        @Param("eventId") String eventId);

    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('cash_flow_manual_item_change'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('cash_flow_manual_item_change'))"/>
        INSERT INTO `${table}`
          (event_id, event_key, fiscal_year, fiscal_month, item_key, before_amount, after_amount,
           operator_name, occurred_at_iso, reason, source_audit_scope, source_audit_event_id, content_sha256)
        VALUES
          (#{row.eventId}, #{row.eventKey}, #{row.year}, #{row.month}, #{row.itemKey}, #{row.beforeAmount},
           #{row.afterAmount}, #{row.operatorName}, #{row.occurredAtIso}, #{row.reason}, #{row.sourceAuditScope},
           #{row.sourceAuditEventId}, #{row.contentSha256})
        </script>
        """)
    int insertRawChange(@Param("scope") ReportWriteScope scope, @Param("row") CashFlowManualItemChangeRow row);

    default List<CashFlowManualItemRow> findManualItems(ReportReadScope scope, int year, int month) {
        if (scope == null || year < 1 || month < 1 || month > 12) throw invalidManualItem();
        scope.beforeSql();
        List<CashFlowManualItemRow> rows = selectRawManualItems(scope, year, month);
        scope.afterSql();
        if (rows == null) throw invalidManualItem();
        Set<String> keys = new HashSet<>();
        return rows.stream().map(row -> {
            checked(row, year, month);
            if (!keys.add(row.itemKey())) throw invalidManualItem();
            return row;
        }).toList();
    }

    default List<CashFlowManualItemRow> findManualItems(ReportWriteScope scope, int year, int month) {
        if (scope == null || year < 1 || month < 1 || month > 12) throw invalidManualItem();
        scope.beforeSql();
        List<CashFlowManualItemRow> rows = selectRawManualItemsForWrite(scope, year, month);
        scope.afterSql();
        if (rows == null) throw invalidManualItem();
        Set<String> keys = new HashSet<>();
        return rows.stream().map(row -> {
            checked(row, year, month);
            if (!keys.add(row.itemKey())) throw invalidManualItem();
            return row;
        }).toList();
    }

    default CashFlowManualItemRow saveManualItem(ReportWriteScope scope, CashFlowManualItemRow next) {
        checked(next, null, null);
        var before = findManualItemForUpdate(scope, next.year(), next.month(), next.itemKey());
        if (!next.hasSameValues(before)) writeLockedManualItem(scope, before, next);
        return before;
    }

    default CashFlowManualItemRow findManualItemForUpdate(ReportWriteScope scope, int year, int month, String itemKey) {
        if (scope == null || year < 1 || month < 1 || month > 12 || itemKey == null || itemKey.isBlank()
            || itemKey.codePointCount(0, itemKey.length()) > 128) throw invalidManualItem();
        scope.beforeSql();
        CashFlowManualItemRow row = selectRawManualItemForUpdate(scope, year, month, itemKey);
        scope.afterSql();
        if (row == null) return null;
        if (!itemKey.equals(row.itemKey())) throw invalidManualItem();
        return checked(row, year, month);
    }

    default void writeLockedManualItem(ReportWriteScope scope, CashFlowManualItemRow before, CashFlowManualItemRow next) {
        if (scope == null) throw invalidManualItem();
        checked(next, null, null);
        if (before != null && !next.itemKey().equals(checked(before, next.year(), next.month()).itemKey())) {
            throw invalidManualItem();
        }
        scope.beforeSql();
        int affected = before == null ? insertRawManualItem(scope, next) : updateRawManualItem(scope, next);
        scope.afterSql();
        if (affected != 1) throw invalidManualItem();
    }

    default CashFlowManualItemChangeRow appendChange(ReportWriteScope scope, CashFlowManualItemChangeRow row) {
        if (scope == null || row == null || !validUuid(row.eventId())
            || row.eventKey() == null || !row.eventKey().matches("[0-9a-f]{64}")
            || row.contentSha256() == null || !row.contentSha256().matches("[0-9a-f]{64}")
            || row.year() == null || row.year() < 1 || row.month() == null || row.month() < 1 || row.month() > 12
            || row.itemKey() == null || row.itemKey().isBlank() || row.itemKey().codePointCount(0, row.itemKey().length()) > 128
            || !validAmount(row.beforeAmount()) || !validAmount(row.afterAmount())
            || row.operatorName() == null || row.operatorName().isBlank()
            || row.operatorName().codePointCount(0, row.operatorName().length()) > 1024
            || !validInstant(row.occurredAtIso()) || row.reason() == null
            || row.reason().getBytes(StandardCharsets.UTF_8).length > 65535
            || (row.sourceAuditScope() != null && !row.sourceAuditScope().matches("[0-9a-f]{64}"))
            || !row.eventKey().equals(FinancialReportIntegrity.cashFlowChangeEventKey(
                row.eventId(), row.year(), row.month(), row.itemKey()))
            || !row.contentSha256().equals(FinancialReportIntegrity.cashFlowChangeContentSha256(row))) {
            throw invalidManualItem();
        }
        scope.beforeSql();
        CashFlowManualItemChangeFingerprint existing = selectRawChangeFingerprint(scope, row.eventKey());
        scope.afterSql();
        if (existing != null) {
            if (row.eventId().equals(existing.eventId()) && row.contentSha256().equals(existing.contentSha256())) return null;
            throw invalidManualItem();
        }
        scope.beforeSql();
        int inserted = insertRawChange(scope, row);
        scope.afterSql();
        if (inserted != 1) throw invalidManualItem();
        scope.beforeSql();
        var actual = selectWrittenChange(scope, row.eventId());
        scope.afterSql();
        if (actual == null || !row.eventId().equals(actual.eventId()) || !row.eventKey().equals(actual.eventKey())
            || !row.year().equals(actual.year()) || !row.month().equals(actual.month()) || !row.itemKey().equals(actual.itemKey())
            || actual.beforeAmount() == null || actual.afterAmount() == null
            || row.beforeAmount().compareTo(actual.beforeAmount()) != 0 || row.afterAmount().compareTo(actual.afterAmount()) != 0
            || !row.operatorName().equals(actual.operatorName()) || !row.occurredAtIso().equals(actual.occurredAtIso())
            || !row.reason().equals(actual.reason()) || !Objects.equals(row.sourceAuditScope(), actual.sourceAuditScope())
            || !Objects.equals(row.sourceAuditEventId(), actual.sourceAuditEventId())
            || !row.contentSha256().equals(actual.contentSha256())) throw invalidManualItem();
        return actual;
    }

    private static CashFlowManualItemRow checked(CashFlowManualItemRow row, Integer year, Integer month) {
        if (row == null || row.year() == null || row.month() == null
            || (year != null && !year.equals(row.year())) || (month != null && !month.equals(row.month()))
            || row.year() < 1 || row.month() < 1 || row.month() > 12
            || row.itemKey() == null || row.itemKey().isBlank()
            || row.itemKey().codePointCount(0, row.itemKey().length()) > 128
            || row.periodAmount() == null || row.periodAmount().scale() > 6
            || row.periodAmount().precision() > 18 || row.periodAmount().precision() - row.periodAmount().scale() > 12
            || row.remark() == null || row.remark().codePointCount(0, row.remark().length()) > 500) {
            throw invalidManualItem();
        }
        return row;
    }

    private static IllegalArgumentException invalidManualItem() {
        return new IllegalArgumentException("现金流人工补录行不符合结构约束");
    }

    private static boolean validAmount(BigDecimal amount) {
        return amount != null && amount.scale() <= 6 && amount.precision() <= 18
            && amount.precision() - amount.scale() <= 12;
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
}
