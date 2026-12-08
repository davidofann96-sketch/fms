package com.fms.asset;

import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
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

@Mapper
public interface AssetDisposalMapper {
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_disposal'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_disposal'))"/>
        SELECT COALESCE(MAX(id), 0) + 1 FROM `${table}`
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Long nextId(@Param("scope") AssetBusinessScope scope);

    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_disposal'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_disposal'))"/>
        SELECT id, asset_id AS assetId, asset_code AS assetCode, asset_name AS assetName,
            disposal_no AS disposalNo, disposal_date AS disposalDate, disposal_method AS disposalMethod,
            disposal_reason AS disposalReason, original_value AS originalValue,
            accumulated_depreciation AS accumulatedDepreciation, net_value AS netValue,
            disposal_income AS disposalIncome, disposal_expense AS disposalExpense,
            gain_or_loss AS gainOrLoss, voucher_id AS voucherId, voucher_internal_no AS voucherInternalNo,
            status, created_at AS createdAt FROM `${table}` ORDER BY id
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "assetDisposalColumns")
    @ConstructorArgs({
        @Arg(column = "id", javaType = Long.class),
        @Arg(column = "assetId", javaType = Long.class),
        @Arg(column = "assetCode", javaType = byte[].class),
        @Arg(column = "assetName", javaType = String.class),
        @Arg(column = "disposalNo", javaType = byte[].class),
        @Arg(column = "disposalDate", javaType = java.time.LocalDate.class),
        @Arg(column = "disposalMethod", javaType = String.class),
        @Arg(column = "disposalReason", javaType = String.class),
        @Arg(column = "originalValue", javaType = java.math.BigDecimal.class),
        @Arg(column = "accumulatedDepreciation", javaType = java.math.BigDecimal.class),
        @Arg(column = "netValue", javaType = java.math.BigDecimal.class),
        @Arg(column = "disposalIncome", javaType = java.math.BigDecimal.class),
        @Arg(column = "disposalExpense", javaType = java.math.BigDecimal.class),
        @Arg(column = "gainOrLoss", javaType = java.math.BigDecimal.class),
        @Arg(column = "voucherId", javaType = Long.class),
        @Arg(column = "voucherInternalNo", javaType = String.class),
        @Arg(column = "status", javaType = String.class),
        @Arg(column = "createdAt", javaType = String.class)
    })
    List<AssetDisposalPersistenceRow> selectAll(@Param("scope") AssetBusinessScope scope);

    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_disposal'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_disposal'))"/>
        SELECT id, asset_id AS assetId, asset_code AS assetCode, asset_name AS assetName,
            disposal_no AS disposalNo, disposal_date AS disposalDate, disposal_method AS disposalMethod,
            disposal_reason AS disposalReason, original_value AS originalValue,
            accumulated_depreciation AS accumulatedDepreciation, net_value AS netValue,
            disposal_income AS disposalIncome, disposal_expense AS disposalExpense,
            gain_or_loss AS gainOrLoss, voucher_id AS voucherId, voucher_internal_no AS voucherInternalNo,
            status, created_at AS createdAt FROM `${table}` WHERE id=#{id,jdbcType=BIGINT}
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("assetDisposalColumns")
    AssetDisposalPersistenceRow selectById(@Param("scope") AssetBusinessScope scope, @Param("id") long id);

    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_disposal'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_disposal'))"/>
        SELECT id, asset_id AS assetId, asset_code AS assetCode, asset_name AS assetName,
            disposal_no AS disposalNo, disposal_date AS disposalDate, disposal_method AS disposalMethod,
            disposal_reason AS disposalReason, original_value AS originalValue,
            accumulated_depreciation AS accumulatedDepreciation, net_value AS netValue,
            disposal_income AS disposalIncome, disposal_expense AS disposalExpense,
            gain_or_loss AS gainOrLoss, voucher_id AS voucherId, voucher_internal_no AS voucherInternalNo,
            status, created_at AS createdAt FROM `${table}` WHERE asset_id=#{assetId,jdbcType=BIGINT}
        </script>
        """)
    @ResultMap("assetDisposalColumns")
    AssetDisposalPersistenceRow selectByAssetId(@Param("scope") AssetBusinessScope scope,
        @Param("assetId") long assetId);

    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('asset_disposal'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('asset_disposal'))"/>
        INSERT INTO `${table}` (id, asset_id, asset_code, asset_name, disposal_no, disposal_date,
            disposal_method, disposal_reason, original_value, accumulated_depreciation, net_value,
            disposal_income, disposal_expense, gain_or_loss, voucher_id, voucher_internal_no, status, created_at)
        VALUES (#{row.id,jdbcType=BIGINT}, #{row.assetId,jdbcType=BIGINT}, #{row.assetCode,jdbcType=VARBINARY},
            #{row.assetName,jdbcType=LONGVARCHAR}, #{row.disposalNo,jdbcType=VARBINARY},
            #{row.disposalDate,jdbcType=DATE}, #{row.disposalMethod,jdbcType=LONGVARCHAR},
            #{row.disposalReason,jdbcType=LONGVARCHAR}, #{row.originalValue,jdbcType=DECIMAL},
            #{row.accumulatedDepreciation,jdbcType=DECIMAL}, #{row.netValue,jdbcType=DECIMAL},
            #{row.disposalIncome,jdbcType=DECIMAL}, #{row.disposalExpense,jdbcType=DECIMAL},
            #{row.gainOrLoss,jdbcType=DECIMAL}, #{row.voucherId,jdbcType=BIGINT},
            #{row.voucherInternalNo,jdbcType=LONGVARCHAR}, #{row.status,jdbcType=VARCHAR},
            #{row.createdAt,jdbcType=VARCHAR})
        </script>
        """)
    int insert(@Param("scope") AssetBusinessScope scope, @Param("row") AssetDisposalPersistenceRow row);
}
