package com.fms.tenant;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 固定公共目录查询；不读请求头、不生成企业物理表名。 */
@Mapper
public interface TenantDirectoryMapper extends BaseMapper<TenantDirectoryRow> {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        INSERT INTO tenant
          (id, tenant_code, tenant_name, short_name, status, create_time, update_time)
        VALUES (#{row.id,jdbcType=BIGINT}, #{row.tenantCode,jdbcType=VARCHAR},
                #{row.tenantName,jdbcType=VARCHAR}, #{row.shortName,jdbcType=VARCHAR},
                #{row.status,jdbcType=VARCHAR}, #{row.createTime,jdbcType=TIMESTAMP},
                #{row.updateTime,jdbcType=TIMESTAMP})
        """)
    int insertProvisioningDirectory(@Param("row") TenantDirectoryRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE tenant
        SET tenant_name=#{row.tenantName,jdbcType=VARCHAR},
            short_name=#{row.shortName,jdbcType=VARCHAR},
            status=#{row.status,jdbcType=VARCHAR},
            update_time=#{row.updateTime,jdbcType=TIMESTAMP}
        WHERE id=#{row.id,jdbcType=BIGINT} AND BINARY tenant_code=BINARY #{row.tenantCode,jdbcType=VARCHAR}
        """)
    int updateProvisioningDirectory(@Param("row") TenantDirectoryRow row);

    default TenantDirectoryRow findDirectory(String tenantCode) {
        TenantDirectoryRow row = selectDirectoryCandidate(tenantCode);
        if (row != null) row.requireConsistent();
        return row;
    }

    default TenantDirectoryRow findDirectoryById(Long tenantId) {
        TenantDirectoryRow row = selectDirectoryCandidateById(tenantId);
        if (row != null) row.requireConsistent();
        return row;
    }

    default List<TenantDirectoryRow> findAllDirectories() {
        List<TenantDirectoryRow> rows = selectAllDirectoryCandidates();
        rows.forEach(TenantDirectoryRow::requireConsistent);
        return List.copyOf(rows);
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT t.id, t.tenant_code, t.tenant_name, t.short_name, t.status,
               t.create_time, t.update_time,
               f.tenant_id AS fence_id, f.tenant_code AS fence_code,
               f.fence_key, f.status AS fence_status,
               r.tenant_id AS registry_id, r.tenant_code AS registry_code, r.retired_at,
               (SELECT COUNT(*) FROM fms_tenant_identity_registry a
                WHERE a.tenant_code=t.tenant_code AND a.retired_at IS NULL) AS active_identity_count
        FROM tenant t
        LEFT JOIN fms_tenant_lifecycle_fence f ON f.tenant_code=t.tenant_code
        LEFT JOIN fms_tenant_identity_registry r ON r.tenant_id=t.id
        WHERE t.tenant_code=#{tenantCode}
        """)
    TenantDirectoryRow selectDirectoryCandidate(@Param("tenantCode") String tenantCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT t.id, t.tenant_code, t.tenant_name, t.short_name, t.status,
               t.create_time, t.update_time,
               f.tenant_id AS fence_id, f.tenant_code AS fence_code,
               f.fence_key, f.status AS fence_status,
               r.tenant_id AS registry_id, r.tenant_code AS registry_code, r.retired_at,
               (SELECT COUNT(*) FROM fms_tenant_identity_registry a
                WHERE a.tenant_code=t.tenant_code AND a.retired_at IS NULL) AS active_identity_count
        FROM tenant t
        LEFT JOIN fms_tenant_lifecycle_fence f ON f.tenant_code=t.tenant_code
        LEFT JOIN fms_tenant_identity_registry r ON r.tenant_id=t.id
        WHERE t.id=#{tenantId,jdbcType=BIGINT}
        """)
    TenantDirectoryRow selectDirectoryCandidateById(@Param("tenantId") Long tenantId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT EXISTS (
            SELECT 1 FROM fms_tenant_identity_registry r
            WHERE r.tenant_id=#{tenantId,jdbcType=BIGINT}
              AND BINARY r.tenant_code=BINARY #{tenantCode,jdbcType=VARCHAR} AND r.retired_at IS NOT NULL
        )
        """)
    boolean isRetiredDirectoryIdentity(@Param("tenantId") long tenantId, @Param("tenantCode") String tenantCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT t.id, t.tenant_code, t.tenant_name, t.short_name, t.status,
               t.create_time, t.update_time,
               f.tenant_id AS fence_id, f.tenant_code AS fence_code,
               f.fence_key, f.status AS fence_status,
               r.tenant_id AS registry_id, r.tenant_code AS registry_code, r.retired_at,
               (SELECT COUNT(*) FROM fms_tenant_identity_registry a
                WHERE a.tenant_code=t.tenant_code AND a.retired_at IS NULL) AS active_identity_count
        FROM tenant t
        LEFT JOIN fms_tenant_lifecycle_fence f ON f.tenant_code=t.tenant_code
        LEFT JOIN fms_tenant_identity_registry r ON r.tenant_id=t.id
        ORDER BY t.create_time, t.tenant_code
        """)
    List<TenantDirectoryRow> selectAllDirectoryCandidates();
}
