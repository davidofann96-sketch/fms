package com.fms.asset;

import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import java.math.BigDecimal;
import java.util.List;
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
public interface AssetWorkloadMapper {
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_workload'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_workload'))"/>
        SELECT asset_id AS assetId, accounting_year AS accountingYear, accounting_month AS accountingMonth,
            workload, updated_at AS updatedAt FROM `${table}` ORDER BY asset_id, accounting_year, accounting_month
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "assetWorkloadColumns")
    @ConstructorArgs({
        @Arg(column = "assetId", javaType = Long.class),
        @Arg(column = "accountingYear", javaType = Integer.class),
        @Arg(column = "accountingMonth", javaType = Integer.class),
        @Arg(column = "workload", javaType = BigDecimal.class),
        @Arg(column = "updatedAt", javaType = String.class)
    })
    List<AssetWorkloadPersistenceRow> selectAll(@Param("scope") AssetBusinessScope scope);

    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_workload'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_workload'))"/>
        SELECT asset_id AS assetId, accounting_year AS accountingYear, accounting_month AS accountingMonth,
            workload, updated_at AS updatedAt FROM `${table}`
        WHERE accounting_year=#{year,jdbcType=INTEGER} AND accounting_month=#{month,jdbcType=INTEGER}
        ORDER BY asset_id
        </script>
        """)
    @ResultMap("assetWorkloadColumns")
    List<AssetWorkloadPersistenceRow> selectByPeriod(@Param("scope") AssetBusinessScope scope,
        @Param("year") int year, @Param("month") int month);

    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_workload'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_workload'))"/>
        SELECT asset_id AS assetId, accounting_year AS accountingYear, accounting_month AS accountingMonth,
            workload, updated_at AS updatedAt FROM `${table}`
        WHERE asset_id=#{assetId,jdbcType=BIGINT} AND accounting_year=#{year,jdbcType=INTEGER}
            AND accounting_month=#{month,jdbcType=INTEGER}
        </script>
        """)
    @ResultMap("assetWorkloadColumns")
    AssetWorkloadPersistenceRow selectOne(@Param("scope") AssetBusinessScope scope, @Param("assetId") long assetId,
        @Param("year") int year, @Param("month") int month);

    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_workload'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_workload'))"/>
        SELECT COALESCE(SUM(workload), 0) FROM `${table}`
        WHERE asset_id=#{assetId,jdbcType=BIGINT}
            AND NOT (accounting_year=#{year,jdbcType=INTEGER} AND accounting_month=#{month,jdbcType=INTEGER})
        </script>
        """)
    BigDecimal sumExcept(@Param("scope") AssetBusinessScope scope, @Param("assetId") long assetId,
        @Param("year") int year, @Param("month") int month);

    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('asset_workload'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('asset_workload'))"/>
        INSERT INTO `${table}` (asset_id, accounting_year, accounting_month, workload, updated_at)
        VALUES (#{row.assetId,jdbcType=BIGINT}, #{row.accountingYear,jdbcType=INTEGER},
            #{row.accountingMonth,jdbcType=INTEGER}, #{row.workload,jdbcType=DECIMAL}, #{row.updatedAt,jdbcType=VARCHAR})
        </script>
        """)
    int insert(@Param("scope") AssetBusinessScope scope, @Param("row") AssetWorkloadPersistenceRow row);

    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('asset_workload'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('asset_workload'))"/>
        UPDATE `${table}` SET workload=#{row.workload,jdbcType=DECIMAL}, updated_at=#{row.updatedAt,jdbcType=VARCHAR}
        WHERE asset_id=#{row.assetId,jdbcType=BIGINT} AND accounting_year=#{row.accountingYear,jdbcType=INTEGER}
            AND accounting_month=#{row.accountingMonth,jdbcType=INTEGER}
        </script>
        """)
    int update(@Param("scope") AssetBusinessScope scope, @Param("row") AssetWorkloadPersistenceRow row);
}
