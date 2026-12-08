package com.fms.notice;

import com.fms.tenant.TenantTableRouteService;
import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;

/** 只读取本人已保存偏好；缺行默认展示仍由原业务规则计算。 */
@Mapper
public interface NoticePreferenceMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "noticePreferenceRow")
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, id = true),
        @Arg(column = "notice_type", javaType = String.class, id = true),
        @Arg(column = "in_app_enabled", javaType = Integer.class),
        @Arg(column = "wecom_enabled", javaType = Integer.class),
        @Arg(column = "changed_at_iso", javaType = String.class)
    })
    @Select("""
        SELECT user_id, notice_type, in_app_enabled, wecom_enabled, changed_at_iso
        FROM `${route.noticePreferenceTable}` WHERE user_id=#{route.noticeUserId}
        """)
    List<NoticePreferenceRow> findSavedForCurrentUser(@Param("route") TenantTableRouteService.Route route);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("noticePreferenceRow")
    @Select("""
        SELECT user_id, notice_type, in_app_enabled, wecom_enabled, changed_at_iso
        FROM `${access.noticePreferenceTable}` WHERE user_id=#{access.noticeUserId}
        """)
    List<NoticePreferenceRow> findSavedForCurrentPlatformIdentity(
        @Param("access") IdentityNoticeAccessService.Access access);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("noticePreferenceRow")
    @Select("""
        SELECT user_id, notice_type, in_app_enabled, wecom_enabled, changed_at_iso
        FROM `${access.noticePreferenceTable}`
        WHERE user_id=#{access.noticeUserId} AND notice_type=#{noticeType}
        """)
    NoticePreferenceRow findSavedForCurrentWrite(@Param("access") NoticeOwnAccess access,
                                                @Param("noticeType") String noticeType);
    /** 与来源及投递许可共同持有本人稳定身份行，覆盖总偏好缺行首次插入。 */
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Select("SELECT user_id FROM platform_identity_user WHERE user_id=#{access.noticeUserId} FOR UPDATE")
    List<Long> lockCurrentIdentity(@Param("access") NoticeOwnAccess access);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Results(id="noticeChannelPreferenceRow")
    @ConstructorArgs({@Arg(column="user_id",javaType=Long.class,id=true),@Arg(column="in_app_enabled",javaType=Integer.class),
        @Arg(column="wecom_enabled",javaType=Integer.class),@Arg(column="revision",javaType=Long.class)})
    @Select("SELECT user_id,in_app_enabled,wecom_enabled,revision FROM `${route.noticeChannelPreferenceTable}` WHERE user_id=#{route.noticeUserId} LIMIT 2")
    List<NoticeChannelPreferenceRow> findChannelForCurrentUser(@Param("route") TenantTableRouteService.Route route);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @ResultMap("noticeChannelPreferenceRow")
    @Select("SELECT user_id,in_app_enabled,wecom_enabled,revision FROM `${access.noticeChannelPreferenceTable}` WHERE user_id=#{access.noticeUserId} LIMIT 2")
    List<NoticeChannelPreferenceRow> findChannelForPlatformIdentity(@Param("access") IdentityNoticeAccessService.Access access);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @ResultMap("noticeChannelPreferenceRow")
    @Select("SELECT user_id,in_app_enabled,wecom_enabled,revision FROM `${access.noticeChannelPreferenceTable}` WHERE user_id=#{access.noticeUserId} LIMIT 2 FOR UPDATE")
    List<NoticeChannelPreferenceRow> findChannelForCurrentWrite(@Param("access") NoticeOwnAccess access);
}
