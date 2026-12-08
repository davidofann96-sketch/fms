package com.fms.tenant;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import java.time.LocalDateTime;

/** 公共创建预留的固定数据访问；调用者必须先校验当前管理员与创建事务。 */
@Mapper
interface TenantCreationReservationMapper {
    @Select("SELECT DATE_ADD(CURRENT_TIMESTAMP(6), INTERVAL 30 MINUTE)")
    LocalDateTime createExpiryFromDatabaseTime();

    @Insert("""
        INSERT INTO tenant_creation_reservation
          (tenant_code, created_by_user_id, operation_id, capability_sha256,
           template_catalog_sha256, request_sha256, command_snapshot_json, state, expires_at)
        VALUES (#{row.tenantCode}, #{row.createdByUserId}, #{row.operationId},
                #{row.capabilitySha256}, #{row.templateCatalogSha256}, #{row.requestSha256},
                #{row.commandSnapshotJson}, 'PREPARING', #{row.expiresAt})
        """)
    @Options(useGeneratedKeys = true, keyProperty = "row.id")
    int insert(@Param("row") TenantCreationReservationRow row);

    @Select("""
        SELECT id, tenant_code AS tenantCode, created_by_user_id AS createdByUserId,
               operation_id AS operationId, capability_sha256 AS capabilitySha256,
               template_catalog_sha256 AS templateCatalogSha256,
               request_sha256 AS requestSha256, command_snapshot_json AS commandSnapshotJson, state,
               expires_at AS expiresAt, create_time AS createTime, update_time AS updateTime
        FROM tenant_creation_reservation WHERE operation_id = #{operationId} FOR UPDATE
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    TenantCreationReservationRow findForUpdate(@Param("operationId") String operationId);

    @Select("""
        SELECT id, tenant_code AS tenantCode, created_by_user_id AS createdByUserId,
               operation_id AS operationId, capability_sha256 AS capabilitySha256,
               template_catalog_sha256 AS templateCatalogSha256,
               request_sha256 AS requestSha256, command_snapshot_json AS commandSnapshotJson, state,
               expires_at AS expiresAt, create_time AS createTime, update_time AS updateTime
        FROM tenant_creation_reservation WHERE tenant_code = #{tenantCode} FOR UPDATE
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    TenantCreationReservationRow findForUpdateByTenantCode(@Param("tenantCode") String tenantCode);

    @Select("""
        SELECT COUNT(*) FROM tenant_creation_reservation
        WHERE id = #{row.id} AND BINARY tenant_code = BINARY #{row.tenantCode}
          AND created_by_user_id = #{row.createdByUserId} AND operation_id = #{row.operationId}
          AND capability_sha256 = #{row.capabilitySha256}
          AND template_catalog_sha256 = #{row.templateCatalogSha256}
          AND request_sha256 = #{row.requestSha256} AND command_snapshot_json IS NOT NULL
          AND state = 'PREPARING' AND NOW(6) < expires_at
        """)
    int isLivePreparing(@Param("row") TenantCreationReservationRow row);

    @Update("""
        UPDATE tenant_creation_reservation SET state = 'COMPLETED'
        WHERE id = #{row.id} AND operation_id = #{row.operationId}
          AND tenant_code = #{row.tenantCode} AND created_by_user_id = #{row.createdByUserId}
          AND capability_sha256 = #{row.capabilitySha256}
          AND template_catalog_sha256 = #{row.templateCatalogSha256}
          AND request_sha256 = #{row.requestSha256} AND command_snapshot_json IS NOT NULL
          AND state = 'PREPARING' AND NOW(6) < expires_at
        """)
    int complete(@Param("row") TenantCreationReservationRow row);
}
