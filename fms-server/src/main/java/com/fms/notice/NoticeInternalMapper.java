package com.fms.notice;

import com.fms.tenant.TenantTableRouteService.NoticeInternalWriteScope;
import com.fms.tenant.TenantTableRouteService.NoticeSqlOperation;
import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Delete;

/** 固定站内通知SQL；目标表名只取自已核验的内部通知来源范围。 */
@Mapper
public interface NoticeInternalMapper {
    default List<NoticeRow> findForRecipientEvent(NoticeInternalWriteScope scope, long userId, String eventKey) {
        return scope.executeSql(NoticeSqlOperation.EVENT_LOOKUP,
            () -> findForRecipientEventSql(scope, userId, eventKey));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "noticeInternalRow")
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
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@EVENT_LOOKUP)"/>
        SELECT notice_id, user_id, event_key, notice_type, title, content, target_path,
               is_read, read_at_iso, is_deleted, deleted_at_iso, occurred_at_iso
        FROM `${checkedScope.noticeTable}`
        WHERE user_id=#{userId} AND BINARY event_key = BINARY #{eventKey}
        LIMIT 2
        </script>
        """)
    List<NoticeRow> findForRecipientEventSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("userId") long userId, @Param("eventKey") String eventKey);

    default List<NoticeRow> findForRecipientTypeEvent(NoticeInternalWriteScope scope, long userId,
        String eventKey, String noticeType) {
        return scope.executeSql(NoticeSqlOperation.EVENT_LOOKUP,
            () -> findForRecipientTypeEventSql(scope, userId, eventKey, noticeType));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("noticeInternalRow")
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@EVENT_LOOKUP)"/>
        SELECT notice_id, user_id, event_key, notice_type, title, content, target_path,
               is_read, read_at_iso, is_deleted, deleted_at_iso, occurred_at_iso
        FROM `${checkedScope.noticeTable}`
        WHERE user_id=#{userId} AND BINARY event_key=BINARY #{eventKey}
          AND BINARY notice_type=BINARY #{noticeType}
        <if test="checkedScope.platformIdentity">AND user_id=#{checkedScope.identityId}</if>
        LIMIT 2
        </script>
        """)
    List<NoticeRow> findForRecipientTypeEventSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("userId") long userId, @Param("eventKey") String eventKey, @Param("noticeType") String noticeType);

    default int insert(NoticeInternalWriteScope scope, long userId, String eventKey, String noticeType,
        String title, String content, String targetPath, String occurredAtIso) {
        return scope.executeSql(NoticeSqlOperation.NOTICE_INSERT,
            () -> insertSql(scope, userId, eventKey, noticeType, title, content, targetPath, occurredAtIso));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@NOTICE_INSERT)"/>
        INSERT INTO `${checkedScope.noticeTable}`
          (user_id, event_key, notice_type, title, content, target_path,
           is_read, read_at_iso, is_deleted, deleted_at_iso, occurred_at_iso)
        VALUES (#{userId}, #{eventKey}, #{noticeType}, #{title}, #{content}, #{targetPath},
                0, NULL, 0, NULL, #{occurredAtIso})
        </script>
        """)
    int insertSql(@Param("scope") NoticeInternalWriteScope scope, @Param("userId") long userId,
        @Param("eventKey") String eventKey, @Param("noticeType") String noticeType,
        @Param("title") String title, @Param("content") String content,
        @Param("targetPath") String targetPath, @Param("occurredAtIso") String occurredAtIso);

    default List<NoticePreferenceRow> findSavedPreference(NoticeInternalWriteScope scope, long userId,
        String noticeType) {
        return scope.executeSql(NoticeSqlOperation.PREFERENCE_LOOKUP,
            () -> findSavedPreferenceSql(scope, userId, noticeType));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "noticeInternalPreferenceRow")
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, id = true),
        @Arg(column = "notice_type", javaType = String.class, id = true),
        @Arg(column = "in_app_enabled", javaType = Integer.class),
        @Arg(column = "wecom_enabled", javaType = Integer.class),
        @Arg(column = "changed_at_iso", javaType = String.class)
    })
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@PREFERENCE_LOOKUP)"/>
        SELECT user_id, notice_type, in_app_enabled, wecom_enabled, changed_at_iso
        FROM `${checkedScope.noticePreferenceTable}`
        WHERE user_id=#{userId} AND notice_type=#{noticeType}
        LIMIT 2
        </script>
        """)
    List<NoticePreferenceRow> findSavedPreferenceSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("userId") long userId, @Param("noticeType") String noticeType);

    default List<NoticeChannelPreferenceRow> findChannelPreference(NoticeInternalWriteScope scope,long userId) {
        return scope.executeSql(NoticeSqlOperation.PREFERENCE_LOOKUP,()->findChannelPreferenceSql(scope,userId));
    }
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column="user_id",javaType=Long.class,id=true),@Arg(column="in_app_enabled",javaType=Integer.class),
        @Arg(column="wecom_enabled",javaType=Integer.class),@Arg(column="revision",javaType=Long.class)})
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@PREFERENCE_LOOKUP)"/>
        SELECT user_id,in_app_enabled,wecom_enabled,revision FROM `${checkedScope.noticeChannelPreferenceTable}`
        WHERE user_id=#{userId}
        <if test="checkedScope.platformIdentity">AND user_id=#{checkedScope.identityId}</if>
        LIMIT 2
        </script>
        """)
    List<NoticeChannelPreferenceRow> findChannelPreferenceSql(@Param("scope") NoticeInternalWriteScope scope,@Param("userId") long userId);
    default List<NoticeRetentionRow> findExpiredReadRows(NoticeInternalWriteScope scope, String cutoffIso) {
        return scope.executeSql(NoticeSqlOperation.RETENTION_SELECT,
            () -> findExpiredReadRowsSql(scope, cutoffIso));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "noticeRetentionRow")
    @ConstructorArgs({
        @Arg(column = "notice_id", javaType = Long.class, id = true),
        @Arg(column = "user_id", javaType = Long.class),
        @Arg(column = "is_read", javaType = Integer.class),
        @Arg(column = "read_at_iso", javaType = String.class)
    })
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@RETENTION_SELECT)"/>
        SELECT notice_id, user_id, is_read, read_at_iso
        FROM `${checkedScope.noticeTable}`
        WHERE is_read=1 AND read_at_iso IS NOT NULL AND read_at_iso &lt; #{cutoffIso}
        <if test="checkedScope.platformIdentity">AND user_id=#{checkedScope.identityId}</if>
        ORDER BY notice_id
        </script>
        """)
    List<NoticeRetentionRow> findExpiredReadRowsSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("cutoffIso") String cutoffIso);

    default int deleteExpiredReadRow(NoticeInternalWriteScope scope, long noticeId, long userId,
        String readAtIso, String cutoffIso) {
        return scope.executeSql(NoticeSqlOperation.RETENTION_DELETE,
            () -> deleteExpiredReadRowSql(scope, noticeId, userId, readAtIso, cutoffIso));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Delete("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@RETENTION_DELETE)"/>
        DELETE FROM `${checkedScope.noticeTable}`
        WHERE notice_id=#{noticeId} AND user_id=#{userId} AND is_read=1 AND read_at_iso=#{readAtIso}
          AND read_at_iso &lt; #{cutoffIso}
        </script>
        """)
    int deleteExpiredReadRowSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("noticeId") long noticeId, @Param("userId") long userId,
        @Param("readAtIso") String readAtIso, @Param("cutoffIso") String cutoffIso);

    record NoticeRetentionRow(Long noticeId, Long userId, Integer isRead, String readAtIso) { }
}
