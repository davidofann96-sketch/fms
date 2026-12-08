package com.fms.asset;

import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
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

/** 只访问已授权企业固定资产表；动态表名只能来自已认领的企业路由。 */
@Mapper
public interface FixedAssetMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset'))"/>
        SELECT id, asset_code AS assetCode, asset_name AS assetName, category_code AS categoryCode,
            specification, manufacturer, factory_number AS factoryNumber, purchase_date AS purchaseDate,
            capitalization_date AS capitalizationDate, original_value AS originalValue, tax_amount AS taxAmount,
            freight_amount AS freightAmount, installation_amount AS installationAmount,
            capitalization_value AS capitalizationValue, residual_rate AS residualRate,
            residual_value AS residualValue, accumulated_depreciation AS accumulatedDepreciation,
            depreciation_method AS depreciationMethod, default_useful_years AS defaultUsefulYears,
            total_workload AS totalWorkload, auto_depreciation_enabled AS autoDepreciationEnabled,
            custodian_user_id AS custodianUserId, location, status, posting_status AS postingStatus,
            fully_depreciated AS fullyDepreciated, dimensions_is_null AS dimensionsIsNull, remark,
            created_at AS createdAt, updated_at AS updatedAt, cost_basis_json AS costBasisJson
        FROM `${table}`
        <if test="scope.assetOwnerId != null">WHERE creator_user_id = #{scope.assetOwnerId,jdbcType=BIGINT}</if>
        ORDER BY id
        </script>
        """)
    @Results(id = "fixedAssetColumns")
    @ConstructorArgs({
        @Arg(column = "id", javaType = Long.class),
        @Arg(column = "assetCode", javaType = byte[].class),
        @Arg(column = "assetName", javaType = String.class),
        @Arg(column = "categoryCode", javaType = byte[].class),
        @Arg(column = "specification", javaType = String.class),
        @Arg(column = "manufacturer", javaType = String.class),
        @Arg(column = "factoryNumber", javaType = String.class),
        @Arg(column = "purchaseDate", javaType = java.time.LocalDate.class),
        @Arg(column = "capitalizationDate", javaType = java.time.LocalDate.class),
        @Arg(column = "originalValue", javaType = java.math.BigDecimal.class),
        @Arg(column = "taxAmount", javaType = java.math.BigDecimal.class),
        @Arg(column = "freightAmount", javaType = java.math.BigDecimal.class),
        @Arg(column = "installationAmount", javaType = java.math.BigDecimal.class),
        @Arg(column = "capitalizationValue", javaType = java.math.BigDecimal.class),
        @Arg(column = "residualRate", javaType = java.math.BigDecimal.class),
        @Arg(column = "residualValue", javaType = java.math.BigDecimal.class),
        @Arg(column = "accumulatedDepreciation", javaType = java.math.BigDecimal.class),
        @Arg(column = "depreciationMethod", javaType = String.class),
        @Arg(column = "defaultUsefulYears", javaType = Integer.class),
        @Arg(column = "totalWorkload", javaType = java.math.BigDecimal.class),
        @Arg(column = "autoDepreciationEnabled", javaType = Integer.class),
        @Arg(column = "custodianUserId", javaType = Long.class),
        @Arg(column = "location", javaType = String.class),
        @Arg(column = "status", javaType = String.class),
        @Arg(column = "postingStatus", javaType = String.class),
        @Arg(column = "fullyDepreciated", javaType = Integer.class),
        @Arg(column = "dimensionsIsNull", javaType = Integer.class),
        @Arg(column = "remark", javaType = String.class),
        @Arg(column = "createdAt", javaType = String.class),
        @Arg(column = "updatedAt", javaType = String.class),
        @Arg(column = "costBasisJson", javaType = String.class)
    })
    List<FixedAssetPersistenceRow> selectAll(@Param("scope") AssetBusinessScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset'))"/>
        SELECT id FROM `${table}`
        WHERE BINARY asset_name = BINARY #{assetName}
        LIMIT 1
        </script>
        """)
    Long selectIdByExactName(@Param("scope") AssetBusinessScope scope, @Param("assetName") String assetName);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset'))"/>
        SELECT COUNT(*) FROM `${table}`
        WHERE status = 'IN_USE' AND fully_depreciated = 1
        </script>
        """)
    long countFullyDepreciatedInUse(@Param("scope") AssetBusinessScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset'))"/>
        SELECT id, asset_code AS assetCode, asset_name AS assetName, category_code AS categoryCode,
            specification, manufacturer, factory_number AS factoryNumber, purchase_date AS purchaseDate,
            capitalization_date AS capitalizationDate, original_value AS originalValue, tax_amount AS taxAmount,
            freight_amount AS freightAmount, installation_amount AS installationAmount,
            capitalization_value AS capitalizationValue, residual_rate AS residualRate,
            residual_value AS residualValue, accumulated_depreciation AS accumulatedDepreciation,
            depreciation_method AS depreciationMethod, default_useful_years AS defaultUsefulYears,
            total_workload AS totalWorkload, auto_depreciation_enabled AS autoDepreciationEnabled,
            custodian_user_id AS custodianUserId, location, status, posting_status AS postingStatus,
            fully_depreciated AS fullyDepreciated, dimensions_is_null AS dimensionsIsNull, remark,
            created_at AS createdAt, updated_at AS updatedAt, cost_basis_json AS costBasisJson
        FROM `${table}` WHERE id = #{id,jdbcType=BIGINT}
        <if test="scope.assetOwnerId != null">AND creator_user_id = #{scope.assetOwnerId,jdbcType=BIGINT}</if>
        </script>
        """)
    @ResultMap("fixedAssetColumns")
    FixedAssetPersistenceRow selectById(@Param("scope") AssetBusinessScope scope, @Param("id") long id);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset'))"/>
        SELECT id, asset_code AS assetCode, asset_name AS assetName, category_code AS categoryCode,
            specification, manufacturer, factory_number AS factoryNumber, purchase_date AS purchaseDate,
            capitalization_date AS capitalizationDate, original_value AS originalValue, tax_amount AS taxAmount,
            freight_amount AS freightAmount, installation_amount AS installationAmount,
            capitalization_value AS capitalizationValue, residual_rate AS residualRate,
            residual_value AS residualValue, accumulated_depreciation AS accumulatedDepreciation,
            depreciation_method AS depreciationMethod, default_useful_years AS defaultUsefulYears,
            total_workload AS totalWorkload, auto_depreciation_enabled AS autoDepreciationEnabled,
            custodian_user_id AS custodianUserId, location, status, posting_status AS postingStatus,
            fully_depreciated AS fullyDepreciated, dimensions_is_null AS dimensionsIsNull, remark,
            created_at AS createdAt, updated_at AS updatedAt, cost_basis_json AS costBasisJson
        FROM `${table}` WHERE asset_code = #{assetCode,jdbcType=VARBINARY}
        <if test="scope.assetOwnerId != null">AND creator_user_id = #{scope.assetOwnerId,jdbcType=BIGINT}</if>
        </script>
        """)
    @ResultMap("fixedAssetColumns")
    FixedAssetPersistenceRow selectByCode(@Param("scope") AssetBusinessScope scope, @Param("assetCode") byte[] assetCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="assetAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset')"/>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, assetAccess, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset_dimension'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset_dimension'))"/>
        SELECT asset_id AS assetId, dimension_code AS dimensionCode, value_code AS valueCode,
            auxiliary_value_id AS auxiliaryValueId, reference_basis_json AS referenceBasisJson
        FROM `${table}`
        <if test="scope.assetOwnerId != null">
          WHERE asset_id IN (SELECT id FROM `${scope.getTable(assetAccess)}` WHERE creator_user_id = #{scope.assetOwnerId,jdbcType=BIGINT})
        </if>
        ORDER BY asset_id, dimension_code
        </script>
        """)
    @Results(id = "fixedAssetDimensionColumns")
    @ConstructorArgs({
        @Arg(column = "assetId", javaType = Long.class),
        @Arg(column = "dimensionCode", javaType = byte[].class),
        @Arg(column = "valueCode", javaType = byte[].class),
        @Arg(column = "auxiliaryValueId", javaType = Long.class),
        @Arg(column = "referenceBasisJson", javaType = String.class)
    })
    List<FixedAssetDimensionPersistenceRow> selectAllDimensions(@Param("scope") AssetBusinessScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset_dimension'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset_dimension'))"/>
        SELECT asset_id AS assetId, dimension_code AS dimensionCode, value_code AS valueCode,
            auxiliary_value_id AS auxiliaryValueId, reference_basis_json AS referenceBasisJson
        FROM `${table}` WHERE asset_id = #{assetId,jdbcType=BIGINT} ORDER BY dimension_code
        </script>
        """)
    @ResultMap("fixedAssetDimensionColumns")
    List<FixedAssetDimensionPersistenceRow> selectDimensions(@Param("scope") AssetBusinessScope scope,
        @Param("assetId") long assetId);

    @Options(useGeneratedKeys = true, keyProperty = "key.value", keyColumn = "id")
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('fixed_asset'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('fixed_asset'))"/>
        INSERT INTO `${table}` (asset_code, asset_name, category_code, specification, manufacturer,
            factory_number, purchase_date, capitalization_date, original_value, tax_amount, freight_amount,
            installation_amount, capitalization_value, residual_rate, residual_value, accumulated_depreciation,
            depreciation_method, default_useful_years, total_workload, auto_depreciation_enabled,
            custodian_user_id, location, status, posting_status, fully_depreciated, dimensions_is_null,
            remark, created_at, updated_at, cost_basis_json, creator_user_id)
        VALUES (#{row.assetCode,jdbcType=VARBINARY}, #{row.assetName,jdbcType=LONGVARCHAR},
            #{row.categoryCode,jdbcType=VARBINARY}, #{row.specification,jdbcType=LONGVARCHAR},
            #{row.manufacturer,jdbcType=LONGVARCHAR}, #{row.factoryNumber,jdbcType=LONGVARCHAR},
            #{row.purchaseDate,jdbcType=DATE}, #{row.capitalizationDate,jdbcType=DATE},
            #{row.originalValue,jdbcType=DECIMAL}, #{row.taxAmount,jdbcType=DECIMAL},
            #{row.freightAmount,jdbcType=DECIMAL}, #{row.installationAmount,jdbcType=DECIMAL},
            #{row.capitalizationValue,jdbcType=DECIMAL}, #{row.residualRate,jdbcType=DECIMAL},
            #{row.residualValue,jdbcType=DECIMAL}, #{row.accumulatedDepreciation,jdbcType=DECIMAL},
            #{row.depreciationMethod,jdbcType=LONGVARCHAR}, #{row.defaultUsefulYears,jdbcType=INTEGER},
            #{row.totalWorkload,jdbcType=DECIMAL}, #{row.autoDepreciationEnabled,jdbcType=TINYINT},
            #{row.custodianUserId,jdbcType=BIGINT}, #{row.location,jdbcType=LONGVARCHAR},
            #{row.status,jdbcType=VARCHAR}, #{row.postingStatus,jdbcType=VARCHAR},
            #{row.fullyDepreciated,jdbcType=TINYINT}, #{row.dimensionsIsNull,jdbcType=TINYINT},
            #{row.remark,jdbcType=LONGVARCHAR}, #{row.createdAt,jdbcType=VARCHAR}, #{row.updatedAt,jdbcType=VARCHAR},
            #{row.costBasisJson,jdbcType=LONGVARCHAR}, #{scope.assetCreationUserId,jdbcType=BIGINT})
        </script>
        """)
    int insert(@Param("scope") AssetBusinessScope scope, @Param("row") FixedAssetPersistenceRow row,
        @Param("key") GeneratedAssetId key);

    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('fixed_asset'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('fixed_asset'))"/>
        UPDATE `${table}` SET asset_code=#{row.assetCode,jdbcType=VARBINARY}, asset_name=#{row.assetName,jdbcType=LONGVARCHAR},
            category_code=#{row.categoryCode,jdbcType=VARBINARY}, specification=#{row.specification,jdbcType=LONGVARCHAR},
            manufacturer=#{row.manufacturer,jdbcType=LONGVARCHAR}, factory_number=#{row.factoryNumber,jdbcType=LONGVARCHAR},
            purchase_date=#{row.purchaseDate,jdbcType=DATE}, capitalization_date=#{row.capitalizationDate,jdbcType=DATE},
            original_value=#{row.originalValue,jdbcType=DECIMAL}, tax_amount=#{row.taxAmount,jdbcType=DECIMAL},
            freight_amount=#{row.freightAmount,jdbcType=DECIMAL}, installation_amount=#{row.installationAmount,jdbcType=DECIMAL},
            capitalization_value=#{row.capitalizationValue,jdbcType=DECIMAL}, residual_rate=#{row.residualRate,jdbcType=DECIMAL},
            residual_value=#{row.residualValue,jdbcType=DECIMAL}, accumulated_depreciation=#{row.accumulatedDepreciation,jdbcType=DECIMAL},
            depreciation_method=#{row.depreciationMethod,jdbcType=LONGVARCHAR}, default_useful_years=#{row.defaultUsefulYears,jdbcType=INTEGER},
            total_workload=#{row.totalWorkload,jdbcType=DECIMAL}, auto_depreciation_enabled=#{row.autoDepreciationEnabled,jdbcType=TINYINT},
            custodian_user_id=#{row.custodianUserId,jdbcType=BIGINT}, location=#{row.location,jdbcType=LONGVARCHAR},
            status=#{row.status,jdbcType=VARCHAR}, posting_status=#{row.postingStatus,jdbcType=VARCHAR},
            fully_depreciated=#{row.fullyDepreciated,jdbcType=TINYINT}, dimensions_is_null=#{row.dimensionsIsNull,jdbcType=TINYINT},
            remark=#{row.remark,jdbcType=LONGVARCHAR}, created_at=#{row.createdAt,jdbcType=VARCHAR},
            updated_at=#{row.updatedAt,jdbcType=VARCHAR}, cost_basis_json=#{row.costBasisJson,jdbcType=LONGVARCHAR}
        WHERE id=#{row.id,jdbcType=BIGINT}
        </script>
        """)
    int update(@Param("scope") AssetBusinessScope scope, @Param("row") FixedAssetPersistenceRow row);

    @Delete("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('fixed_asset'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('fixed_asset'))"/>
        DELETE FROM `${table}` WHERE id=#{id,jdbcType=BIGINT}
        </script>
        """)
    int delete(@Param("scope") AssetBusinessScope scope, @Param("id") long id);

    @Delete("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('fixed_asset_dimension'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('fixed_asset_dimension'))"/>
        DELETE FROM `${table}` WHERE asset_id=#{assetId,jdbcType=BIGINT}
        </script>
        """)
    int deleteDimensions(@Param("scope") AssetBusinessScope scope, @Param("assetId") long assetId);

    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('fixed_asset_dimension'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('fixed_asset_dimension'))"/>
        INSERT INTO `${table}` (asset_id, dimension_code, value_code, auxiliary_value_id, reference_basis_json)
        VALUES (#{row.assetId,jdbcType=BIGINT}, #{row.dimensionCode,jdbcType=VARBINARY}, #{row.valueCode,jdbcType=VARBINARY},
            #{row.auxiliaryValueId,jdbcType=BIGINT}, #{row.referenceBasisJson,jdbcType=LONGVARCHAR})
        </script>
        """)
    int insertDimension(@Param("scope") AssetBusinessScope scope, @Param("row") FixedAssetDimensionPersistenceRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset_dimension_config'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset_dimension_config'))"/>
        SELECT config_id AS configId, CAST(dimension_codes_json AS CHAR) AS dimensionCodesJson
        FROM `${table}` WHERE config_id=1
        </script>
        """)
    @Results(id = "fixedAssetDimensionConfigColumns")
    @ConstructorArgs({
        @Arg(column = "configId", javaType = Integer.class),
        @Arg(column = "dimensionCodesJson", javaType = String.class)
    })
    FixedAssetDimensionConfigRow selectDimensionConfig(@Param("scope") AssetBusinessScope scope);

    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('fixed_asset_dimension_config'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('fixed_asset_dimension_config'))"/>
        INSERT INTO `${table}` (config_id, dimension_codes_json)
        VALUES (#{row.configId,jdbcType=TINYINT}, #{row.dimensionCodesJson,jdbcType=LONGVARCHAR})
        </script>
        """)
    int insertDimensionConfig(@Param("scope") AssetBusinessScope scope, @Param("row") FixedAssetDimensionConfigRow row);

    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('fixed_asset_dimension_config'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('fixed_asset_dimension_config'))"/>
        UPDATE `${table}` SET dimension_codes_json=#{row.dimensionCodesJson,jdbcType=LONGVARCHAR}
        WHERE config_id=#{row.configId,jdbcType=TINYINT}
        </script>
        """)
    int updateDimensionConfig(@Param("scope") AssetBusinessScope scope, @Param("row") FixedAssetDimensionConfigRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('business_voucher_link'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('business_voucher_link'))"/>
        SELECT 1 FROM `${table}`
        WHERE business_type = '固定资产-资产入账'
          AND business_id = #{assetId,jdbcType=BIGINT}
          AND business_action = 'ASSET_POSTING'
        LIMIT 1
        </script>
        """)
    Integer selectRawAssetPostingLink(@Param("scope") AssetBusinessScope scope,
        @Param("assetId") long assetId);

    default boolean hasAssetPostingLink(AssetBusinessScope scope, long assetId) {
        if (scope == null || assetId <= 0) throw new IllegalArgumentException("固定资产业务链接读取作用域或资产ID无效");
        scope.beforeSql();
        Integer found;
        try {
            found = selectRawAssetPostingLink(scope, assetId);
        } finally {
            scope.afterSql();
        }
        return found != null;
    }

    record DeleteReference(String kind, String state, long referenceCount) {}

    default List<DeleteReference> findDeleteReferences(AssetBusinessScope scope, long assetId) {
        scope.beforeSql();
        try {
            AssetBusinessScope.requireForSql(scope, BusinessTableAccess.select("fixed_asset_attachment"),
                BusinessTableAccess.select("asset_workload"), BusinessTableAccess.select("depreciation_record"),
                BusinessTableAccess.select("asset_disposal"), BusinessTableAccess.select("asset_inventory"),
                BusinessTableAccess.select("asset_inventory_item"), BusinessTableAccess.select("business_voucher_link"));
            return queryDeleteReferences(scope, assetId);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "kind", javaType = String.class),
        @Arg(column = "state", javaType = String.class),
        @Arg(column = "reference_count", javaType = long.class)
    })
    @Select("""
        <script>
        <bind name="attachments" value="scope.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset_attachment'))"/>
        <bind name="workloads" value="scope.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_workload'))"/>
        <bind name="depreciation" value="scope.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('depreciation_record'))"/>
        <bind name="disposals" value="scope.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_disposal'))"/>
        <bind name="inventories" value="scope.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_inventory'))"/>
        <bind name="inventoryItems" value="scope.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_inventory_item'))"/>
        <bind name="voucherLinks" value="scope.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('business_voucher_link'))"/>
        SELECT 'ATTACHMENT' AS kind, 'LINKED' AS state, COUNT(*) AS reference_count
        FROM `${attachments}` WHERE asset_id=#{assetId} HAVING COUNT(*) > 0
        UNION ALL
        SELECT 'WORKLOAD', 'RECORDED', COUNT(*)
        FROM `${workloads}` WHERE asset_id=#{assetId} HAVING COUNT(*) > 0
        UNION ALL
        SELECT 'DEPRECIATION', 'RECORDED', COUNT(*)
        FROM `${depreciation}` WHERE asset_id=#{assetId} HAVING COUNT(*) > 0
        UNION ALL
        SELECT 'DISPOSAL', status, COUNT(*)
        FROM `${disposals}` WHERE asset_id=#{assetId} GROUP BY status
        UNION ALL
        SELECT 'INVENTORY', i.status, COUNT(*)
        FROM `${inventoryItems}` item LEFT JOIN `${inventories}` i ON i.id=item.inventory_id
        WHERE item.asset_id=#{assetId} GROUP BY i.status
        UNION ALL
        SELECT 'POSTING', link_status, COUNT(*)
        FROM `${voucherLinks}`
        WHERE business_id=#{assetId} AND business_type='固定资产-资产入账' AND business_action='ASSET_POSTING'
        GROUP BY link_status
        ORDER BY kind, state
        </script>
        """)
    List<DeleteReference> queryDeleteReferences(@Param("scope") AssetBusinessScope scope, @Param("assetId") long assetId);
}
