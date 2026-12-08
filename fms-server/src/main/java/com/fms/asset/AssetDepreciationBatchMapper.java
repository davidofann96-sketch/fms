package com.fms.asset;

import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
interface AssetDepreciationBatchMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('depreciation_batch'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('depreciation_batch'))"/>
        SELECT 1 FROM `${table}`
        WHERE accounting_year=#{year,jdbcType=INTEGER} AND accounting_month=#{month,jdbcType=INTEGER}
          AND (status IS NULL OR status &lt;&gt; 'CANCELLED')
        LIMIT 1
        </script>
        """)
    Integer selectRawActivePeriod(@Param("scope") AssetBusinessScope scope,
        @Param("year") int year, @Param("month") int month);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('depreciation_record'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('depreciation_record'))"/>
        SELECT 1 FROM `${table}` WHERE asset_id=#{assetId,jdbcType=BIGINT} LIMIT 1
        </script>
        """)
    Integer selectRawRecordForAsset(@Param("scope") AssetBusinessScope scope,
        @Param("assetId") long assetId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('depreciation_batch'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('depreciation_batch'))"/>
        SELECT id, batch_no AS batchNo, accounting_year AS accountingYear,
            accounting_month AS accountingMonth, total_amount AS totalAmount, status,
            voucher_id AS voucherId, voucher_internal_no AS voucherInternalNo,
            details_is_null AS detailsIsNull, created_at AS createdAt
        FROM `${table}`
        <where>
            <if test="year != null">AND accounting_year=#{year,jdbcType=INTEGER}</if>
            <if test="month != null">AND accounting_month=#{month,jdbcType=INTEGER}</if>
        </where>
        ORDER BY id DESC
        </script>
        """)
    @Results(id = "assetDepreciationBatchColumns")
    @ConstructorArgs({
        @Arg(column = "id", javaType = Long.class),
        @Arg(column = "batchNo", javaType = byte[].class),
        @Arg(column = "accountingYear", javaType = Integer.class),
        @Arg(column = "accountingMonth", javaType = Integer.class),
        @Arg(column = "totalAmount", javaType = BigDecimal.class),
        @Arg(column = "status", javaType = String.class),
        @Arg(column = "voucherId", javaType = Long.class),
        @Arg(column = "voucherInternalNo", javaType = String.class),
        @Arg(column = "detailsIsNull", javaType = Integer.class),
        @Arg(column = "createdAt", javaType = String.class)
    })
    List<AssetDepreciationBatchRow> selectRawBatches(@Param("scope") AssetBusinessScope scope,
        @Param("year") Integer year, @Param("month") Integer month);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('depreciation_batch'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('depreciation_batch'))"/>
        SELECT id, batch_no AS batchNo, accounting_year AS accountingYear,
            accounting_month AS accountingMonth, total_amount AS totalAmount, status,
            voucher_id AS voucherId, voucher_internal_no AS voucherInternalNo,
            details_is_null AS detailsIsNull, created_at AS createdAt
        FROM `${table}` WHERE id=#{batchId,jdbcType=BIGINT}
        </script>
        """)
    @ResultMap("assetDepreciationBatchColumns")
    AssetDepreciationBatchRow selectRawBatch(@Param("scope") AssetBusinessScope scope,
        @Param("batchId") long batchId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('depreciation_batch'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('depreciation_batch'))"/>
        SELECT id, batch_no AS batchNo, accounting_year AS accountingYear,
            accounting_month AS accountingMonth, total_amount AS totalAmount, status,
            voucher_id AS voucherId, voucher_internal_no AS voucherInternalNo,
            details_is_null AS detailsIsNull, created_at AS createdAt
        FROM `${table}` WHERE accounting_year=#{year,jdbcType=INTEGER}
            AND accounting_month=#{month,jdbcType=INTEGER}
            AND (status IS NULL OR status &lt;&gt; 'CANCELLED')
        ORDER BY id DESC LIMIT 2
        </script>
        """)
    @ResultMap("assetDepreciationBatchColumns")
    List<AssetDepreciationBatchRow> selectRawActiveBatches(@Param("scope") AssetBusinessScope scope,
        @Param("year") int year, @Param("month") int month);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('depreciation_batch'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('depreciation_batch'))"/>
        SELECT COALESCE(MAX(id), 0) FROM `${table}`
        </script>
        """)
    Long selectRawMaxBatchId(@Param("scope") AssetBusinessScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('depreciation_record'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('depreciation_record'))"/>
        SELECT batch_id AS batchId, line_no AS lineNo, asset_id AS assetId,
            asset_code AS assetCode, asset_name AS assetName,
            department_code AS departmentCode, expense_subject_code AS expenseSubjectCode,
            depreciation_amount AS depreciationAmount, accumulated_before AS accumulatedBefore,
            net_value_before AS netValueBefore, accumulated_after AS accumulatedAfter,
            net_value_after AS netValueAfter, depreciation_method AS depreciationMethod,
            useful_years AS usefulYears, residual_rate AS residualRate,
            calculation_formula AS calculationFormula, CAST(calculation_snapshot AS CHAR) AS calculationSnapshot
        FROM `${table}` WHERE batch_id IN
        <foreach collection="batchIds" item="batchId" open="(" separator="," close=")">
            #{batchId,jdbcType=BIGINT}
        </foreach>
        ORDER BY batch_id, line_no
        </script>
        """)
    @Results(id = "assetDepreciationRecordColumns")
    @ConstructorArgs({
        @Arg(column = "batchId", javaType = Long.class),
        @Arg(column = "lineNo", javaType = Integer.class),
        @Arg(column = "assetId", javaType = Long.class),
        @Arg(column = "assetCode", javaType = byte[].class),
        @Arg(column = "assetName", javaType = String.class),
        @Arg(column = "departmentCode", javaType = byte[].class),
        @Arg(column = "expenseSubjectCode", javaType = byte[].class),
        @Arg(column = "depreciationAmount", javaType = BigDecimal.class),
        @Arg(column = "accumulatedBefore", javaType = BigDecimal.class),
        @Arg(column = "netValueBefore", javaType = BigDecimal.class),
        @Arg(column = "accumulatedAfter", javaType = BigDecimal.class),
        @Arg(column = "netValueAfter", javaType = BigDecimal.class),
        @Arg(column = "depreciationMethod", javaType = String.class),
        @Arg(column = "usefulYears", javaType = Integer.class),
        @Arg(column = "residualRate", javaType = BigDecimal.class),
        @Arg(column = "calculationFormula", javaType = String.class),
        @Arg(column = "calculationSnapshot", javaType = String.class)
    })
    List<AssetDepreciationRecordRow> selectRawRecords(@Param("scope") AssetBusinessScope scope,
        @Param("batchIds") List<Long> batchIds);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('depreciation_batch'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('depreciation_batch'))"/>
        INSERT INTO `${table}` (id, batch_no, accounting_year, accounting_month, total_amount,
            status, voucher_id, voucher_internal_no, details_is_null, created_at)
        VALUES (#{row.id,jdbcType=BIGINT}, #{row.batchNo,jdbcType=VARBINARY},
            #{row.accountingYear,jdbcType=INTEGER}, #{row.accountingMonth,jdbcType=INTEGER},
            #{row.totalAmount,jdbcType=DECIMAL}, #{row.status,jdbcType=VARCHAR},
            #{row.voucherId,jdbcType=BIGINT}, #{row.voucherInternalNo,jdbcType=LONGVARCHAR},
            #{row.detailsIsNull,jdbcType=TINYINT}, #{row.createdAt,jdbcType=VARCHAR})
        </script>
        """)
    int insertRawBatch(@Param("scope") AssetBusinessScope scope, @Param("row") AssetDepreciationBatchRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('depreciation_record'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('depreciation_record'))"/>
        INSERT INTO `${table}` (batch_id, line_no, asset_id, asset_code, asset_name,
            department_code, expense_subject_code, depreciation_amount, accumulated_before,
            net_value_before, accumulated_after, net_value_after, depreciation_method,
            useful_years, residual_rate, calculation_formula, calculation_snapshot)
        VALUES (#{row.batchId,jdbcType=BIGINT}, #{row.lineNo,jdbcType=INTEGER},
            #{row.assetId,jdbcType=BIGINT}, #{row.assetCode,jdbcType=VARBINARY},
            #{row.assetName,jdbcType=LONGVARCHAR}, #{row.departmentCode,jdbcType=VARBINARY},
            #{row.expenseSubjectCode,jdbcType=VARBINARY}, #{row.depreciationAmount,jdbcType=DECIMAL},
            #{row.accumulatedBefore,jdbcType=DECIMAL}, #{row.netValueBefore,jdbcType=DECIMAL},
            #{row.accumulatedAfter,jdbcType=DECIMAL}, #{row.netValueAfter,jdbcType=DECIMAL},
            #{row.depreciationMethod,jdbcType=LONGVARCHAR}, #{row.usefulYears,jdbcType=INTEGER},
            #{row.residualRate,jdbcType=DECIMAL}, #{row.calculationFormula,jdbcType=LONGVARCHAR},
            #{row.calculationSnapshot,jdbcType=LONGVARCHAR})
        </script>
        """)
    int insertRawRecord(@Param("scope") AssetBusinessScope scope, @Param("row") AssetDepreciationRecordRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('depreciation_batch'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('depreciation_batch'))"/>
        UPDATE `${table}` SET status=#{nextStatus,jdbcType=VARCHAR}
        WHERE id=#{batchId,jdbcType=BIGINT} AND accounting_year=#{year,jdbcType=INTEGER}
            AND accounting_month=#{month,jdbcType=INTEGER}
            AND status &lt;=> #{expectedStatus,jdbcType=VARCHAR}
        </script>
        """)
    int updateRawBatchStatus(@Param("scope") AssetBusinessScope scope, @Param("batchId") long batchId,
        @Param("year") int year, @Param("month") int month, @Param("expectedStatus") String expectedStatus,
        @Param("nextStatus") String nextStatus);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('fixed_asset'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('fixed_asset'))"/>
        UPDATE `${table}` SET accumulated_depreciation=#{nextAccumulated,jdbcType=DECIMAL},
            fully_depreciated=#{fullyDepreciated,jdbcType=TINYINT}, updated_at=#{updatedAt,jdbcType=VARCHAR}
        WHERE id=#{assetId,jdbcType=BIGINT}
            AND accumulated_depreciation &lt;=> #{expectedAccumulated,jdbcType=DECIMAL}
        </script>
        """)
    int updateRawAccumulatedDepreciation(@Param("scope") AssetBusinessScope scope,
        @Param("assetId") long assetId, @Param("expectedAccumulated") BigDecimal expectedAccumulated,
        @Param("nextAccumulated") BigDecimal nextAccumulated, @Param("fullyDepreciated") boolean fullyDepreciated,
        @Param("updatedAt") String updatedAt);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset'))"/>
        SELECT accumulated_depreciation AS accumulatedDepreciation, fully_depreciated AS fullyDepreciated
        FROM `${table}` WHERE id=#{assetId,jdbcType=BIGINT}
        </script>
        """)
    @ConstructorArgs({
        @Arg(column = "accumulatedDepreciation", javaType = BigDecimal.class),
        @Arg(column = "fullyDepreciated", javaType = Integer.class)
    })
    DepreciationState selectRawDepreciationState(@Param("scope") AssetBusinessScope scope,
        @Param("assetId") long assetId);

    record DepreciationState(BigDecimal accumulatedDepreciation, Integer fullyDepreciated) {}

    default boolean existsActivePeriod(AssetBusinessScope scope, int year, int month) {
        requireScope(scope);
        scope.beforeSql();
        Integer found;
        try { found = selectRawActivePeriod(scope, year, month); }
        finally { scope.afterSql(); }
        return found != null;
    }

    default boolean hasAnyRecordForAsset(AssetBusinessScope scope, long assetId) {
        requireScope(scope);
        if (assetId <= 0) throw invalidBatchStorage();
        scope.beforeSql();
        Integer found;
        try { found = selectRawRecordForAsset(scope, assetId); }
        finally { scope.afterSql(); }
        return found != null;
    }

    default long nextBatchId(AssetBusinessScope scope) {
        requireScope(scope);
        scope.beforeSql();
        Long maxId;
        try { maxId = selectRawMaxBatchId(scope); }
        finally { scope.afterSql(); }
        if (maxId == null || maxId < 0 || maxId == Long.MAX_VALUE) throw invalidBatchStorage();
        return maxId + 1;
    }

    default List<AssetDepreciationBatch> findBatches(AssetBusinessScope scope, Integer year, Integer month) {
        requireScope(scope);
        scope.beforeSql();
        List<AssetDepreciationBatchRow> rows;
        try { rows = selectRawBatches(scope, year, month); }
        finally { scope.afterSql(); }
        return assemble(scope, rows);
    }

    default AssetDepreciationBatch findBatch(AssetBusinessScope scope, long batchId) {
        AssetDepreciationBatchRow row = findBatchRow(scope, batchId);
        if (row == null) return null;
        return assemble(scope, List.of(row)).get(0);
    }

    default AssetDepreciationBatchRow findBatchRow(AssetBusinessScope scope, long batchId) {
        requireScope(scope);
        if (batchId <= 0) throw invalidBatchStorage();
        scope.beforeSql();
        try { return selectRawBatch(scope, batchId); }
        finally { scope.afterSql(); }
    }

    default AssetDepreciationBatchRow findActiveBatchRow(AssetBusinessScope scope, int year, int month) {
        requireScope(scope);
        scope.beforeSql();
        List<AssetDepreciationBatchRow> rows;
        try { rows = selectRawActiveBatches(scope, year, month); }
        finally { scope.afterSql(); }
        if (rows == null || rows.size() > 1) throw invalidBatchStorage();
        return rows.isEmpty() ? null : rows.get(0);
    }

    default void insertBatch(AssetBusinessScope scope, AssetDepreciationBatch batch,
        List<String> calculationSnapshots) {
        requireScope(scope);
        if (batch == null || batch.details() == null || calculationSnapshots == null
            || !scope.getTenantCode().equals(batch.tenantCode())
            || batch.details().size() != calculationSnapshots.size()) throw invalidBatchStorage();
        AssetDepreciationBatchRow batchRow = AssetDepreciationBatchRow.from(batch);
        List<AssetDepreciationRecordRow> records = new ArrayList<>(batch.details().size());
        for (int i = 0; i < batch.details().size(); i++) {
            records.add(AssetDepreciationRecordRow.from(batch.batchId(), i + 1,
                batch.details().get(i), calculationSnapshots.get(i)));
        }
        scope.beforeSql();
        int affected;
        try { affected = insertRawBatch(scope, batchRow); }
        finally { scope.afterSql(); }
        if (affected != 1) throw invalidBatchStorage();
        for (AssetDepreciationRecordRow record : records) {
            scope.beforeSql();
            try { affected = insertRawRecord(scope, record); }
            finally { scope.afterSql(); }
            if (affected != 1) throw invalidBatchStorage();
        }
    }

    default void updateBatchStatus(AssetBusinessScope scope, AssetDepreciationBatch batch,
        String expectedStatus, String nextStatus) {
        requireScope(scope);
        if (batch == null || !scope.getTenantCode().equals(batch.tenantCode())) throw invalidBatchStorage();
        AssetStateRowValues.text(nextStatus, "批次状态", false);
        if (nextStatus.codePointCount(0, nextStatus.length()) > 24) throw invalidBatchStorage();
        scope.beforeSql();
        int affected;
        try {
            affected = updateRawBatchStatus(scope, batch.batchId(), batch.year(), batch.month(),
                expectedStatus, nextStatus);
        } finally { scope.afterSql(); }
        if (affected != 1) throw invalidBatchStorage();
    }

    default void updateAccumulatedDepreciation(AssetBusinessScope scope, long assetId,
        BigDecimal expectedAccumulated, BigDecimal nextAccumulated, boolean fullyDepreciated,
        java.time.LocalDateTime updatedAt) {
        requireScope(scope);
        if (assetId <= 0 || nextAccumulated == null || updatedAt == null) throw invalidBatchStorage();
        scope.beforeSql();
        int affected;
        try {
            affected = updateRawAccumulatedDepreciation(scope, assetId, expectedAccumulated, nextAccumulated,
                fullyDepreciated, AssetStateRowValues.encodeTime(updatedAt));
        } finally { scope.afterSql(); }
        if (affected != 1) throw invalidBatchStorage();

        scope.beforeSql();
        DepreciationState written;
        try { written = selectRawDepreciationState(scope, assetId); }
        finally { scope.afterSql(); }
        if (written == null || written.accumulatedDepreciation() == null
            || written.accumulatedDepreciation().compareTo(nextAccumulated) != 0
            || !Integer.valueOf(fullyDepreciated ? 1 : 0).equals(written.fullyDepreciated())) {
            throw invalidBatchStorage();
        }
    }

    private List<AssetDepreciationBatch> assemble(AssetBusinessScope scope,
        List<AssetDepreciationBatchRow> rows) {
        if (rows == null || rows.stream().anyMatch(row -> row == null)) throw invalidBatchStorage();
        List<Long> ids = rows.stream().map(AssetDepreciationBatchRow::id).toList();
        if (ids.stream().distinct().count() != ids.size()) throw invalidBatchStorage();
        List<AssetDepreciationRecordRow> records = List.of();
        if (!ids.isEmpty()) {
            scope.beforeSql();
            try { records = selectRawRecords(scope, ids); }
            finally { scope.afterSql(); }
        }
        if (records == null) throw invalidBatchStorage();
        var idSet = new HashSet<>(ids);
        Map<Long, List<AssetDepreciationRecordRow>> byBatch = new HashMap<>();
        for (AssetDepreciationRecordRow record : records) {
            if (record == null || !idSet.contains(record.batchId())) throw invalidBatchStorage();
            byBatch.computeIfAbsent(record.batchId(), ignored -> new ArrayList<>()).add(record);
        }
        List<AssetDepreciationBatch> batches = new ArrayList<>(rows.size());
        for (AssetDepreciationBatchRow row : rows) {
            List<AssetDepreciationRecordRow> detailRows = byBatch.getOrDefault(row.id(), List.of());
            List<AssetDepreciationBatchDetail> details = new ArrayList<>(detailRows.size());
            for (int i = 0; i < detailRows.size(); i++) {
                AssetDepreciationRecordRow detail = detailRows.get(i);
                if (detail.lineNo() != i + 1) throw invalidBatchStorage();
                details.add(detail.toDetail());
            }
            batches.add(row.toBatch(scope.getTenantCode(), details));
        }
        return List.copyOf(batches);
    }

    private static void requireScope(AssetBusinessScope scope) {
        if (scope == null) throw invalidBatchStorage();
    }

    private static TenantLifecycleFenceException invalidBatchStorage() {
        return new TenantLifecycleFenceException("折旧批次或明细企业作用域及固定表数据无效");
    }
}
