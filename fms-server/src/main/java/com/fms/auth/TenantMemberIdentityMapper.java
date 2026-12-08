package com.fms.auth;

import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.type.ByteArrayTypeHandler;
import org.apache.ibatis.type.IntegerTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LongTypeHandler;

/** 固定公共成员投影；读取范围须由本人读取器在当前主事务内签发。 */
@Mapper
interface TenantMemberIdentityMapper {
    String CURRENT_MEMBER_SQL = """
        <script>
        <bind name="checkedScope" value="@com.fms.auth.CurrentTenantMemberReader$ReadScope@require(scope)"/>
        SELECT m.tenant_id, m.user_id, m.login_username, m.enabled, m.deleted
        FROM identity_tenant_member m
        JOIN platform_identity_user u ON u.user_id = m.user_id
        WHERE m.tenant_id = #{checkedScope.tenantId,jdbcType=BIGINT}
          AND m.user_id = #{checkedScope.userId,jdbcType=BIGINT}
        LIMIT 2
        """;
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedContext" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        INSERT INTO identity_tenant_member
          (tenant_id, user_id, login_username, enabled, deleted)
        VALUES (#{checkedContext.tenantId,jdbcType=BIGINT}, #{facts.userId,jdbcType=BIGINT},
                #{facts.usernameBytes,jdbcType=VARBINARY}, 1, 0)
        </script>
        """)
    int insertForProvisioning(@Param("context") com.fms.tenant.TenantService.ProvisioningContext context,
        @Param("facts") TenantAdminIdentityInsertFacts facts);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "tenant_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "login_username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "deleted", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class)
    })
    @Select(CURRENT_MEMBER_SQL + "</script>")
    List<TenantMemberIdentityRow> selectCurrent(@Param("scope") CurrentTenantMemberReader.ReadScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "tenant_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "login_username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "deleted", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class)
    })
    @Select(CURRENT_MEMBER_SQL + "FOR SHARE </script>")
    List<TenantMemberIdentityRow> selectCurrentForFieldRules(@Param("scope") CurrentTenantMemberReader.ReadScope scope);
}
