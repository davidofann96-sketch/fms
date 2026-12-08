package com.fms.asset;

import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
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

@Mapper
public interface AssetAttachmentMapper {
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset_attachment'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset_attachment'))"/>
        SELECT id, asset_id AS assetId, file_name AS fileName, storage_key AS storageKey,
            content_type AS contentType, file_size AS fileSize, created_at AS createdAt
        FROM `${table}` WHERE asset_id=#{assetId,jdbcType=BIGINT} ORDER BY id
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "assetAttachmentColumns")
    @ConstructorArgs({
        @Arg(column = "id", javaType = Long.class),
        @Arg(column = "assetId", javaType = Long.class),
        @Arg(column = "fileName", javaType = String.class),
        @Arg(column = "storageKey", javaType = String.class),
        @Arg(column = "contentType", javaType = String.class),
        @Arg(column = "fileSize", javaType = Long.class),
        @Arg(column = "createdAt", javaType = String.class)
    })
    List<AssetAttachmentPersistenceRow> selectByAsset(@Param("scope") AssetBusinessScope scope,
        @Param("assetId") long assetId);

    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset_attachment'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fixed_asset_attachment'))"/>
        SELECT id, asset_id AS assetId, file_name AS fileName, storage_key AS storageKey,
            content_type AS contentType, file_size AS fileSize, created_at AS createdAt
        FROM `${table}` WHERE id=#{id,jdbcType=BIGINT}
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("assetAttachmentColumns")
    AssetAttachmentPersistenceRow selectById(@Param("scope") AssetBusinessScope scope, @Param("id") long id);

    @Options(useGeneratedKeys = true, keyProperty = "key.value", keyColumn = "id")
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('fixed_asset_attachment'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('fixed_asset_attachment'))"/>
        INSERT INTO `${table}` (asset_id, file_name, storage_key, content_type, file_size, created_at)
        VALUES (#{row.assetId,jdbcType=BIGINT}, #{row.fileName,jdbcType=LONGVARCHAR},
            #{row.storageKey,jdbcType=LONGVARCHAR}, #{row.contentType,jdbcType=LONGVARCHAR},
            #{row.fileSize,jdbcType=BIGINT}, #{row.createdAt,jdbcType=VARCHAR})
        </script>
        """)
    int insert(@Param("scope") AssetBusinessScope scope, @Param("row") AssetAttachmentPersistenceRow row,
        @Param("key") GeneratedAssetId key);

    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('fixed_asset_attachment'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('fixed_asset_attachment'))"/>
        UPDATE `${table}` SET file_name=#{row.fileName,jdbcType=LONGVARCHAR}, storage_key=#{row.storageKey,jdbcType=LONGVARCHAR},
            content_type=#{row.contentType,jdbcType=LONGVARCHAR}, file_size=#{row.fileSize,jdbcType=BIGINT},
            created_at=#{row.createdAt,jdbcType=VARCHAR}
        WHERE id=#{row.id,jdbcType=BIGINT} AND asset_id=#{row.assetId,jdbcType=BIGINT}
        </script>
        """)
    int update(@Param("scope") AssetBusinessScope scope, @Param("row") AssetAttachmentPersistenceRow row);

    @Delete("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('fixed_asset_attachment'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('fixed_asset_attachment'))"/>
        DELETE FROM `${table}` WHERE id=#{id,jdbcType=BIGINT} AND asset_id=#{assetId,jdbcType=BIGINT}
        </script>
        """)
    int delete(@Param("scope") AssetBusinessScope scope, @Param("id") long id, @Param("assetId") long assetId);
}
