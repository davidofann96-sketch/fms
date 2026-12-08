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

/** 已核实平台资料及直接平台能力的固定行锁查询。 */
@Mapper
interface PlatformIdentityProfileMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class),
        @Arg(column = "username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY,
            typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "real_name", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(column = "permissions", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class),
        @Arg(column = "deleted", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class)
    })
    @Select("""
        SELECT user_id, username, real_name, permissions, enabled, deleted
        FROM platform_identity_profile
        WHERE user_id = #{userId,jdbcType=BIGINT}
        LIMIT 2 FOR SHARE
        """)
    List<PlatformIdentityProfileRow> lockCurrent(@Param("userId") Long userId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT role_codes
        FROM platform_identity_profile
        WHERE user_id = #{userId,jdbcType=BIGINT} FOR SHARE
        """)
    String lockRoleCodes(@Param("userId") Long userId);
}
