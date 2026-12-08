package com.fms.notice;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 本人状态与偏好写入；事务服务及旧权威切换尚未接入。 */
@Mapper
public interface NoticeOwnMutationMapper {
    /** 1允许、0拒绝、NULL不存在；服务不得把其他返回值解释为允许。 */
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT CASE WHEN user_id=#{access.noticeUserId} AND is_deleted=0 THEN 1 ELSE 0 END
        FROM `${access.noticeTable}` WHERE notice_id=#{noticeId}
        """)
    Integer findOwnAccessStatus(@Param("access") NoticeOwnAccess access,
                               @Param("noticeId") Long noticeId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${access.noticeTable}` SET is_read=1, read_at_iso=#{change.changedAtIso}
        WHERE notice_id=#{noticeId} AND user_id=#{access.noticeUserId} AND is_deleted=0 AND is_read=0
        """)
    int markRead(@Param("access") NoticeOwnAccess access,
                 @Param("noticeId") Long noticeId, @Param("change") NoticeStatusWrite change);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${access.noticeTable}` SET is_deleted=1, deleted_at_iso=#{change.changedAtIso}
        WHERE notice_id=#{noticeId} AND user_id=#{access.noticeUserId} AND is_deleted=0
        """)
    int markDeleted(@Param("access") NoticeOwnAccess access,
                    @Param("noticeId") Long noticeId, @Param("change") NoticeStatusWrite change);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${access.noticeTable}` SET is_read=1, read_at_iso=#{change.changedAtIso}
        WHERE user_id=#{access.noticeUserId} AND is_deleted=0 AND is_read=0
        """)
    int markAllRead(@Param("access") NoticeOwnAccess access,
                    @Param("change") NoticeStatusWrite change);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        INSERT INTO `${access.noticePreferenceTable}`
            (user_id, notice_type, in_app_enabled, wecom_enabled, changed_at_iso)
        VALUES (#{access.noticeUserId}, #{preference.noticeType}, #{preference.inAppEnabled},
                #{preference.wecomEnabled}, #{preference.changedAtIso})
        ON DUPLICATE KEY UPDATE in_app_enabled=#{preference.inAppEnabled},
            wecom_enabled=#{preference.wecomEnabled}, changed_at_iso=#{preference.changedAtIso}
        """)
    int savePreference(@Param("access") NoticeOwnAccess access,
                        @Param("preference") NoticePreferenceWrite preference);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Insert("""
        INSERT INTO `${access.noticeChannelPreferenceTable}` (user_id,in_app_enabled,wecom_enabled,revision)
        VALUES (#{access.noticeUserId},#{inApp},#{wecom},1)
        """)
    int insertChannelPreference(@Param("access") NoticeOwnAccess access,@Param("inApp") int inApp,@Param("wecom") int wecom);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${access.noticeChannelPreferenceTable}` SET in_app_enabled=#{inApp},wecom_enabled=#{wecom},revision=revision+1
        WHERE user_id=#{access.noticeUserId} AND revision=#{revision} AND revision < 9223372036854775807
        """)
    int updateChannelPreference(@Param("access") NoticeOwnAccess access,@Param("inApp") int inApp,
        @Param("wecom") int wecom,@Param("revision") long revision);
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="_verifiedNoticeUserId" value="access.getNoticeUserId()"/>
        SET SESSION time_zone='+00:00'
        </script>
        """)
    void configureUtcSession(@Param("access") NoticeOwnAccess access);
}
