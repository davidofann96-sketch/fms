package com.fms.notice;

import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.type.ByteArrayTypeHandler;

/** 只锁定当前平台用户行，再读取匹配的最小资料投影；不授予企业表组能力。 */
@Mapper
public interface IdentityNoticeAccessMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT user_id
        FROM platform_identity_user
        WHERE user_id=#{userId}
        LIMIT 2 FOR UPDATE
        """)
    List<Long> lockPlatformIdentityUser(@Param("userId") long userId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class),
        @Arg(column = "username", javaType = byte[].class, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class),
        @Arg(column = "deleted", javaType = Integer.class)
    })
    @Select("""
        SELECT user_id, username, enabled, deleted
        FROM platform_identity_profile
        WHERE user_id=#{userId}
        LIMIT 2
        """)
    List<IdentityNoticeSubjectRow> findPlatformIdentityProfile(@Param("userId") long userId);
}
