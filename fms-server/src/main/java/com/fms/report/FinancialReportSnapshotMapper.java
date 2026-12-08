package com.fms.report;

import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;
import com.fms.tenant.TenantTableRouteService.ReportReadScope;
import com.fms.tenant.TenantTableRouteService.ReportWriteScope;
import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface FinancialReportSnapshotMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        SELECT snapshot_id AS snapshotId, fiscal_year AS year, fiscal_month AS month,
          report_type AS reportType, status, template_code AS templateCode, template_name AS templateName,
          template_version AS templateVersion, period_type AS periodType, period_label AS periodLabel,
          period_start_month AS periodStartMonth, period_end_month AS periodEndMonth,
          generation_method AS generationMethod, data_basis AS dataBasis, prepared_by AS preparedBy,
          reviewed_by AS reviewedBy, responsible_person AS responsiblePerson,
          visible_columns_json AS visibleColumnsJson, rows_json AS rowsJson, validation_json AS validationJson,
          content_sha256 AS contentSha256
        FROM `${scope.financialReportSnapshotTable}`
        WHERE fiscal_year=#{year}
        <if test="month != null">AND fiscal_month=#{month}</if>
        ORDER BY fiscal_month, report_type
        </script>
        """)
    @Results(id = "financialReportSnapshotColumns")
    @ConstructorArgs({
        @Arg(column = "snapshotId", javaType = String.class),
        @Arg(column = "year", javaType = Integer.class),
        @Arg(column = "month", javaType = Integer.class),
        @Arg(column = "reportType", javaType = String.class),
        @Arg(column = "status", javaType = String.class),
        @Arg(column = "templateCode", javaType = String.class),
        @Arg(column = "templateName", javaType = String.class),
        @Arg(column = "templateVersion", javaType = String.class),
        @Arg(column = "periodType", javaType = String.class),
        @Arg(column = "periodLabel", javaType = String.class),
        @Arg(column = "periodStartMonth", javaType = Integer.class),
        @Arg(column = "periodEndMonth", javaType = Integer.class),
        @Arg(column = "generationMethod", javaType = String.class),
        @Arg(column = "dataBasis", javaType = String.class),
        @Arg(column = "preparedBy", javaType = String.class),
        @Arg(column = "reviewedBy", javaType = String.class),
        @Arg(column = "responsiblePerson", javaType = String.class),
        @Arg(column = "visibleColumnsJson", javaType = String.class),
        @Arg(column = "rowsJson", javaType = String.class),
        @Arg(column = "validationJson", javaType = String.class),
        @Arg(column = "contentSha256", javaType = String.class)
    })
    List<FinancialReportSnapshotRow> selectRawSnapshots(@Param("scope") ReportReadScope scope,
        @Param("year") int year, @Param("month") Integer month);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportReadScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('financial_report_snapshot'))"/>
        <bind name="table" value="checked.getFinancialReportSnapshotTable()"/>
        SELECT snapshot_id AS snapshotId, fiscal_year AS year, fiscal_month AS month,
          report_type AS reportType, status, template_code AS templateCode, template_name AS templateName,
          template_version AS templateVersion, period_type AS periodType, period_label AS periodLabel,
          period_start_month AS periodStartMonth, period_end_month AS periodEndMonth,
          generation_method AS generationMethod, data_basis AS dataBasis, prepared_by AS preparedBy,
          reviewed_by AS reviewedBy, responsible_person AS responsiblePerson,
          visible_columns_json AS visibleColumnsJson, rows_json AS rowsJson,
          validation_json AS validationJson, content_sha256 AS contentSha256
        FROM `${table}` WHERE snapshot_id=#{snapshotId} AND BINARY snapshot_id=BINARY #{snapshotId}
        </script>
        """)
    @ResultMap("financialReportSnapshotColumns")
    FinancialReportSnapshotRow selectRawSnapshot(@Param("scope") ReportReadScope scope,
        @Param("snapshotId") String snapshotId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('financial_report_snapshot'))"/>
        <bind name="table" value="checked.getFinancialReportSnapshotTable()"/>
        SELECT snapshot_id AS snapshotId, fiscal_year AS year, fiscal_month AS month,
          report_type AS reportType, status, template_code AS templateCode, template_name AS templateName,
          template_version AS templateVersion, period_type AS periodType, period_label AS periodLabel,
          period_start_month AS periodStartMonth, period_end_month AS periodEndMonth,
          generation_method AS generationMethod, data_basis AS dataBasis, prepared_by AS preparedBy,
          reviewed_by AS reviewedBy, responsible_person AS responsiblePerson,
          visible_columns_json AS visibleColumnsJson, rows_json AS rowsJson,
          validation_json AS validationJson, content_sha256 AS contentSha256
        FROM `${table}` WHERE snapshot_id=#{snapshotId} AND BINARY snapshot_id=BINARY #{snapshotId}
        </script>
        """)
    @ResultMap("financialReportSnapshotColumns")
    FinancialReportSnapshotRow selectRawSnapshotForWrite(@Param("scope") ReportWriteScope scope,
        @Param("snapshotId") String snapshotId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('financial_report_snapshot'))"/>
        <bind name="table" value="checked.getFinancialReportSnapshotTable()"/>
        SELECT snapshot_id AS snapshotId, fiscal_year AS year, fiscal_month AS month,
          report_type AS reportType, status, template_code AS templateCode, template_name AS templateName,
          template_version AS templateVersion, period_type AS periodType, period_label AS periodLabel,
          period_start_month AS periodStartMonth, period_end_month AS periodEndMonth,
          generation_method AS generationMethod, data_basis AS dataBasis, prepared_by AS preparedBy,
          reviewed_by AS reviewedBy, responsible_person AS responsiblePerson,
          visible_columns_json AS visibleColumnsJson, rows_json AS rowsJson,
          validation_json AS validationJson, content_sha256 AS contentSha256
        FROM `${table}` WHERE fiscal_year=#{year} AND fiscal_month=#{month}
        ORDER BY snapshot_id
        </script>
        """)
    @ResultMap("financialReportSnapshotColumns")
    List<FinancialReportSnapshotRow> selectRawSnapshotsForWrite(@Param("scope") ReportWriteScope scope,
        @Param("year") int year, @Param("month") int month);

    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportReadScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('financial_report_snapshot'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('financial_report_snapshot'))"/>
        INSERT INTO `${table}`
          (snapshot_id, fiscal_year, fiscal_month, report_type, status, template_code, template_name,
           template_version, period_type, period_label, period_start_month, period_end_month,
           generation_method, data_basis, prepared_by, reviewed_by, responsible_person,
           visible_columns_json, rows_json, validation_json, content_sha256)
        VALUES
          (#{row.snapshotId}, #{row.year}, #{row.month}, #{row.reportType}, #{row.status}, #{row.templateCode},
           #{row.templateName}, #{row.templateVersion}, #{row.periodType}, #{row.periodLabel},
           #{row.periodStartMonth}, #{row.periodEndMonth}, #{row.generationMethod}, #{row.dataBasis},
           #{row.preparedBy}, #{row.reviewedBy}, #{row.responsiblePerson}, #{row.visibleColumnsJson},
           #{row.rowsJson}, #{row.validationJson}, #{row.contentSha256})
        </script>
        """)
    int insertRawSnapshot(@Param("scope") ReportReadScope scope, @Param("row") FinancialReportSnapshotRow row);

    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('financial_report_snapshot'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('financial_report_snapshot'))"/>
        UPDATE `${table}` SET status=#{status}, reviewed_by=#{reviewedBy}, update_time=CURRENT_TIMESTAMP(6)
        WHERE snapshot_id=#{snapshotId} AND BINARY status=BINARY #{expectedStatus}
          AND content_sha256=#{contentSha256}
        </script>
        """)
    int updateRawStatus(@Param("scope") ReportWriteScope scope, @Param("snapshotId") String snapshotId,
        @Param("expectedStatus") String expectedStatus, @Param("status") String status,
        @Param("reviewedBy") String reviewedBy, @Param("contentSha256") String contentSha256);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('financial_report_snapshot'))"/>
        <bind name="table" value="checked.getFinancialReportSnapshotTable()"/>
        SELECT COUNT(*) FROM `${table}`
        WHERE fiscal_year=#{year} AND fiscal_month=#{month}
          AND BINARY report_type=BINARY #{reportType} AND BINARY status=BINARY #{status}
        </script>
        """)
    int countRawByPeriodAndStatus(@Param("scope") ReportWriteScope scope, @Param("year") int year,
        @Param("month") int month, @Param("reportType") String reportType, @Param("status") String status);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$PeriodBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('financial_report_snapshot'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('financial_report_snapshot'))"/>
        SELECT COUNT(*) FROM `${table}`
        WHERE fiscal_year=#{year} AND fiscal_month=#{month}
          AND BINARY status=BINARY '\u5df2\u9501\u5b9a'
        </script>
        """)
    Integer countRawLockedByPeriod(@Param("scope") PeriodBusinessScope scope, @Param("year") int year,
        @Param("month") int month);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('financial_report_snapshot'))"/>
        <bind name="table" value="checked.getFinancialReportSnapshotTable()"/>
        SELECT COUNT(*) FROM `${table}`
        WHERE BINARY template_code=BINARY #{templateCode}
        </script>
        """)
    int countRawByTemplate(@Param("scope") ReportWriteScope scope, @Param("templateCode") String templateCode);

    default List<FinancialReportSnapshotRow> findSnapshots(ReportReadScope scope, int year, Integer month) {
        requireScope(scope);
        scope.beforeSql();
        ReportReadScope.requireForSql(scope);
        List<FinancialReportSnapshotRow> rows = selectRawSnapshots(scope, year, month);
        scope.afterSql();
        if (rows == null) throw invalidScope();
        rows.forEach(row -> {
            if (!validSnapshotRow(row)) throw invalidScope();
            FinancialReportIntegrity.validateSnapshot(row);
        });
        return rows;
    }

    default FinancialReportSnapshotRow findSnapshot(ReportReadScope scope, String snapshotId) {
        if (scope == null || snapshotId == null || snapshotId.isBlank() || snapshotId.length() > 160) throw invalidScope();
        scope.beforeSql();
        FinancialReportSnapshotRow row = selectRawSnapshot(scope, snapshotId);
        scope.afterSql();
        if (row != null && (!snapshotId.equals(row.snapshotId()) || !validSnapshotRow(row))) throw invalidScope();
        if (row != null) FinancialReportIntegrity.validateSnapshot(row);
        return row;
    }

    default FinancialReportSnapshotRow findSnapshotForWrite(ReportWriteScope scope, String snapshotId) {
        if (scope == null || snapshotId == null || snapshotId.isBlank() || snapshotId.length() > 160) throw invalidScope();
        scope.beforeSql();
        FinancialReportSnapshotRow row = selectRawSnapshotForWrite(scope, snapshotId);
        scope.afterSql();
        if (row != null && (!snapshotId.equals(row.snapshotId()) || !validSnapshotRow(row))) throw invalidScope();
        if (row != null) FinancialReportIntegrity.validateSnapshot(row);
        return row;
    }

    default List<FinancialReportSnapshotRow> findSnapshotsForWrite(ReportWriteScope scope, int year, int month) {
        if (scope == null || year < 1 || month < 1 || month > 12) throw invalidScope();
        scope.beforeSql();
        List<FinancialReportSnapshotRow> rows = selectRawSnapshotsForWrite(scope, year, month);
        scope.afterSql();
        if (rows == null) throw invalidScope();
        rows.forEach(row -> {
            if (!validSnapshotRow(row) || row.year() != year || row.month() != month) throw invalidScope();
            FinancialReportIntegrity.validateSnapshot(row);
        });
        return rows;
    }

    default void insertSnapshot(ReportReadScope scope, FinancialReportSnapshotRow row) {
        if (scope == null || !validSnapshotRow(row)) throw invalidScope();
        FinancialReportIntegrity.validateSnapshot(row);
        scope.beforeSql();
        int inserted = insertRawSnapshot(scope, row);
        scope.afterSql();
        if (inserted != 1) throw invalidScope();
    }

    default void updateStatus(ReportWriteScope scope, String snapshotId, String expectedStatus,
        String status, String reviewedBy, String contentSha256) {
        if (scope == null || snapshotId == null || snapshotId.isBlank() || expectedStatus == null
            || status == null || contentSha256 == null || !contentSha256.matches("[0-9a-f]{64}")) throw invalidScope();
        scope.beforeSql();
        int updated = updateRawStatus(scope, snapshotId, expectedStatus, status, reviewedBy, contentSha256);
        scope.afterSql();
        if (updated != 1) throw invalidScope();
    }

    default boolean hasStatus(ReportWriteScope scope, int year, int month, String reportType, String status) {
        if (scope == null || year < 1 || month < 1 || month > 12 || reportType == null || status == null) {
            throw invalidScope();
        }
        scope.beforeSql();
        int count = countRawByPeriodAndStatus(scope, year, month, reportType, status);
        scope.afterSql();
        if (count < 0) throw invalidScope();
        return count > 0;
    }

    default boolean hasTemplateSnapshot(ReportWriteScope scope, String templateCode) {
        if (scope == null || templateCode == null || templateCode.isBlank()
            || templateCode.codePointCount(0, templateCode.length()) > 128) throw invalidScope();
        scope.beforeSql();
        int count = countRawByTemplate(scope, templateCode);
        scope.afterSql();
        if (count < 0) throw invalidScope();
        return count > 0;
    }

    default boolean hasLockedSnapshot(PeriodBusinessScope scope, int year, int month) {
        if (scope == null || year < 1 || month < 1 || month > 12) throw invalidScope();
        scope.beforeSql();
        Integer count;
        Throwable failure = null;
        try {
            count = countRawLockedByPeriod(scope, year, month);
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            cleanup(scope::afterSql, failure);
        }
        if (count == null || count < 0) throw invalidScope();
        return count > 0;
    }

    private static void cleanup(Runnable action, Throwable failure) {
        try {
            action.run();
        } catch (RuntimeException | Error cleanupFailure) {
            if (failure != null) failure.addSuppressed(cleanupFailure);
            else throw cleanupFailure;
        }
    }

    private static void requireScope(ReportReadScope scope) {
        if (scope == null) throw invalidScope();
    }

    private static IllegalArgumentException invalidScope() {
        return new IllegalArgumentException("正式报表快照读取作用域无效");
    }

    private static boolean validSnapshotRow(FinancialReportSnapshotRow row) {
        return row != null && row.snapshotId() != null && !row.snapshotId().isBlank()
            && row.snapshotId().length() <= 160 && row.year() != null && row.year() > 0
            && row.month() != null && row.month() >= 1 && row.month() <= 12
            && row.reportType() != null && row.status() != null && row.templateCode() != null
            && row.templateName() != null && row.templateVersion() != null && row.periodType() != null
            && row.periodLabel() != null && row.periodStartMonth() != null && row.periodEndMonth() != null
            && row.generationMethod() != null && row.dataBasis() != null
            && row.visibleColumnsJson() != null && row.rowsJson() != null && row.validationJson() != null
            && row.contentSha256() != null && row.contentSha256().matches("[0-9a-f]{64}");
    }
}
