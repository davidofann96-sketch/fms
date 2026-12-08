package com.fms.auth;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;

/** 企业管理员新资料的固定插入；不开放通用用户或权限写入。 */
@Mapper
interface TenantUserWriteMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedContext" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        INSERT INTO `${checkedContext.userTable}`
          (user_id, username, real_name, phone, email, role_codes, permissions_snapshot,
           data_scope_snapshot, enabled, deleted, created_by)
        SELECT #{facts.userId,jdbcType=BIGINT}, #{facts.usernameBytes,jdbcType=VARBINARY},
               #{facts.realName,jdbcType=LONGVARCHAR}, '', '', JSON_ARRAY(#{facts.roleCode,jdbcType=VARCHAR}),
               NULL, NULL, 1, 0, #{checkedContext.createdByUserId,jdbcType=BIGINT}
        FROM `${checkedContext.roleTable}` r
        WHERE r.role_code = #{facts.roleCodeBytes,jdbcType=VARBINARY} AND r.enabled = 1
        </script>
        """)
    int insertProvisionedAdministrator(
        @Param("context") com.fms.tenant.TenantService.ProvisioningContext context,
        @Param("facts") TenantAdminIdentityInsertFacts facts
    );
}
