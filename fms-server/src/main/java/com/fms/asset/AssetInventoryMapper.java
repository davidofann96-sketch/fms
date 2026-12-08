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
import org.apache.ibatis.annotations.Update;

@Mapper
public interface AssetInventoryMapper {
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_inventory'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_inventory'))"/>
        SELECT id, inventory_no AS inventoryNo, inventory_name AS inventoryName,
            inventory_date AS inventoryDate, scope_category_code AS scopeCategoryCode,
            scope_department_code AS scopeDepartmentCode, status, created_at AS createdAt, updated_at AS updatedAt
        FROM `${table}` ORDER BY id
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "assetInventoryColumns")
    @ConstructorArgs({
        @Arg(column = "id", javaType = Long.class),
        @Arg(column = "inventoryNo", javaType = byte[].class),
        @Arg(column = "inventoryName", javaType = String.class),
        @Arg(column = "inventoryDate", javaType = java.time.LocalDate.class),
        @Arg(column = "scopeCategoryCode", javaType = byte[].class),
        @Arg(column = "scopeDepartmentCode", javaType = byte[].class),
        @Arg(column = "status", javaType = String.class),
        @Arg(column = "createdAt", javaType = String.class),
        @Arg(column = "updatedAt", javaType = String.class)
    })
    List<AssetInventoryPersistenceRow> selectInventories(@Param("scope") AssetBusinessScope scope);

    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_inventory'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_inventory'))"/>
        SELECT id, inventory_no AS inventoryNo, inventory_name AS inventoryName,
            inventory_date AS inventoryDate, scope_category_code AS scopeCategoryCode,
            scope_department_code AS scopeDepartmentCode, status, created_at AS createdAt, updated_at AS updatedAt
        FROM `${table}` WHERE id=#{id,jdbcType=BIGINT}
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("assetInventoryColumns")
    AssetInventoryPersistenceRow selectInventory(@Param("scope") AssetBusinessScope scope, @Param("id") long id);

    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_inventory_item'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_inventory_item'))"/>
        SELECT id, inventory_id AS inventoryId, asset_id AS assetId, asset_code AS assetCode,
            asset_name AS assetName, category_code AS categoryCode, book_department_code AS bookDepartmentCode,
            book_location AS bookLocation, actual_status AS actualStatus,
            actual_department_code AS actualDepartmentCode, actual_location AS actualLocation, remark,
            book_quantity AS bookQuantity, actual_quantity AS actualQuantity,
            difference_quantity AS differenceQuantity, book_amount AS bookAmount,
            difference_amount AS differenceAmount, difference_reason AS differenceReason,
            voucher_id AS voucherId, voucher_internal_no AS voucherInternalNo
        FROM `${table}` ORDER BY id
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "assetInventoryItemColumns")
    @ConstructorArgs({
        @Arg(column = "id", javaType = Long.class),
        @Arg(column = "inventoryId", javaType = Long.class),
        @Arg(column = "assetId", javaType = Long.class),
        @Arg(column = "assetCode", javaType = byte[].class),
        @Arg(column = "assetName", javaType = String.class),
        @Arg(column = "categoryCode", javaType = byte[].class),
        @Arg(column = "bookDepartmentCode", javaType = byte[].class),
        @Arg(column = "bookLocation", javaType = String.class),
        @Arg(column = "actualStatus", javaType = String.class),
        @Arg(column = "actualDepartmentCode", javaType = byte[].class),
        @Arg(column = "actualLocation", javaType = String.class),
        @Arg(column = "remark", javaType = String.class),
        @Arg(column = "bookQuantity", javaType = java.math.BigDecimal.class),
        @Arg(column = "actualQuantity", javaType = java.math.BigDecimal.class),
        @Arg(column = "differenceQuantity", javaType = java.math.BigDecimal.class),
        @Arg(column = "bookAmount", javaType = java.math.BigDecimal.class),
        @Arg(column = "differenceAmount", javaType = java.math.BigDecimal.class),
        @Arg(column = "differenceReason", javaType = String.class),
        @Arg(column = "voucherId", javaType = Long.class),
        @Arg(column = "voucherInternalNo", javaType = String.class)
    })
    List<AssetInventoryItemPersistenceRow> selectAllItems(@Param("scope") AssetBusinessScope scope);

    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_inventory_item'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_inventory_item'))"/>
        SELECT id, inventory_id AS inventoryId, asset_id AS assetId, asset_code AS assetCode,
            asset_name AS assetName, category_code AS categoryCode, book_department_code AS bookDepartmentCode,
            book_location AS bookLocation, actual_status AS actualStatus,
            actual_department_code AS actualDepartmentCode, actual_location AS actualLocation, remark,
            book_quantity AS bookQuantity, actual_quantity AS actualQuantity,
            difference_quantity AS differenceQuantity, book_amount AS bookAmount,
            difference_amount AS differenceAmount, difference_reason AS differenceReason,
            voucher_id AS voucherId, voucher_internal_no AS voucherInternalNo
        FROM `${table}` WHERE inventory_id=#{inventoryId,jdbcType=BIGINT} ORDER BY id
        </script>
        """)
    @ResultMap("assetInventoryItemColumns")
    List<AssetInventoryItemPersistenceRow> selectItems(@Param("scope") AssetBusinessScope scope,
        @Param("inventoryId") long inventoryId);

    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_inventory_item'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_inventory_item'))"/>
        SELECT id, inventory_id AS inventoryId, asset_id AS assetId, asset_code AS assetCode,
            asset_name AS assetName, category_code AS categoryCode, book_department_code AS bookDepartmentCode,
            book_location AS bookLocation, actual_status AS actualStatus,
            actual_department_code AS actualDepartmentCode, actual_location AS actualLocation, remark,
            book_quantity AS bookQuantity, actual_quantity AS actualQuantity,
            difference_quantity AS differenceQuantity, book_amount AS bookAmount,
            difference_amount AS differenceAmount, difference_reason AS differenceReason,
            voucher_id AS voucherId, voucher_internal_no AS voucherInternalNo
        FROM `${table}` WHERE id=#{id,jdbcType=BIGINT}
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("assetInventoryItemColumns")
    AssetInventoryItemPersistenceRow selectItem(@Param("scope") AssetBusinessScope scope, @Param("id") long id);

    @Options(useGeneratedKeys = true, keyProperty = "key.value", keyColumn = "id")
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('asset_inventory'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('asset_inventory'))"/>
        INSERT INTO `${table}` (inventory_no, inventory_name, inventory_date, scope_category_code,
            scope_department_code, status, created_at, updated_at)
        VALUES (#{row.inventoryNo,jdbcType=VARBINARY},
            #{row.inventoryName,jdbcType=LONGVARCHAR}, #{row.inventoryDate,jdbcType=DATE},
            #{row.scopeCategoryCode,jdbcType=VARBINARY}, #{row.scopeDepartmentCode,jdbcType=VARBINARY},
            #{row.status,jdbcType=VARCHAR}, #{row.createdAt,jdbcType=VARCHAR}, #{row.updatedAt,jdbcType=VARCHAR})
        </script>
        """)
    int insertInventory(@Param("scope") AssetBusinessScope scope, @Param("row") AssetInventoryPersistenceRow row,
        @Param("key") GeneratedAssetId key);

    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('asset_inventory'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('asset_inventory'))"/>
        UPDATE `${table}` SET inventory_no=#{row.inventoryNo,jdbcType=VARBINARY}
        WHERE id=#{row.id,jdbcType=BIGINT} AND inventory_no IS NULL
        </script>
        """)
    int issueInventoryNumber(@Param("scope") AssetBusinessScope scope, @Param("row") AssetInventoryPersistenceRow row);

    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('asset_inventory'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('asset_inventory'))"/>
        UPDATE `${table}` SET inventory_no=#{row.inventoryNo,jdbcType=VARBINARY},
            inventory_name=#{row.inventoryName,jdbcType=LONGVARCHAR}, inventory_date=#{row.inventoryDate,jdbcType=DATE},
            scope_category_code=#{row.scopeCategoryCode,jdbcType=VARBINARY},
            scope_department_code=#{row.scopeDepartmentCode,jdbcType=VARBINARY}, status=#{row.status,jdbcType=VARCHAR},
            created_at=#{row.createdAt,jdbcType=VARCHAR}, updated_at=#{row.updatedAt,jdbcType=VARCHAR}
        WHERE id=#{row.id,jdbcType=BIGINT}
        </script>
        """)
    int updateInventory(@Param("scope") AssetBusinessScope scope, @Param("row") AssetInventoryPersistenceRow row);

    @Options(useGeneratedKeys = true, keyProperty = "key.value", keyColumn = "id")
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('asset_inventory_item'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('asset_inventory_item'))"/>
        INSERT INTO `${table}` (inventory_id, asset_id, asset_code, asset_name, category_code,
            book_department_code, book_location, actual_status, actual_department_code, actual_location,
            remark, book_quantity, actual_quantity, difference_quantity, book_amount, difference_amount,
            difference_reason, voucher_id, voucher_internal_no)
        VALUES (#{row.inventoryId,jdbcType=BIGINT}, #{row.assetId,jdbcType=BIGINT},
            #{row.assetCode,jdbcType=VARBINARY}, #{row.assetName,jdbcType=LONGVARCHAR},
            #{row.categoryCode,jdbcType=VARBINARY}, #{row.bookDepartmentCode,jdbcType=VARBINARY},
            #{row.bookLocation,jdbcType=LONGVARCHAR}, #{row.actualStatus,jdbcType=VARCHAR},
            #{row.actualDepartmentCode,jdbcType=VARBINARY}, #{row.actualLocation,jdbcType=LONGVARCHAR},
            #{row.remark,jdbcType=LONGVARCHAR}, #{row.bookQuantity,jdbcType=DECIMAL},
            #{row.actualQuantity,jdbcType=DECIMAL}, #{row.differenceQuantity,jdbcType=DECIMAL},
            #{row.bookAmount,jdbcType=DECIMAL}, #{row.differenceAmount,jdbcType=DECIMAL},
            #{row.differenceReason,jdbcType=LONGVARCHAR}, #{row.voucherId,jdbcType=BIGINT},
            #{row.voucherInternalNo,jdbcType=LONGVARCHAR})
        </script>
        """)
    int insertItem(@Param("scope") AssetBusinessScope scope, @Param("row") AssetInventoryItemPersistenceRow row,
        @Param("key") GeneratedAssetId key);

    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('asset_inventory_item'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('asset_inventory_item'))"/>
        UPDATE `${table}` SET asset_code=#{row.assetCode,jdbcType=VARBINARY}
        WHERE id=#{row.id,jdbcType=BIGINT} AND inventory_id=#{row.inventoryId,jdbcType=BIGINT}
          AND asset_id=0 AND BINARY actual_status=BINARY 'SURPLUS' AND asset_code IS NULL
        </script>
        """)
    int issueSurplusAssetCode(@Param("scope") AssetBusinessScope scope, @Param("row") AssetInventoryItemPersistenceRow row);

    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('asset_inventory_item'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('asset_inventory_item'))"/>
        UPDATE `${table}` SET asset_id=#{row.assetId,jdbcType=BIGINT},
            asset_code=#{row.assetCode,jdbcType=VARBINARY}, asset_name=#{row.assetName,jdbcType=LONGVARCHAR},
            category_code=#{row.categoryCode,jdbcType=VARBINARY}, book_department_code=#{row.bookDepartmentCode,jdbcType=VARBINARY},
            book_location=#{row.bookLocation,jdbcType=LONGVARCHAR}, actual_status=#{row.actualStatus,jdbcType=VARCHAR},
            actual_department_code=#{row.actualDepartmentCode,jdbcType=VARBINARY},
            actual_location=#{row.actualLocation,jdbcType=LONGVARCHAR}, remark=#{row.remark,jdbcType=LONGVARCHAR},
            book_quantity=#{row.bookQuantity,jdbcType=DECIMAL}, actual_quantity=#{row.actualQuantity,jdbcType=DECIMAL},
            difference_quantity=#{row.differenceQuantity,jdbcType=DECIMAL}, book_amount=#{row.bookAmount,jdbcType=DECIMAL},
            difference_amount=#{row.differenceAmount,jdbcType=DECIMAL}, difference_reason=#{row.differenceReason,jdbcType=LONGVARCHAR},
            voucher_id=#{row.voucherId,jdbcType=BIGINT}, voucher_internal_no=#{row.voucherInternalNo,jdbcType=LONGVARCHAR}
        WHERE id=#{row.id,jdbcType=BIGINT} AND inventory_id=#{row.inventoryId,jdbcType=BIGINT}
        </script>
        """)
    int updateItem(@Param("scope") AssetBusinessScope scope, @Param("row") AssetInventoryItemPersistenceRow row);
}
