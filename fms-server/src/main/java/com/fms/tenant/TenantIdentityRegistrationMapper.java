package com.fms.tenant;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;

/** 正常创建事务中的固定身份分配；调用前须取得稳定编码锁并拒绝复用历史编码。 */
@Mapper
interface TenantIdentityRegistrationMapper {
    @Insert("""
        INSERT INTO fms_tenant_identity_registry (tenant_code, created_at, retired_at)
        VALUES (#{row.tenantCode,jdbcType=VARCHAR}, NOW(6), NULL)
        """)
    @Options(useGeneratedKeys = true, keyProperty = "row.tenantId", useCache = false,
        flushCache = Options.FlushCachePolicy.TRUE)
    int insert(@Param("row") TenantIdentityRegistrationRow row);
}
