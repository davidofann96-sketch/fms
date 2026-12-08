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

/** 本人可见通知读取入口；服务与旧权威切换尚未接入。 */
@Mapper
public interface NoticeMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "noticeRow")
    @ConstructorArgs({
        @Arg(column = "notice_id", javaType = Long.class, id = true),
        @Arg(column = "user_id", javaType = Long.class),
        @Arg(column = "event_key", javaType = String.class),
        @Arg(column = "notice_type", javaType = String.class),
        @Arg(column = "title", javaType = String.class),
        @Arg(column = "content", javaType = String.class),
        @Arg(column = "target_path", javaType = String.class),
        @Arg(column = "is_read", javaType = Integer.class),
        @Arg(column = "read_at_iso", javaType = String.class),
        @Arg(column = "is_deleted", javaType = Integer.class),
        @Arg(column = "deleted_at_iso", javaType = String.class),
        @Arg(column = "occurred_at_iso", javaType = String.class)
    })
    @Select("""
        SELECT notice_id, user_id, event_key, notice_type, title, content, target_path,
               is_read, read_at_iso, is_deleted, deleted_at_iso, occurred_at_iso
        FROM `${route.noticeTable}`
        WHERE user_id=#{route.noticeUserId} AND is_deleted=0
        ORDER BY occurred_at_iso DESC, notice_id DESC
        """)
    List<NoticeRow> findForCurrentUser(@Param("route") TenantTableRouteService.Route route);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("noticeRow")
    @Select("""
        SELECT notice_id, user_id, event_key, notice_type, title, content, target_path,
               is_read, read_at_iso, is_deleted, deleted_at_iso, occurred_at_iso
        FROM `${access.noticeTable}`
        WHERE user_id=#{access.noticeUserId} AND is_deleted=0
        ORDER BY occurred_at_iso DESC, notice_id DESC
        """)
    List<NoticeRow> findForCurrentPlatformIdentity(
        @Param("access") IdentityNoticeAccessService.Access access);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("noticeRow")
    @Select("""
        SELECT notice_id, user_id, event_key, notice_type, title, content, target_path,
               is_read, read_at_iso, is_deleted, deleted_at_iso, occurred_at_iso
        FROM `${access.noticeTable}`
        WHERE notice_id=#{noticeId} AND user_id=#{access.noticeUserId} AND is_deleted=0 FOR UPDATE
        """)
    NoticeRow findOwnedVisibleForWrite(@Param("access") NoticeOwnAccess access,
                                       @Param("noticeId") Long noticeId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("noticeRow")
    @Select("""
        SELECT notice_id, user_id, event_key, notice_type, title, content, target_path,
               is_read, read_at_iso, is_deleted, deleted_at_iso, occurred_at_iso
        FROM `${access.noticeTable}`
        WHERE user_id=#{access.noticeUserId} AND is_deleted=0 AND is_read=0 ORDER BY notice_id FOR UPDATE
        """)
    List<NoticeRow> findUnreadForCurrentWrite(@Param("access") NoticeOwnAccess access);
}
