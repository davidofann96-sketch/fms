package com.fms.auth;

import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LongTypeHandler;
import org.apache.ibatis.type.StringTypeHandler;

/** 仅在公共认证行已锁定后读取单一凭据散列；不提供写入或列表方法。 */
@Mapper
interface PlatformIdentityCredentialMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "password_hash", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR,
            typeHandler = StringTypeHandler.class)
    })
    @Select("SELECT user_id, password_hash FROM platform_identity_user WHERE user_id=#{userId,jdbcType=BIGINT}")
    PlatformIdentityCredentialRow findForComparison(@Param("userId") Long userId);
}
