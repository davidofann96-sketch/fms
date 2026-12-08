package com.fms.asset;

import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
interface AssetDepreciationTaskMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_depreciation_task'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_depreciation_task'))"/>
        SELECT task_id AS taskId, accounting_year AS accountingYear, accounting_month AS accountingMonth,
            idempotency_key AS idempotencyKey, trigger_source AS triggerSource, operator_name AS operatorName,
            status_code AS statusCode, CAST(blockers_json AS CHAR) AS blockersJson, batch_id AS batchId,
            voucher_id AS voucherId, voucher_internal_no AS voucherInternalNo,
            started_at_iso AS startedAtIso, finished_at_iso AS finishedAtIso
        FROM `${table}`
        WHERE accounting_year=#{year,jdbcType=INTEGER} AND accounting_month=#{month,jdbcType=INTEGER}
        ORDER BY task_id LIMIT 2
        </script>
        """)
    @Results(id = "assetDepreciationTaskColumns")
    @ConstructorArgs({
        @Arg(column = "taskId", javaType = Long.class),
        @Arg(column = "accountingYear", javaType = Integer.class),
        @Arg(column = "accountingMonth", javaType = Integer.class),
        @Arg(column = "idempotencyKey", javaType = String.class),
        @Arg(column = "triggerSource", javaType = String.class),
        @Arg(column = "operatorName", javaType = String.class),
        @Arg(column = "statusCode", javaType = String.class),
        @Arg(column = "blockersJson", javaType = String.class),
        @Arg(column = "batchId", javaType = Long.class),
        @Arg(column = "voucherId", javaType = Long.class),
        @Arg(column = "voucherInternalNo", javaType = String.class),
        @Arg(column = "startedAtIso", javaType = String.class),
        @Arg(column = "finishedAtIso", javaType = String.class)
    })
    List<AssetDepreciationTaskRow> selectRawByPeriod(@Param("scope") AssetBusinessScope scope,
        @Param("year") int year, @Param("month") int month);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_depreciation_task'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_depreciation_task'))"/>
        SELECT task_id AS taskId, accounting_year AS accountingYear, accounting_month AS accountingMonth,
            idempotency_key AS idempotencyKey, trigger_source AS triggerSource, operator_name AS operatorName,
            status_code AS statusCode, CAST(blockers_json AS CHAR) AS blockersJson, batch_id AS batchId,
            voucher_id AS voucherId, voucher_internal_no AS voucherInternalNo,
            started_at_iso AS startedAtIso, finished_at_iso AS finishedAtIso
        FROM `${table}` ORDER BY task_id DESC
        </script>
        """)
    @Results(id = "assetDepreciationTaskListColumns")
    @ConstructorArgs({
        @Arg(column = "taskId", javaType = Long.class),
        @Arg(column = "accountingYear", javaType = Integer.class),
        @Arg(column = "accountingMonth", javaType = Integer.class),
        @Arg(column = "idempotencyKey", javaType = String.class),
        @Arg(column = "triggerSource", javaType = String.class),
        @Arg(column = "operatorName", javaType = String.class),
        @Arg(column = "statusCode", javaType = String.class),
        @Arg(column = "blockersJson", javaType = String.class),
        @Arg(column = "batchId", javaType = Long.class),
        @Arg(column = "voucherId", javaType = Long.class),
        @Arg(column = "voucherInternalNo", javaType = String.class),
        @Arg(column = "startedAtIso", javaType = String.class),
        @Arg(column = "finishedAtIso", javaType = String.class)
    })
    List<AssetDepreciationTaskRow> selectRawTasks(@Param("scope") AssetBusinessScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_depreciation_task'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_depreciation_task'))"/>
        SELECT COALESCE(MAX(task_id), 0) FROM `${table}`
        </script>
        """)
    Long selectRawMaxTaskId(@Param("scope") AssetBusinessScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('asset_depreciation_task'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('asset_depreciation_task'))"/>
        INSERT INTO `${table}` (task_id, accounting_year, accounting_month, idempotency_key, trigger_source,
            operator_name, status_code, blockers_json, batch_id, voucher_id, voucher_internal_no,
            started_at_iso, finished_at_iso)
        VALUES (#{row.taskId,jdbcType=BIGINT}, #{row.accountingYear,jdbcType=INTEGER},
            #{row.accountingMonth,jdbcType=INTEGER}, #{row.idempotencyKey,jdbcType=LONGVARCHAR},
            #{row.triggerSource,jdbcType=LONGVARCHAR}, #{row.operatorName,jdbcType=LONGVARCHAR},
            #{row.statusCode,jdbcType=VARCHAR}, #{row.blockersJson,jdbcType=LONGVARCHAR},
            #{row.batchId,jdbcType=BIGINT}, #{row.voucherId,jdbcType=BIGINT},
            #{row.voucherInternalNo,jdbcType=LONGVARCHAR}, #{row.startedAtIso,jdbcType=VARCHAR},
            #{row.finishedAtIso,jdbcType=VARCHAR})
        </script>
        """)
    int insertRaw(@Param("scope") AssetBusinessScope scope, @Param("row") AssetDepreciationTaskRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('asset_depreciation_task'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('asset_depreciation_task'))"/>
        UPDATE `${table}` SET idempotency_key=#{row.idempotencyKey,jdbcType=LONGVARCHAR},
            trigger_source=#{row.triggerSource,jdbcType=LONGVARCHAR},
            operator_name=#{row.operatorName,jdbcType=LONGVARCHAR}, status_code=#{row.statusCode,jdbcType=VARCHAR},
            blockers_json=#{row.blockersJson,jdbcType=LONGVARCHAR}, batch_id=#{row.batchId,jdbcType=BIGINT},
            voucher_id=#{row.voucherId,jdbcType=BIGINT},
            voucher_internal_no=#{row.voucherInternalNo,jdbcType=LONGVARCHAR},
            started_at_iso=#{row.startedAtIso,jdbcType=VARCHAR}, finished_at_iso=#{row.finishedAtIso,jdbcType=VARCHAR}
        WHERE task_id=#{row.taskId,jdbcType=BIGINT} AND accounting_year=#{row.accountingYear,jdbcType=INTEGER}
            AND accounting_month=#{row.accountingMonth,jdbcType=INTEGER}
        </script>
        """)
    int updateRaw(@Param("scope") AssetBusinessScope scope, @Param("row") AssetDepreciationTaskRow row);

    default Optional<AssetDepreciationTask> findByPeriod(AssetBusinessScope scope, int year, int month) {
        requireScope(scope);
        scope.beforeSql();
        List<AssetDepreciationTaskRow> rows;
        try {
            rows = selectRawByPeriod(scope, year, month);
        } finally {
            scope.afterSql();
        }
        if (rows.size() > 1) throw invalidTaskTable();
        return rows.stream().findFirst().map(row -> row.toTask(scope.getTenantCode()));
    }

    default List<AssetDepreciationTask> findTasks(AssetBusinessScope scope) {
        requireScope(scope);
        scope.beforeSql();
        List<AssetDepreciationTaskRow> rows;
        try {
            rows = selectRawTasks(scope);
        } finally {
            scope.afterSql();
        }
        return rows.stream().map(row -> row.toTask(scope.getTenantCode())).toList();
    }

    default long nextTaskId(AssetBusinessScope scope) {
        requireScope(scope);
        scope.beforeSql();
        Long maxTaskId;
        try {
            maxTaskId = selectRawMaxTaskId(scope);
        } finally {
            scope.afterSql();
        }
        if (maxTaskId == null || maxTaskId < 0) throw invalidTaskTable();
        return nextTaskId(maxTaskId);
    }

    static long nextTaskId(long maxTaskId) {
        if (maxTaskId < 0 || maxTaskId == Long.MAX_VALUE) throw new IllegalStateException("折旧任务ID已达上限或存储无效");
        return maxTaskId + 1;
    }

    default void insert(AssetBusinessScope scope, AssetDepreciationTaskRow row) {
        requireScope(scope);
        if (row == null) throw invalidTaskTable();
        scope.beforeSql();
        int affected;
        try {
            affected = insertRaw(scope, row);
        } finally {
            scope.afterSql();
        }
        if (affected != 1) throw invalidTaskTable();
    }

    default void update(AssetBusinessScope scope, AssetDepreciationTaskRow row) {
        requireScope(scope);
        if (row == null) throw invalidTaskTable();
        scope.beforeSql();
        int affected;
        try {
            affected = updateRaw(scope, row);
        } finally {
            scope.afterSql();
        }
        if (affected != 1) throw invalidTaskTable();
    }

    private static void requireScope(AssetBusinessScope scope) {
        if (scope == null) throw invalidTaskTable();
    }

    private static TenantLifecycleFenceException invalidTaskTable() {
        return new TenantLifecycleFenceException("折旧任务企业作用域或固定表持久化结果无效");
    }
}
