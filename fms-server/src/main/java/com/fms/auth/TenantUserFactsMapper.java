package com.fms.auth;

import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.type.ByteArrayTypeHandler;
import org.apache.ibatis.type.IntegerTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LongTypeHandler;
import org.apache.ibatis.type.StringTypeHandler;

/** 仅从本人有效归属范围读取固定企业用户投影。 */
@Mapper
interface TenantUserFactsMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "real_name", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "phone", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "email", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "role_codes", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "permissions_snapshot", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "data_scope_snapshot", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "deleted", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "created_by", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class)
    })
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.auth.CurrentTenantMemberReader$HomeUserReadScope@require(scope)"/>
        SELECT user_id, username, real_name, phone, email, role_codes, permissions_snapshot,
               data_scope_snapshot, enabled, deleted, created_by
        FROM `${checkedScope.userTable}`
        WHERE user_id = #{checkedScope.userId,jdbcType=BIGINT}
        LIMIT 2
        </script>
        """)
    List<TenantUserFactsRow> selectCurrentHome(@Param("scope") CurrentTenantMemberReader.HomeUserReadScope scope);
}
