package com.fms.wecom;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 仅作资格窗口可否尝试的提示；最终资格仍由03原窗口逐目标核验。 */
@Mapper
interface WecomNoticeBindingMapper {
    /** 不投影员工企微标识，只在本人的限定范围内核当前成员与绑定。 */
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @org.apache.ibatis.annotations.ConstructorArgs({
        @org.apache.ibatis.annotations.Arg(column="user_id",javaType=Long.class),
        @org.apache.ibatis.annotations.Arg(column="enabled",javaType=Integer.class),
        @org.apache.ibatis.annotations.Arg(column="deleted",javaType=Integer.class),
        @org.apache.ibatis.annotations.Arg(column="member_enabled",javaType=Integer.class),
        @org.apache.ibatis.annotations.Arg(column="member_deleted",javaType=Integer.class),
        @org.apache.ibatis.annotations.Arg(column="employee_id",javaType=Long.class),
        @org.apache.ibatis.annotations.Arg(column="employee_enabled",javaType=Integer.class),
        @org.apache.ibatis.annotations.Arg(column="wx_present",javaType=Integer.class),
        @org.apache.ibatis.annotations.Arg(column="wx_known",javaType=Integer.class)})
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.wecom.WecomNoticeBindingService$OwnPreferenceQuery@requireForSql(query)"/>
        SELECT recipient.user_id,recipient.enabled,recipient.deleted,member.enabled member_enabled,
               member.deleted member_deleted,employee.id employee_id,employee.status employee_enabled,
               CASE WHEN employee.wx_user_id IS NOT NULL AND OCTET_LENGTH(employee.wx_user_id) &gt; 0
                         AND employee.wx_user_id REGEXP '[^[:space:]]' THEN 1 ELSE 0 END wx_present,
               CASE WHEN employee.wx_user_id IS NOT NULL AND OCTET_LENGTH(employee.wx_user_id) &gt; 0
                         AND employee.wx_user_id REGEXP '[^[:space:]]'
                         AND EXISTS (SELECT 1 FROM identity_qualification_target qualification
                           WHERE qualification.domain_kind=UNHEX('54454E414E54') AND qualification.domain_id=#{checked.tenantId}
                             AND qualification.target_kind=UNHEX('454D504C4F5945455F5758')
                             AND qualification.target_key=BINARY employee.wx_user_id
                             AND qualification.qualification_epoch=#{checked.tenantEpoch,jdbcType=VARBINARY}
                             AND qualification.last_qualification_change_seq &gt;= 0
                             AND qualification.last_qualification_change_seq &lt;= #{checked.tenantSequence}
                             AND qualification.coverage_state=UNHEX('4B4E4F574E')) THEN 1 ELSE 0 END wx_known
        FROM identity_tenant_member member
        JOIN platform_identity_user identity_user ON identity_user.user_id=member.user_id
        JOIN `${checked.userTable}` recipient ON recipient.user_id=member.user_id
          AND BINARY recipient.username=BINARY member.login_username
        LEFT JOIN `${checked.employeeTable}` employee ON employee.user_id=member.user_id
        WHERE member.tenant_id=#{checked.tenantId} AND member.user_id=#{checked.userId}
        ORDER BY employee.id LIMIT 2 FOR SHARE
        </script>
        """)
    java.util.List<OwnPreferenceFacts> ownPreferenceFacts(@Param("query") WecomNoticeBindingService.OwnPreferenceQuery query);

    record OwnPreferenceFacts(Long userId,Integer enabled,Integer deleted,Integer memberEnabled,Integer memberDeleted,
        Long employeeId,Integer employeeEnabled,Integer wxPresent,Integer wxKnown) {
        @Override public String toString(){return "本人企微渠道前置事实";}
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.wecom.WecomNoticeBindingService$Prepared@requireForSql(prepared)"/>
        SELECT COUNT(*) FROM identity_qualification_anchor
        WHERE ((domain_kind=UNHEX('5055424C4943') AND domain_id=0)
            OR (domain_kind=UNHEX('54454E414E54') AND domain_id=#{checked.tenantId}))
          AND coverage_state=UNHEX('4B4E4F574E')
        </script>
        """)
    Long countKnownAnchors(@Param("prepared") WecomNoticeBindingService.Prepared prepared);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.wecom.WecomNoticeBindingService$CrossVoucherPrepared@requireForSql(prepared)"/>
        SELECT COUNT(*) FROM identity_qualification_anchor
        WHERE ((domain_kind=UNHEX('5055424C4943') AND domain_id=0)
            OR (domain_kind=UNHEX('54454E414E54') AND domain_id=#{checked.tenantId}))
          AND coverage_state=UNHEX('4B4E4F574E')
        </script>
        """)
    Long countCrossVoucherKnownAnchors(@Param("prepared") WecomNoticeBindingService.CrossVoucherPrepared prepared);
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.wecom.WecomNoticeBindingService$PeriodPrepared@requireForSql(prepared)"/>
        SELECT COUNT(*) FROM identity_qualification_anchor
        WHERE ((domain_kind=UNHEX('5055424C4943') AND domain_id=0)
            OR (domain_kind=UNHEX('54454E414E54') AND domain_id=#{checked.tenantId}))
          AND coverage_state=UNHEX('4B4E4F574E')
        </script>
        """)
    Long countPeriodKnownAnchors(@Param("prepared") WecomNoticeBindingService.PeriodPrepared prepared);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT COUNT(*) FROM identity_qualification_anchor
        WHERE ((domain_kind=UNHEX('5055424C4943') AND domain_id=0)
            OR (domain_kind=UNHEX('54454E414E54') AND domain_id=#{tenantId}))
          AND coverage_state=UNHEX('4B4E4F574E')
        """)
    Long countNoticeKnownAnchors(@Param("tenantId") long tenantId);
}
