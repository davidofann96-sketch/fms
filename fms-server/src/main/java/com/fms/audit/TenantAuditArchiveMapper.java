package com.fms.audit;

import com.fms.tenant.PlatformCreationArchivePrefetcher.Scope;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 企业归档比对所需的固定在线原行读取。 */
@Mapper
public interface TenantAuditArchiveMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.PlatformCreationArchivePrefetcher$Scope@requireTenantSnapshotEvents(scope,eventIds)"/>
        SELECT
        """ + TenantAuditSourceComparison.EVENT_COLUMNS + """
        FROM `${checked.onlineTable}` WHERE event_id IN
        <foreach collection="eventIds" item="id" open="(" separator="," close=")">#{id,jdbcType=BIGINT}</foreach>
        ORDER BY event_id
        </script>
        """)
    List<TenantAuditEventRow.StoredEvent> onlineEventsForSnapshot(@Param("scope") Scope scope,
        @Param("eventIds") List<Long> eventIds);
}
