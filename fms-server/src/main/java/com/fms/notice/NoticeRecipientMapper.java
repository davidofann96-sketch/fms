package com.fms.notice;

import com.fms.tenant.TenantTableRouteService.NoticeInternalWriteScope;
import com.fms.tenant.TenantTableRouteService.NoticeSqlOperation;
import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 通知接收人事实投影；只读成员状态、角色和公共身份的非敏感改密资料。 */
@Mapper
public interface NoticeRecipientMapper {
    default List<RecipientFacts> findMemberFacts(NoticeInternalWriteScope scope, long userId) {
        return scope.executeSql(NoticeSqlOperation.RECIPIENT_SINGLE_LOOKUP,
            () -> findMemberFactsSql(scope, userId));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, id = true),
        @Arg(column = "role_codes", javaType = String.class),
        @Arg(column = "enabled", javaType = Integer.class),
        @Arg(column = "deleted", javaType = Integer.class),
        @Arg(column = "membership_enabled", javaType = Integer.class),
        @Arg(column = "membership_deleted", javaType = Integer.class)
    })
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@RECIPIENT_SINGLE_LOOKUP)"/>
        SELECT recipient.user_id, recipient.role_codes, recipient.enabled, recipient.deleted,
               member.enabled AS membership_enabled, member.deleted AS membership_deleted
        FROM identity_tenant_member AS member
        JOIN platform_identity_user AS identity_user ON identity_user.user_id=member.user_id
        JOIN `${checkedScope.recipientTable}` AS recipient
          ON recipient.user_id=member.user_id
         AND BINARY recipient.username=BINARY member.login_username
        WHERE member.tenant_id=#{checkedScope.tenantId}
          AND member.user_id=#{userId}
        LIMIT 2
        </script>
        """)
    List<RecipientFacts> findMemberFactsSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("userId") long userId);

    default List<RecipientFacts> findAllMemberFacts(NoticeInternalWriteScope scope) {
        return scope.executeSql(NoticeSqlOperation.RECIPIENT_LIST,
            () -> findAllMemberFactsSql(scope));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, id = true),
        @Arg(column = "role_codes", javaType = String.class),
        @Arg(column = "enabled", javaType = Integer.class),
        @Arg(column = "deleted", javaType = Integer.class),
        @Arg(column = "membership_enabled", javaType = Integer.class),
        @Arg(column = "membership_deleted", javaType = Integer.class)
    })
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@RECIPIENT_LIST)"/>
        SELECT recipient.user_id, recipient.role_codes, recipient.enabled, recipient.deleted,
               member.enabled AS membership_enabled, member.deleted AS membership_deleted
        FROM identity_tenant_member AS member
        JOIN platform_identity_user AS identity_user ON identity_user.user_id=member.user_id
        JOIN `${checkedScope.recipientTable}` AS recipient
          ON recipient.user_id=member.user_id
         AND BINARY recipient.username=BINARY member.login_username
        WHERE member.tenant_id=#{checkedScope.tenantId}
        ORDER BY recipient.user_id
        </script>
        """)
    List<RecipientFacts> findAllMemberFactsSql(@Param("scope") NoticeInternalWriteScope scope);

    /** 只在原结账结果证明范围内锁定实际公共成员及其企业资料。 */
    default List<RecipientFacts> lockPeriodCandidates(NoticeInternalWriteScope scope,
            com.fms.period.AccountingPeriodCloseCoordinator.ResultProof proof) {
        proof.requireCurrent();
        return scope.executeSql(NoticeSqlOperation.RECIPIENT_LIST, () -> lockPeriodCandidatesSql(scope,proof));
    }

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column="user_id",javaType=Long.class,id=true), @Arg(column="role_codes",javaType=String.class),
        @Arg(column="enabled",javaType=Integer.class), @Arg(column="deleted",javaType=Integer.class),
        @Arg(column="membership_enabled",javaType=Integer.class), @Arg(column="membership_deleted",javaType=Integer.class)
    })
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@RECIPIENT_LIST)"/>
        <bind name="checkedProof" value="@com.fms.notice.NoticeInternalPersistenceService$PeriodCandidate@requireSource(proof, scope)"/>
        SELECT recipient.user_id,recipient.role_codes,recipient.enabled,recipient.deleted,
               member.enabled AS membership_enabled,member.deleted AS membership_deleted
        FROM identity_tenant_member member JOIN platform_identity_user identity_user ON identity_user.user_id=member.user_id
        JOIN `${checkedScope.recipientTable}` recipient ON recipient.user_id=member.user_id
          AND BINARY recipient.username=BINARY member.login_username
        WHERE member.tenant_id=#{checkedScope.tenantId} ORDER BY recipient.user_id FOR SHARE
        </script>
        """)
    List<RecipientFacts> lockPeriodCandidatesSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("proof") com.fms.period.AccountingPeriodCloseCoordinator.ResultProof proof);

    default List<PeriodRole> lockPeriodRoles(NoticeInternalWriteScope scope,
            NoticeInternalPersistenceService.PeriodCandidate candidate) {
        candidate.requireCurrent(scope);
        return lockRecipientRoles(scope, candidate.getUserId());
    }

    default List<PeriodRole> lockRecipientRoles(NoticeInternalWriteScope scope, long userId) {
        if (userId <= 0) throw new IllegalArgumentException("通知接收人标识无效");
        return scope.executeSql(NoticeSqlOperation.RECIPIENT_ROLE_LOOKUP,() -> lockPeriodRolesSql(scope,userId));
    }

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column="role_id",javaType=Long.class,id=true),@Arg(column="role_code",javaType=byte[].class),
        @Arg(column="data_scope",javaType=String.class),@Arg(column="permissions",javaType=String.class),
        @Arg(column="enabled",javaType=Integer.class),@Arg(column="revision",javaType=Long.class)})
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@RECIPIENT_ROLE_LOOKUP)"/>
        SELECT r.id role_id,r.role_code,r.data_scope,r.permissions,r.enabled,r.revision
        FROM `${checkedScope.recipientTable}` u JOIN `${checkedScope.recipientRoleTable}` r
          ON JSON_CONTAINS(u.role_codes,JSON_QUOTE(CONVERT(r.role_code USING utf8mb4)))=1
         AND r.role_code=CAST(CONVERT(r.role_code USING utf8mb4) AS BINARY)
        WHERE u.user_id=#{userId} ORDER BY r.role_code,r.id FOR SHARE
        </script>
        """)
    List<PeriodRole> lockPeriodRolesSql(@Param("scope") NoticeInternalWriteScope scope, @Param("userId") long userId);

    record PeriodRole(Long roleId,byte[] roleCode,String dataScope,String permissions,Integer enabled,Long revision) {
        public PeriodRole {roleCode=roleCode==null?null:roleCode.clone();}
        @Override public byte[] roleCode(){return roleCode==null?null:roleCode.clone();}
    }

    default List<PeriodRole> lockVoucherRoles(NoticeInternalWriteScope scope,NoticeInternalPersistenceService.VoucherCandidate candidate) {
        candidate.requireCurrent(scope);
        return scope.executeSql(NoticeSqlOperation.RECIPIENT_ROLE_LOOKUP,()->lockVoucherRolesSql(scope,candidate));
    }
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column="role_id",javaType=Long.class,id=true),@Arg(column="role_code",javaType=byte[].class),
        @Arg(column="data_scope",javaType=String.class),@Arg(column="permissions",javaType=String.class),
        @Arg(column="enabled",javaType=Integer.class),@Arg(column="revision",javaType=Long.class)})
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@RECIPIENT_ROLE_LOOKUP)"/>
        <bind name="checkedCandidate" value="@com.fms.notice.NoticeInternalPersistenceService$VoucherCandidate@requireForSql(candidate, scope)"/>
        SELECT r.id role_id,r.role_code,r.data_scope,r.permissions,r.enabled,r.revision
        FROM `${checkedScope.recipientTable}` u JOIN `${checkedScope.recipientRoleTable}` r
          ON JSON_CONTAINS(u.role_codes,JSON_QUOTE(CONVERT(r.role_code USING utf8mb4)))=1
         AND r.role_code=CAST(CONVERT(r.role_code USING utf8mb4) AS BINARY)
        WHERE u.user_id=#{checkedCandidate.userId} ORDER BY r.role_code,r.id FOR SHARE
        </script>
        """)
    List<PeriodRole> lockVoucherRolesSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("candidate") NoticeInternalPersistenceService.VoucherCandidate candidate);

    default List<EmployeeBinding> lockVoucherEmployee(NoticeInternalWriteScope scope,
            NoticeInternalPersistenceService.VoucherCandidate candidate,com.fms.wecom.WecomNoticeBindingService.CrossVoucherSnapshot snapshot) {
        candidate.requireCurrent(scope);
        return scope.executeSql(NoticeSqlOperation.RECIPIENT_WECOM_BINDING,()->lockVoucherEmployeeSql(scope,candidate,snapshot));
    }
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column="id",javaType=Long.class,id=true),@Arg(column="user_id",javaType=Long.class),
        @Arg(column="status",javaType=Integer.class),@Arg(column="wx_qualification_unchanged",javaType=Integer.class)})
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@RECIPIENT_WECOM_BINDING)"/>
        <bind name="checkedCandidate" value="@com.fms.notice.NoticeInternalPersistenceService$VoucherCandidate@requireForSql(candidate, scope)"/>
        <bind name="checkedSnapshot" value="@com.fms.wecom.WecomNoticeBindingService$CrossVoucherSnapshot@requireForEmployeeSql(snapshot, scope, candidate)"/>
        SELECT employee.id,employee.user_id,employee.status,
               CASE WHEN employee.wx_user_id IS NOT NULL AND OCTET_LENGTH(employee.wx_user_id) &gt; 0
                 AND employee.wx_user_id REGEXP '[^[:space:]]'
                 AND EXISTS (SELECT 1 FROM identity_qualification_target qualification
                   WHERE qualification.domain_kind=UNHEX('54454E414E54') AND qualification.domain_id=#{checkedSnapshot.tenantId}
                     AND qualification.target_kind=UNHEX('454D504C4F5945455F5758') AND qualification.target_key=BINARY employee.wx_user_id
                     AND qualification.qualification_epoch=#{checkedSnapshot.tenantEpoch,jdbcType=VARBINARY}
                     AND qualification.last_qualification_change_seq &gt;= 0 AND qualification.last_qualification_change_seq &lt;= #{checkedSnapshot.tenantSequence}
                     AND qualification.coverage_state=UNHEX('4B4E4F574E')) THEN 1 ELSE 0 END AS wx_qualification_unchanged
        FROM `${checkedScope.recipientEmployeeTable}` employee
        WHERE employee.user_id=#{checkedCandidate.userId} ORDER BY employee.id LIMIT 2 FOR UPDATE
        </script>
        """)
    List<EmployeeBinding> lockVoucherEmployeeSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("candidate") NoticeInternalPersistenceService.VoucherCandidate candidate,
        @Param("snapshot") com.fms.wecom.WecomNoticeBindingService.CrossVoucherSnapshot snapshot);
    default List<RecipientFacts> findMemberFactsByUsername(NoticeInternalWriteScope scope, String username) {
        return scope.executeSql(NoticeSqlOperation.RECIPIENT_USERNAME_LOOKUP,
            () -> findMemberFactsByUsernameSql(scope, username));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, id = true),
        @Arg(column = "role_codes", javaType = String.class),
        @Arg(column = "enabled", javaType = Integer.class),
        @Arg(column = "deleted", javaType = Integer.class),
        @Arg(column = "membership_enabled", javaType = Integer.class),
        @Arg(column = "membership_deleted", javaType = Integer.class)
    })
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@RECIPIENT_USERNAME_LOOKUP)"/>
        SELECT recipient.user_id, recipient.role_codes, recipient.enabled, recipient.deleted,
               member.enabled AS membership_enabled, member.deleted AS membership_deleted
        FROM identity_tenant_member AS member
        JOIN platform_identity_user AS identity_user ON identity_user.user_id=member.user_id
        JOIN `${checkedScope.recipientTable}` AS recipient
          ON recipient.user_id=member.user_id
         AND BINARY recipient.username=BINARY member.login_username
        WHERE member.tenant_id=#{checkedScope.tenantId}
          AND BINARY recipient.username=BINARY #{username}
        LIMIT 2
        </script>
        """)
    List<RecipientFacts> findMemberFactsByUsernameSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("username") String username);

    default List<EmployeeBinding> lockEmployeeBinding(NoticeInternalWriteScope scope, long userId,
            com.fms.wecom.WecomNoticeBindingService.Snapshot snapshot) {
        return scope.executeSql(NoticeSqlOperation.RECIPIENT_WECOM_BINDING,
            () -> lockEmployeeBindingSql(scope, userId, snapshot));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "id", javaType = Long.class, id = true),
        @Arg(column = "user_id", javaType = Long.class),
        @Arg(column = "status", javaType = Integer.class),
        @Arg(column = "wx_qualification_unchanged", javaType = Integer.class)
    })
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@RECIPIENT_WECOM_BINDING)"/>
        <bind name="checkedSnapshot" value="@com.fms.wecom.WecomNoticeBindingService$Snapshot@requireForEmployeeSql(snapshot, scope, userId)"/>
        SELECT employee.id, employee.user_id, employee.status,
               CASE WHEN employee.wx_user_id IS NOT NULL AND OCTET_LENGTH(employee.wx_user_id) &gt; 0
                 AND employee.wx_user_id REGEXP '[^[:space:]]'
                 AND EXISTS (SELECT 1 FROM identity_qualification_target qualification
                   WHERE qualification.domain_kind=UNHEX('54454E414E54')
                     AND qualification.domain_id=#{checkedSnapshot.tenantId}
                     AND qualification.target_kind=UNHEX('454D504C4F5945455F5758')
                     AND qualification.target_key=BINARY employee.wx_user_id
                     AND qualification.qualification_epoch=#{checkedSnapshot.tenantEpoch,jdbcType=VARBINARY}
                     AND qualification.last_qualification_change_seq &gt;= 0
                     AND qualification.last_qualification_change_seq &lt;= #{checkedSnapshot.tenantSequence}
                     AND qualification.coverage_state=UNHEX('4B4E4F574E'))
                 THEN 1 ELSE 0 END AS wx_qualification_unchanged
        FROM `${checkedScope.recipientEmployeeTable}` employee
        WHERE employee.user_id=#{userId} ORDER BY employee.id LIMIT 2 FOR UPDATE
        </script>
        """)
    List<EmployeeBinding> lockEmployeeBindingSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("userId") long userId, @Param("snapshot") com.fms.wecom.WecomNoticeBindingService.Snapshot snapshot);

    default List<EmployeeBinding> lockPeriodEmployee(NoticeInternalWriteScope scope,
            NoticeInternalPersistenceService.PeriodCandidate candidate,
            com.fms.wecom.WecomNoticeBindingService.PeriodSnapshot snapshot) {
        candidate.requireCurrent(scope);
        return scope.executeSql(NoticeSqlOperation.RECIPIENT_WECOM_BINDING,
            () -> lockPeriodEmployeeSql(scope,candidate,snapshot));
    }
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column="id",javaType=Long.class,id=true),@Arg(column="user_id",javaType=Long.class),
        @Arg(column="status",javaType=Integer.class),@Arg(column="wx_qualification_unchanged",javaType=Integer.class)})
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@RECIPIENT_WECOM_BINDING)"/>
        <bind name="checkedCandidate" value="@com.fms.notice.NoticeInternalPersistenceService$PeriodCandidate@requireForSql(candidate, scope)"/>
        <bind name="checkedSnapshot" value="@com.fms.wecom.WecomNoticeBindingService$PeriodSnapshot@requireForEmployeeSql(snapshot, scope, candidate)"/>
        SELECT employee.id,employee.user_id,employee.status,
               CASE WHEN employee.wx_user_id IS NOT NULL AND OCTET_LENGTH(employee.wx_user_id) &gt; 0
                 AND employee.wx_user_id REGEXP '[^[:space:]]'
                 AND EXISTS (SELECT 1 FROM identity_qualification_target qualification
                   WHERE qualification.domain_kind=UNHEX('54454E414E54') AND qualification.domain_id=#{checkedSnapshot.tenantId}
                     AND qualification.target_kind=UNHEX('454D504C4F5945455F5758') AND qualification.target_key=BINARY employee.wx_user_id
                     AND qualification.qualification_epoch=#{checkedSnapshot.tenantEpoch,jdbcType=VARBINARY}
                     AND qualification.last_qualification_change_seq &gt;= 0
                     AND qualification.last_qualification_change_seq &lt;= #{checkedSnapshot.tenantSequence}
                     AND qualification.coverage_state=UNHEX('4B4E4F574E'))
                 THEN 1 ELSE 0 END AS wx_qualification_unchanged
        FROM `${checkedScope.recipientEmployeeTable}` employee
        WHERE employee.user_id=#{checkedCandidate.userId} ORDER BY employee.id LIMIT 2 FOR UPDATE
        </script>
        """)
    List<EmployeeBinding> lockPeriodEmployeeSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("candidate") NoticeInternalPersistenceService.PeriodCandidate candidate,
        @Param("snapshot") com.fms.wecom.WecomNoticeBindingService.PeriodSnapshot snapshot);

    default List<EmployeeBinding> lockClosureEmployee(NoticeInternalWriteScope scope, long userId,
            com.fms.wecom.WecomNoticeBindingService.FixedEventSnapshot snapshot) {
        if (userId <= 0) throw new IllegalArgumentException("通知接收人标识无效");
        return scope.executeSql(NoticeSqlOperation.RECIPIENT_WECOM_BINDING, () -> lockClosureEmployeeSql(scope, userId, snapshot));
    }

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column="id",javaType=Long.class,id=true),@Arg(column="user_id",javaType=Long.class),
        @Arg(column="status",javaType=Integer.class),@Arg(column="wx_qualification_unchanged",javaType=Integer.class)})
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@RECIPIENT_WECOM_BINDING)"/>
        <bind name="checkedSnapshot" value="@com.fms.wecom.WecomNoticeBindingService$FixedEventSnapshot@requireForSql(snapshot, scope)"/>
        SELECT employee.id,employee.user_id,employee.status,
               CASE WHEN employee.wx_user_id IS NOT NULL AND OCTET_LENGTH(employee.wx_user_id) &gt; 0
                 AND employee.wx_user_id REGEXP '[^[:space:]]'
                 AND EXISTS (SELECT 1 FROM identity_qualification_target qualification
                   WHERE qualification.domain_kind=UNHEX('54454E414E54') AND qualification.domain_id=#{checkedSnapshot.tenantId}
                     AND qualification.target_kind=UNHEX('454D504C4F5945455F5758') AND qualification.target_key=BINARY employee.wx_user_id
                     AND qualification.qualification_epoch=#{checkedSnapshot.tenantEpoch,jdbcType=VARBINARY}
                     AND qualification.last_qualification_change_seq BETWEEN 0 AND #{checkedSnapshot.tenantSequence}
                     AND qualification.coverage_state=UNHEX('4B4E4F574E'))
                 THEN 1 ELSE 0 END AS wx_qualification_unchanged
        FROM `${checkedScope.recipientEmployeeTable}` employee
        WHERE employee.user_id=#{userId} ORDER BY employee.id LIMIT 2 FOR UPDATE
        </script>
        """)
    List<EmployeeBinding> lockClosureEmployeeSql(@Param("scope") NoticeInternalWriteScope scope, @Param("userId") long userId,
        @Param("snapshot") com.fms.wecom.WecomNoticeBindingService.FixedEventSnapshot snapshot);

    default List<DeliveryEmployee> lockDeliveryEmployee(NoticeInternalWriteScope scope,NoticeDeliveryService.Claim claim,
            com.fms.wecom.WecomNoticeBindingService.DeliverySnapshot snapshot) {
        return scope.executeSql(NoticeSqlOperation.RECIPIENT_WECOM_BINDING,() -> lockDeliveryEmployeeSql(scope,claim,snapshot));
    }
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column="id",javaType=Long.class,id=true),@Arg(column="user_id",javaType=Long.class),
        @Arg(column="status",javaType=Integer.class),@Arg(column="wx_qualification_unchanged",javaType=Integer.class),
        @Arg(column="wx_user_id",javaType=String.class)})
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@RECIPIENT_WECOM_BINDING)"/>
        <bind name="checkedSnapshot" value="@com.fms.wecom.WecomNoticeBindingService$DeliverySnapshot@requireForEmployeeSql(snapshot, scope, claim)"/>
        SELECT employee.id,employee.user_id,employee.status,employee.wx_user_id,
               CASE WHEN employee.wx_user_id IS NOT NULL AND OCTET_LENGTH(employee.wx_user_id) &gt; 0
                 AND employee.wx_user_id REGEXP '[^[:space:]]'
                 AND EXISTS (SELECT 1 FROM identity_qualification_target qualification
                   WHERE qualification.domain_kind=UNHEX('54454E414E54')
                     AND qualification.domain_id=#{checkedSnapshot.tenantId}
                     AND qualification.target_kind=UNHEX('454D504C4F5945455F5758')
                     AND qualification.target_key=BINARY employee.wx_user_id
                     AND qualification.qualification_epoch=#{checkedSnapshot.tenantEpoch,jdbcType=VARBINARY}
                     AND qualification.last_qualification_change_seq &gt;= 0
                     AND qualification.last_qualification_change_seq &lt;= #{checkedSnapshot.tenantSequence}
                     AND qualification.coverage_state=UNHEX('4B4E4F574E'))
                 THEN 1 ELSE 0 END AS wx_qualification_unchanged
        FROM `${checkedScope.recipientEmployeeTable}` employee
        WHERE employee.user_id=#{claim.recipientUserId} ORDER BY employee.id LIMIT 2 FOR UPDATE
        </script>
        """)
    List<DeliveryEmployee> lockDeliveryEmployeeSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("claim") NoticeDeliveryService.Claim claim,@Param("snapshot") com.fms.wecom.WecomNoticeBindingService.DeliverySnapshot snapshot);

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    record DeliveryEmployee(Long employeeId,Long userId,Integer status,Integer wxQualificationUnchanged,String wxUserId) {
        @Override public String toString(){return "通知投递员工绑定事实";}
    }

    /** 查询范围仅投影稳定身份、默认选择、非敏感改密时间及可选真实平台资料状态。 */
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, id = true),
        @Arg(column = "default_tenant_code", javaType = String.class),
        @Arg(column = "password_changed_at", javaType = String.class),
        @Arg(column = "profile_user_id", javaType = Long.class),
        @Arg(column = "profile_enabled", javaType = Integer.class),
        @Arg(column = "profile_deleted", javaType = Integer.class),
        @Arg(column = "verified", javaType = Integer.class)
    })
    @Select("""
        SELECT identity_user.user_id, identity_user.default_tenant_code,
               identity_user.password_changed_at_iso AS password_changed_at,
               profile.user_id AS profile_user_id, profile.enabled AS profile_enabled,
               profile.deleted AS profile_deleted,
               CASE WHEN identity_user.user_id > 0 AND
                    (profile.user_id IS NULL OR
                     (profile.user_id=identity_user.user_id AND profile.enabled IN (0,1) AND profile.deleted IN (0,1)))
                    THEN 1 ELSE 0 END AS verified
        FROM platform_identity_user AS identity_user
        LEFT JOIN platform_identity_profile AS profile ON profile.user_id=identity_user.user_id
        ORDER BY identity_user.user_id
        """)
    List<PasswordExpirationSubject> findPasswordExpirationSubjects();

    /** 与本人平台通知使用同一公共身份主键行锁，随后再查询并重核公开事实。 */
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT user_id
        FROM platform_identity_user
        WHERE user_id=#{userId}
        LIMIT 2
        FOR UPDATE
        """)
    List<Long> lockPasswordExpirationIdentity(@Param("userId") long userId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, id = true),
        @Arg(column = "default_tenant_code", javaType = String.class),
        @Arg(column = "password_changed_at", javaType = String.class),
        @Arg(column = "profile_user_id", javaType = Long.class),
        @Arg(column = "profile_enabled", javaType = Integer.class),
        @Arg(column = "profile_deleted", javaType = Integer.class),
        @Arg(column = "verified", javaType = Integer.class)
    })
    @Select("""
        SELECT identity_user.user_id, identity_user.default_tenant_code,
               identity_user.password_changed_at_iso AS password_changed_at,
               profile.user_id AS profile_user_id, profile.enabled AS profile_enabled,
               profile.deleted AS profile_deleted,
               CASE WHEN identity_user.user_id > 0 AND
                    (profile.user_id IS NULL OR
                     (profile.user_id=identity_user.user_id AND profile.enabled IN (0,1) AND profile.deleted IN (0,1)))
                    THEN 1 ELSE 0 END AS verified
        FROM platform_identity_user AS identity_user
        LEFT JOIN platform_identity_profile AS profile ON profile.user_id=identity_user.user_id
        WHERE identity_user.user_id=#{userId}
        LIMIT 2 FOR SHARE
        """)
    List<PasswordExpirationSubject> findPasswordExpirationSubject(@Param("userId") long userId);

    record RecipientFacts(Long userId, String roleCodes, Integer enabled, Integer deleted,
        Integer membershipEnabled, Integer membershipDeleted) { }

    record EmployeeBinding(Long employeeId, Long userId, Integer status, Integer wxQualificationUnchanged) {
        @Override public String toString() { return "通知员工绑定事实"; }
    }

    record PasswordExpirationSubject(Long userId, String defaultTenantCode, String passwordChangedAt,
        Long profileUserId, Integer profileEnabled, Integer profileDeleted, Integer verified) { }
}
