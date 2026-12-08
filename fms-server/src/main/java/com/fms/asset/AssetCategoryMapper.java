package com.fms.asset;

import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.asset.AssetCategoryRepository.ReferenceCounts;
import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import com.fms.tenant.TenantService.ProvisioningContext;
import com.fms.tenant.TenantLifecycleFenceException;
import java.util.Locale;

/** 只访问可信动作范围内的分类及业务引用。 */
@Mapper
public interface AssetCategoryMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_category'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_category'))"/>
        SELECT id, category_code AS categoryCode, parent_category_code AS parentCode, category_name AS categoryName, level, source_type AS sourceType, original_category_code AS originalCategoryCode, asset_subject_code AS assetSubjectCode, accumulated_depreciation_subject_code AS accumulatedDepreciationSubjectCode, impairment_subject_code AS impairmentSubjectCode, default_method AS defaultMethod, default_useful_years AS defaultUsefulYears, residual_rate AS residualRate, status, created_at AS createdAt, updated_at AS updatedAt
        FROM `${table}` ORDER BY id
        </script>
        """)
    @Results(id = "assetCategoryColumns")
    @ConstructorArgs({
        @Arg(column = "id", javaType = Long.class),
        @Arg(column = "categoryCode", javaType = byte[].class),
        @Arg(column = "parentCode", javaType = byte[].class),
        @Arg(column = "categoryName", javaType = String.class),
        @Arg(column = "level", javaType = Integer.class),
        @Arg(column = "sourceType", javaType = String.class),
        @Arg(column = "originalCategoryCode", javaType = byte[].class),
        @Arg(column = "assetSubjectCode", javaType = byte[].class),
        @Arg(column = "accumulatedDepreciationSubjectCode", javaType = byte[].class),
        @Arg(column = "impairmentSubjectCode", javaType = byte[].class),
        @Arg(column = "defaultMethod", javaType = String.class),
        @Arg(column = "defaultUsefulYears", javaType = Integer.class),
        @Arg(column = "residualRate", javaType = java.math.BigDecimal.class),
        @Arg(column = "status", javaType = Integer.class),
        @Arg(column = "createdAt", javaType = String.class),
        @Arg(column = "updatedAt", javaType = String.class)
    })
    List<AssetCategoryPersistenceRow> selectAll(@Param("scope") AssetBusinessScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_category'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_category'))"/>
        SELECT id, category_code AS categoryCode, parent_category_code AS parentCode, category_name AS categoryName, level, source_type AS sourceType, original_category_code AS originalCategoryCode, asset_subject_code AS assetSubjectCode, accumulated_depreciation_subject_code AS accumulatedDepreciationSubjectCode, impairment_subject_code AS impairmentSubjectCode, default_method AS defaultMethod, default_useful_years AS defaultUsefulYears, residual_rate AS residualRate, status, created_at AS createdAt, updated_at AS updatedAt
        FROM `${table}` WHERE category_code = #{code,jdbcType=VARBINARY}
        </script>
        """)
    @ResultMap("assetCategoryColumns")
    AssetCategoryPersistenceRow selectOne(@Param("scope") AssetBusinessScope scope, @Param("code") byte[] code);

    @Options(useGeneratedKeys = true, keyProperty = "key.value", keyColumn = "id")
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('asset_category'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('asset_category'))"/>
        INSERT INTO `${table}` (category_code, parent_category_code, category_name, level, source_type, original_category_code, asset_subject_code, accumulated_depreciation_subject_code, impairment_subject_code, default_method, default_useful_years, residual_rate, status, created_at, updated_at)
        VALUES (#{row.categoryCode,jdbcType=VARBINARY}, #{row.parentCode,jdbcType=VARBINARY}, #{row.categoryName,jdbcType=LONGVARCHAR}, #{row.level,jdbcType=INTEGER}, #{row.sourceType,jdbcType=VARCHAR}, #{row.originalCategoryCode,jdbcType=VARBINARY}, #{row.assetSubjectCode,jdbcType=VARBINARY}, #{row.accumulatedDepreciationSubjectCode,jdbcType=VARBINARY}, #{row.impairmentSubjectCode,jdbcType=VARBINARY}, #{row.defaultMethod,jdbcType=LONGVARCHAR}, #{row.defaultUsefulYears,jdbcType=INTEGER}, #{row.residualRate,jdbcType=DECIMAL}, #{row.status,jdbcType=INTEGER}, #{row.createdAt,jdbcType=VARCHAR}, #{row.updatedAt,jdbcType=VARCHAR})
        </script>
        """)
    int insert(@Param("scope") AssetBusinessScope scope, @Param("row") AssetCategoryPersistenceRow row,
        @Param("key") GeneratedAssetId key);

    default int update(AssetBusinessScope scope, AssetCategoryPersistenceRow row) {
        return updateByOriginalCode(scope, row, row.categoryCode());
    }

    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('asset_category'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('asset_category'))"/>
        UPDATE `${table}` SET parent_category_code=#{row.parentCode,jdbcType=VARBINARY}, category_name=#{row.categoryName,jdbcType=LONGVARCHAR}, level=#{row.level,jdbcType=INTEGER}, source_type=#{row.sourceType,jdbcType=VARCHAR}, original_category_code=#{row.originalCategoryCode,jdbcType=VARBINARY}, asset_subject_code=#{row.assetSubjectCode,jdbcType=VARBINARY}, accumulated_depreciation_subject_code=#{row.accumulatedDepreciationSubjectCode,jdbcType=VARBINARY}, impairment_subject_code=#{row.impairmentSubjectCode,jdbcType=VARBINARY}, default_method=#{row.defaultMethod,jdbcType=LONGVARCHAR}, default_useful_years=#{row.defaultUsefulYears,jdbcType=INTEGER}, residual_rate=#{row.residualRate,jdbcType=DECIMAL}, status=#{row.status,jdbcType=INTEGER}, created_at=#{row.createdAt,jdbcType=VARCHAR}, updated_at=#{row.updatedAt,jdbcType=VARCHAR}
        , category_code=#{row.categoryCode,jdbcType=VARBINARY}
        WHERE id=#{row.id} AND category_code=#{originalCode,jdbcType=VARBINARY}
        </script>
        """)
    int updateByOriginalCode(@Param("scope") AssetBusinessScope scope, @Param("row") AssetCategoryPersistenceRow row,
        @Param("originalCode") byte[] originalCode);

    @Delete("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('asset_category'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('asset_category'))"/>
        DELETE FROM `${table}` WHERE category_code=#{code,jdbcType=VARBINARY}
        </script>
        """)
    int delete(@Param("scope") AssetBusinessScope scope, @Param("code") byte[] code);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "cards", javaType = long.class),
        @Arg(column = "inventoryScopes", javaType = long.class),
        @Arg(column = "inventoryItems", javaType = long.class)
    })
    @Select("""
        <script>
        <bind name="cardAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset')"/>
        <bind name="inventoryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_inventory')"/>
        <bind name="itemAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_inventory_item')"/>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, cardAccess, inventoryAccess, itemAccess)"/>
        SELECT (SELECT COUNT(*) FROM `${checked.getTable(cardAccess)}` WHERE category_code=#{code,jdbcType=VARBINARY}) AS cards,
            (SELECT COUNT(*) FROM `${checked.getTable(inventoryAccess)}` WHERE scope_category_code=#{code,jdbcType=VARBINARY}) AS inventoryScopes,
            (SELECT COUNT(*) FROM `${checked.getTable(itemAccess)}` WHERE category_code=#{code,jdbcType=VARBINARY}) AS inventoryItems
        </script>
        """)
    ReferenceCounts countReferences(@Param("scope") AssetBusinessScope scope, @Param("code") byte[] code);


    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="table" value="@com.fms.asset.AssetCategoryMapper$ProvisioningSql@table(context)"/>
        SELECT id, category_code AS categoryCode, parent_category_code AS parentCode, category_name AS categoryName, level, source_type AS sourceType, original_category_code AS originalCategoryCode, asset_subject_code AS assetSubjectCode, accumulated_depreciation_subject_code AS accumulatedDepreciationSubjectCode, impairment_subject_code AS impairmentSubjectCode, default_method AS defaultMethod, default_useful_years AS defaultUsefulYears, residual_rate AS residualRate, status, created_at AS createdAt, updated_at AS updatedAt
        FROM `${table}` ORDER BY id
        </script>
        """)
    @ResultMap("assetCategoryColumns")
    List<AssetCategoryPersistenceRow> selectForProvisioning(@Param("context") ProvisioningContext context);

    @Insert("""
        <script>
        <bind name="table" value="@com.fms.asset.AssetCategoryMapper$ProvisioningSql@table(context)"/>
        INSERT INTO `${table}` (category_code, parent_category_code, category_name, level, source_type, original_category_code, asset_subject_code, accumulated_depreciation_subject_code, impairment_subject_code, default_method, default_useful_years, residual_rate, status, created_at, updated_at)
        VALUES (#{row.categoryCode,jdbcType=VARBINARY}, #{row.parentCode,jdbcType=VARBINARY}, #{row.categoryName,jdbcType=LONGVARCHAR}, #{row.level,jdbcType=INTEGER}, #{row.sourceType,jdbcType=VARCHAR}, #{row.originalCategoryCode,jdbcType=VARBINARY}, #{row.assetSubjectCode,jdbcType=VARBINARY}, #{row.accumulatedDepreciationSubjectCode,jdbcType=VARBINARY}, #{row.impairmentSubjectCode,jdbcType=VARBINARY}, #{row.defaultMethod,jdbcType=LONGVARCHAR}, #{row.defaultUsefulYears,jdbcType=INTEGER}, #{row.residualRate,jdbcType=DECIMAL}, #{row.status,jdbcType=INTEGER}, #{row.createdAt,jdbcType=VARCHAR}, #{row.updatedAt,jdbcType=VARCHAR})
        </script>
        """)
    int insertForProvisioning(@Param("context") ProvisioningContext context, @Param("row") AssetCategoryPersistenceRow row);

    /** OGNL的静态访问器需要具体类；原创建能力及固定表名校验不变。 */
    final class ProvisioningSql {
        private ProvisioningSql() { }

        public static String table(ProvisioningContext context) {
            if (context == null) throw new TenantLifecycleFenceException("资产分类初始化缺少企业创建能力");
            String tenantCode = context.tenantCode();
            context.requireTenantCode(tenantCode);
            if (tenantCode == null || !tenantCode.matches("[A-Za-z0-9_]+")
                || tenantCode.length() + "_asset_category".length() > 64) {
                throw new TenantLifecycleFenceException("资产分类初始化企业编码无效");
            }
            return tenantCode.toLowerCase(Locale.ROOT) + "_asset_category";
        }
    }
}

