package com.fms.crossauth;

import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.type.IntegerTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LongTypeHandler;
import org.apache.ibatis.type.StringTypeHandler;

/** 只读取经固定范围绑定的目标企业成员与用户原事实。 */
@Mapper
interface CrossTenantTargetUserMapper {
    /** 保留全局身份存在性与目标企业资料缺失的既有错误码区分。 */
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "tenant_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "member_user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "identity_user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "profile_user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "member_enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "member_deleted", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "user_enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "user_deleted", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "role_codes", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class)
    })
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.crossauth.CrossTenantTargetUserReader$ReadScope@requireForSql(scope)"/>
        SELECT #{checkedScope.tenantId,jdbcType=BIGINT} AS tenant_id,
               p.user_id AS user_id, m.user_id AS member_user_id, p.user_id AS identity_user_id,
               u.user_id AS profile_user_id,
               m.enabled AS member_enabled, m.deleted AS member_deleted,
               u.enabled AS user_enabled, u.deleted AS user_deleted, u.role_codes AS role_codes
        FROM platform_identity_user p
        LEFT JOIN `${checkedScope.userTable}` u ON u.user_id=p.user_id
        LEFT JOIN identity_tenant_member m
          ON m.tenant_id=#{checkedScope.tenantId,jdbcType=BIGINT} AND m.user_id=p.user_id
        WHERE p.user_id=#{userId,jdbcType=BIGINT}
        LIMIT 2
        </script>
        """)
    List<CrossTenantTargetUserRow> selectTargetUser(
        @Param("scope") CrossTenantTargetUserReader.ReadScope scope, @Param("userId") long userId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "tenant_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "member_user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "identity_user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "profile_user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "member_enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "member_deleted", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "user_enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "user_deleted", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "role_codes", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class)
    })
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.crossauth.CrossTenantTargetUserReader$ReadScope@requireForSql(scope)"/>
        SELECT m.tenant_id AS tenant_id, m.user_id AS user_id,
               m.user_id AS member_user_id, p.user_id AS identity_user_id, u.user_id AS profile_user_id,
               m.enabled AS member_enabled, m.deleted AS member_deleted,
               u.enabled AS user_enabled, u.deleted AS user_deleted, u.role_codes AS role_codes
        FROM identity_tenant_member m
        LEFT JOIN `${checkedScope.userTable}` u ON u.user_id=m.user_id
        LEFT JOIN platform_identity_user p ON p.user_id=m.user_id
        WHERE m.tenant_id=#{checkedScope.tenantId,jdbcType=BIGINT}
        </script>
        """)
    List<CrossTenantTargetUserRow> selectTargetMembers(
        @Param("scope") CrossTenantTargetUserReader.ReadScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.crossauth.CrossTenantTargetUserReader$ReadScope@requireForSql(scope)"/>
        SELECT COUNT(*) FROM identity_tenant_member m
        LEFT JOIN `${checkedScope.userTable}` u ON u.user_id=m.user_id
        LEFT JOIN platform_identity_user p ON p.user_id=m.user_id
        LEFT JOIN cross_tenant_assignment a ON a.authorization_id=#{checkedScope.authorizationId,jdbcType=BIGINT}
                                               AND a.user_id=m.user_id
        WHERE m.tenant_id=#{checkedScope.tenantId,jdbcType=BIGINT} AND (
          m.enabled IS NULL OR m.enabled NOT IN (0,1) OR m.deleted IS NULL OR m.deleted NOT IN (0,1)
          OR (m.enabled=1 AND m.deleted=0 AND (p.user_id IS NULL OR u.user_id IS NULL
              OR u.enabled IS NULL OR u.enabled NOT IN (0,1) OR u.deleted IS NULL OR u.deleted NOT IN (0,1)))
          OR (a.user_id IS NOT NULL AND (a.state IS NULL OR BINARY a.state NOT IN (BINARY 'ACTIVE',BINARY 'REMOVED')
              OR a.revision IS NULL OR a.revision &lt;= 0 OR a.assigned_permissions IS NULL
              OR a.permission_semantics_version IS NULL))
        )
        </script>
        """)
    Long countInvalidEligibleFacts(@Param("scope") CrossTenantTargetUserReader.ReadScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "result_total", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "user_display", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "assignment_revision", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "assignment_state", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "assignment_version", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "assigned_permissions", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class)
    })
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.crossauth.CrossTenantTargetUserReader$ReadScope@requireForSql(scope)"/>
        WITH eligible AS (
          SELECT m.user_id,u.real_name AS user_display,a.revision AS assignment_revision,
                 a.state AS assignment_state,a.permission_semantics_version AS assignment_version,a.assigned_permissions
          FROM identity_tenant_member m
          JOIN `${checkedScope.userTable}` u ON u.user_id=m.user_id
          JOIN platform_identity_user p ON p.user_id=m.user_id
          LEFT JOIN cross_tenant_assignment a ON a.authorization_id=#{checkedScope.authorizationId,jdbcType=BIGINT}
                                                 AND a.user_id=m.user_id
          WHERE m.tenant_id=#{checkedScope.tenantId,jdbcType=BIGINT} AND m.enabled=1 AND m.deleted=0
            AND u.enabled=1 AND u.deleted=0
          <if test="keyword != null and keyword.length > 0">
            AND (LOCATE(#{keyword,jdbcType=VARBINARY,typeHandler=org.apache.ibatis.type.ByteArrayTypeHandler},u.username) &gt; 0
              OR LOCATE(#{keyword,jdbcType=VARBINARY,typeHandler=org.apache.ibatis.type.ByteArrayTypeHandler},BINARY u.real_name) &gt; 0)
          </if>
        ), counted AS (SELECT COUNT(*) AS result_total FROM eligible),
        selected AS (SELECT * FROM eligible ORDER BY user_id ASC LIMIT #{pageSize,jdbcType=INTEGER} OFFSET #{offset,jdbcType=BIGINT})
        SELECT counted.result_total,selected.user_id,selected.user_display,selected.assignment_revision,
               selected.assignment_state,selected.assignment_version,selected.assigned_permissions
        FROM counted LEFT JOIN selected ON 1=1
        </script>
        """)
    List<CrossTenantEligibleUserRow> selectEligiblePage(@Param("scope") CrossTenantTargetUserReader.ReadScope scope,
            @Param("keyword") byte[] keyword, @Param("pageSize") int pageSize, @Param("offset") long offset);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.crossauth.CrossTenantTargetUserReader$ReadScope@requireForSql(scope)"/>
        SELECT COUNT(*) FROM cross_tenant_assignment a
        LEFT JOIN `${checkedScope.userTable}` u ON u.user_id=a.user_id
        LEFT JOIN identity_tenant_member m ON m.tenant_id=#{checkedScope.tenantId,jdbcType=BIGINT} AND m.user_id=a.user_id
        WHERE a.authorization_id=#{checkedScope.authorizationId,jdbcType=BIGINT} AND (
          a.user_id IS NULL OR a.user_id &lt;= 0
          OR a.state IS NULL OR BINARY a.state NOT IN (BINARY 'ACTIVE',BINARY 'REMOVED') OR a.revision IS NULL
          OR a.revision &lt;= 0 OR a.assigned_permissions IS NULL OR a.permission_semantics_version IS NULL
          OR (BINARY a.state=BINARY 'ACTIVE' AND u.user_id IS NOT NULL
            AND (u.enabled IS NULL OR u.enabled NOT IN (0,1) OR u.deleted IS NULL OR u.deleted NOT IN (0,1)))
          OR (BINARY a.state=BINARY 'ACTIVE' AND m.user_id IS NOT NULL
            AND (m.enabled IS NULL OR m.enabled NOT IN (0,1) OR m.deleted IS NULL OR m.deleted NOT IN (0,1)))
        )
        </script>
        """)
    Long countInvalidAssignmentFacts(@Param("scope") CrossTenantTargetUserReader.ReadScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "result_total", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "user_display", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "revision", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "state", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "permission_semantics_version", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "assigned_permissions", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class)
    })
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.crossauth.CrossTenantTargetUserReader$ReadScope@requireForSql(scope)"/>
        WITH visible AS (
          SELECT a.user_id,u.real_name AS user_display,a.revision,a.state,a.permission_semantics_version,a.assigned_permissions
          FROM cross_tenant_assignment a LEFT JOIN `${checkedScope.userTable}` u ON u.user_id=a.user_id
          WHERE a.authorization_id=#{checkedScope.authorizationId,jdbcType=BIGINT} AND BINARY a.state=BINARY 'ACTIVE'
          <if test="keyword != null and keyword.length > 0">
            AND (LOCATE(#{keyword,jdbcType=VARBINARY,typeHandler=org.apache.ibatis.type.ByteArrayTypeHandler},u.username) &gt; 0
              OR LOCATE(#{keyword,jdbcType=VARBINARY,typeHandler=org.apache.ibatis.type.ByteArrayTypeHandler},BINARY u.real_name) &gt; 0)
          </if>
        ), counted AS (SELECT COUNT(*) AS result_total FROM visible),
        selected AS (SELECT * FROM visible ORDER BY user_id ASC LIMIT #{pageSize,jdbcType=INTEGER} OFFSET #{offset,jdbcType=BIGINT})
        SELECT counted.result_total,selected.user_id,selected.user_display,selected.revision,selected.state,
               selected.permission_semantics_version,selected.assigned_permissions
        FROM counted LEFT JOIN selected ON 1=1
        </script>
        """)
    List<CrossTenantAssignmentListRow> selectAssignmentPage(@Param("scope") CrossTenantTargetUserReader.ReadScope scope,
            @Param("keyword") byte[] keyword, @Param("pageSize") int pageSize, @Param("offset") long offset);
}
