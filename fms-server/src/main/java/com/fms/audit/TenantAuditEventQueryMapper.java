package com.fms.audit;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.tenant.TenantCodeValidator;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.type.ByteArrayTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LongTypeHandler;
import org.apache.ibatis.type.StringTypeHandler;

/** 固定审计查询与本人导出追加；企业表名只接受专用私有证明。 */
@Mapper
interface TenantAuditEventQueryMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT action_type AS action, operator_username AS operatorUsername, operator_real_name AS operatorRealName,
               operator_user_id AS operatorUserId,
               after_snapshot AS afterSnapshot, occurred_at_iso AS occurredAtIso
        FROM `${scope.auditTable}`
        WHERE BINARY tenant_code=BINARY #{scope.ownerCode} AND BINARY module_code=BINARY '13'
          AND BINARY target_type=BINARY '跨企业授权' AND BINARY target_code=BINARY #{scope.authorizationId}
          AND BINARY action_type IN ('新建跨企业授权','重新授权跨企业','编辑跨企业授权','撤销跨企业授权','跨企业授权到期',
                                     '企业生命周期关闭跨企业授权')
        ORDER BY occurred_at_iso DESC,event_id DESC
        """)
    List<CrossRelationEvent> selectCrossRelationHistory(@Param("scope") AuditService.CrossRelationQuery scope);

    record CrossRelationEvent(String action, String operatorUsername, String operatorRealName, Long operatorUserId,
        String afterSnapshot, String occurredAtIso) { }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checkedProof" value="@com.fms.audit.TenantAuditEventQueryMapper$Guard@requireHome(proof)"/>
        SELECT event_id AS eventId, tenant_code AS tenantCode, action_type AS action, target_type AS targetType,
               target_code AS targetCode, before_snapshot AS beforeSnapshot, after_snapshot AS afterSnapshot,
               operator_username AS operatorUsername, operator_real_name AS operatorRealName,
               cross_tenant AS crossTenant, source_tenant_code AS sourceTenantCode, module_code AS moduleCode,
               change_summary AS changeSummary, occurred_at_iso AS occurredAtIso,
               event_schema_version AS eventSchemaVersion, actor_kind AS actorKind,
               operator_user_id AS operatorUserId, tenant_name AS tenantName, client_ip AS clientIp
        FROM `${checkedProof.auditTable}`
        WHERE BINARY tenant_code = BINARY #{proof.tenantCode,jdbcType=VARCHAR}
          AND occurred_at_iso &gt;= #{criteria.fromIso,jdbcType=VARCHAR}
          AND occurred_at_iso &lt;= #{criteria.toIso,jdbcType=VARCHAR}
          AND (#{criteria.operator,jdbcType=VARCHAR} = ''
               OR LOCATE(BINARY #{criteria.operator,jdbcType=VARCHAR}, BINARY COALESCE(operator_real_name,'')) &gt; 0
               OR LOCATE(BINARY #{criteria.operator,jdbcType=VARCHAR}, BINARY COALESCE(operator_username,'')) &gt; 0)
          AND (#{criteria.module,jdbcType=VARCHAR} = ''
               OR LOCATE(BINARY #{criteria.module,jdbcType=VARCHAR}, BINARY module_code) &gt; 0
               <if test="!criteria.moduleAliases.empty">
                 OR BINARY module_code IN <foreach collection="criteria.moduleAliases" item="alias" open="(" close=")" separator=",">BINARY #{alias}</foreach>
               </if>)
          AND (#{criteria.action,jdbcType=VARCHAR} = ''
               OR LOCATE(BINARY #{criteria.action,jdbcType=VARCHAR}, BINARY action_type) &gt; 0
               <if test="!criteria.actionAliases.empty">
                 OR BINARY action_type IN <foreach collection="criteria.actionAliases" item="alias" open="(" close=")" separator=",">BINARY #{alias}</foreach>
               </if>)
          AND (#{criteria.keyword,jdbcType=VARCHAR} = ''
               OR LOCATE(BINARY #{criteria.keyword,jdbcType=VARCHAR}, BINARY target_code) &gt; 0
               OR LOCATE(BINARY #{criteria.keyword,jdbcType=VARCHAR}, BINARY change_summary) &gt; 0)
          AND (OCTET_LENGTH(#{criteria.ip,jdbcType=VARCHAR}) = 0 OR BINARY client_ip = BINARY #{criteria.ip,jdbcType=VARCHAR})
          AND (#{checkedProof.restrictedUserId,jdbcType=BIGINT} IS NULL OR
               (operator_user_id = #{checkedProof.restrictedUserId,jdbcType=BIGINT} AND BINARY actor_kind=BINARY 'USER' AND cross_tenant=0))
          AND (#{criteria.userId,jdbcType=BIGINT} IS NULL OR operator_user_id = #{criteria.userId,jdbcType=BIGINT})
          AND (#{criteria.eventId,jdbcType=BIGINT} IS NULL OR event_id = #{criteria.eventId,jdbcType=BIGINT})
          AND (#{criteria.archivePart} = 'ALL'
               OR (#{criteria.archivePart} = 'ONLINE' AND occurred_at_iso &gt;= #{criteria.cutoffIso,jdbcType=VARCHAR})
               OR (#{criteria.archivePart} = 'ARCHIVED' AND occurred_at_iso &lt; #{criteria.cutoffIso,jdbcType=VARCHAR}))
          <if test="criteria.cursorTime != null">
            AND (occurred_at_iso &lt; #{criteria.cursorTime} OR (occurred_at_iso=#{criteria.cursorTime} AND event_id &lt; #{criteria.cursorId}))
          </if>
        ORDER BY occurred_at_iso DESC, event_id DESC
        <if test="criteria.paged">LIMIT 200</if>
        </script>
        """)
    List<EventRow> selectHome(@Param("proof") AuditService.QueryProof proof,
        @Param("criteria") Criteria criteria);

    /** 只取本企业真实密码会话登出；不读取公共未知账号原文。 */
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "event_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "operator_user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "operator_username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "subject_user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "subject_username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "target_code", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "before_state", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "after_state", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "change_summary", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "occurred_at_iso", javaType = String.class, jdbcType = JdbcType.CHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "client_ip", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class)
    })
    @Select("""
        <script>
        <bind name="checkedProof" value="@com.fms.audit.TenantAuditEventQueryMapper$Guard@requireHome(proof)"/>
        SELECT event_id,operator_user_id,operator_username,subject_user_id,subject_username,target_code,
               before_state,after_state,change_summary,occurred_at_iso,client_ip
        FROM platform_identity_audit
        WHERE BINARY actor_kind = BINARY 'TENANT_USER'
          AND BINARY target_type = BINARY 'TENANT_USER'
          AND target_code = #{checkedProof.tenantCodeBytes,jdbcType=VARBINARY,typeHandler=org.apache.ibatis.type.ByteArrayTypeHandler}
          AND BINARY module_code = BINARY 'auth'
          AND BINARY action_type = BINARY 'AUTH_LOGOUT'
          AND operator_real_name IS NULL AND attempted_username IS NULL
          AND occurred_at_iso &gt;= #{criteria.fromIso,jdbcType=VARCHAR}
          AND occurred_at_iso &lt;= #{criteria.toIso,jdbcType=VARCHAR}
          AND (#{criteria.operator,jdbcType=VARCHAR} = ''
               OR LOCATE(BINARY #{criteria.operator,jdbcType=VARCHAR}, COALESCE(operator_username,X'')) &gt; 0)
          AND (#{criteria.module,jdbcType=VARCHAR} = ''
               OR LOCATE(BINARY #{criteria.module,jdbcType=VARCHAR}, BINARY 'auth') &gt; 0
               <if test="!criteria.moduleAliases.empty">
                 OR BINARY 'auth' IN <foreach collection="criteria.moduleAliases" item="alias" open="(" close=")" separator=",">BINARY #{alias}</foreach>
               </if>)
          AND (#{criteria.action,jdbcType=VARCHAR} = ''
               OR LOCATE(BINARY #{criteria.action,jdbcType=VARCHAR}, BINARY 'AUTH_LOGOUT') &gt; 0
               OR LOCATE(BINARY #{criteria.action,jdbcType=VARCHAR}, BINARY '登出') &gt; 0
               <if test="!criteria.actionAliases.empty">
                 OR BINARY 'AUTH_LOGOUT' IN <foreach collection="criteria.actionAliases" item="alias" open="(" close=")" separator=",">BINARY #{alias}</foreach>
               </if>)
          AND (#{criteria.keyword,jdbcType=VARCHAR} = ''
               OR LOCATE(BINARY #{criteria.keyword,jdbcType=VARCHAR}, target_code) &gt; 0
               OR LOCATE(BINARY #{criteria.keyword,jdbcType=VARCHAR}, BINARY change_summary) &gt; 0)
          AND (OCTET_LENGTH(#{criteria.ip,jdbcType=VARCHAR}) = 0 OR BINARY client_ip = BINARY #{criteria.ip,jdbcType=VARCHAR})
          AND (#{checkedProof.restrictedUserId,jdbcType=BIGINT} IS NULL OR operator_user_id = #{checkedProof.restrictedUserId,jdbcType=BIGINT})
          AND (#{criteria.userId,jdbcType=BIGINT} IS NULL OR operator_user_id = #{criteria.userId,jdbcType=BIGINT})
          AND (#{criteria.eventId,jdbcType=BIGINT} IS NULL OR event_id = #{criteria.eventId,jdbcType=BIGINT})
          <if test="criteria.cursorTime != null">
            AND (occurred_at_iso &lt; #{criteria.cursorTime} OR (occurred_at_iso=#{criteria.cursorTime} AND event_id &lt; #{criteria.cursorId}))
          </if>
        ORDER BY occurred_at_iso DESC, event_id DESC
        <if test="criteria.paged">LIMIT 200</if>
        </script>
        """)
    List<IdentityLogoutRow> selectHomeIdentityLogout(@Param("proof") AuditService.QueryProof proof,
        @Param("criteria") Criteria criteria);

    /** 只取当前home企业已核认证域的登录组合；未知账号原文始终不进入结果。 */
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "event_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "actor_kind", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "action_type", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "target_type", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "operator_user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "operator_username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "subject_user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "subject_username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "target_code", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "before_state", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "after_state", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "change_summary", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "occurred_at_iso", javaType = String.class, jdbcType = JdbcType.CHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "client_ip", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class)
    })
    @Select("""
        <script>
        <bind name="checkedProof" value="@com.fms.audit.TenantAuditEventQueryMapper$Guard@requireHome(proof)"/>
        SELECT event_id,actor_kind,action_type,target_type,operator_user_id,operator_username,
               subject_user_id,subject_username,target_code,before_state,after_state,change_summary,occurred_at_iso,client_ip
        FROM platform_identity_audit
        WHERE target_code = #{checkedProof.tenantCodeBytes,jdbcType=VARBINARY,typeHandler=org.apache.ibatis.type.ByteArrayTypeHandler}
          AND BINARY module_code = BINARY 'auth' AND operator_real_name IS NULL
          AND (
            (BINARY actor_kind = BINARY 'TENANT_USER' AND BINARY action_type = BINARY 'AUTH_LOGIN_SUCCESS'
             AND BINARY target_type = BINARY 'TENANT_USER' AND attempted_username IS NULL)
            OR (BINARY actor_kind = BINARY 'AUTHENTICATION_ATTEMPT'
             AND BINARY action_type = BINARY 'AUTH_LOGIN_FAILURE'
             AND BINARY target_type = BINARY 'TENANT_USER' AND attempted_username IS NULL)
            OR (BINARY actor_kind = BINARY 'AUTHENTICATION_ATTEMPT'
             AND BINARY action_type = BINARY 'AUTH_LOGIN_FAILURE'
             AND BINARY target_type = BINARY 'UNKNOWN_TENANT_ACCOUNT' AND attempted_username IS NOT NULL)
          )
          AND occurred_at_iso &gt;= #{criteria.fromIso,jdbcType=VARCHAR}
          AND occurred_at_iso &lt;= #{criteria.toIso,jdbcType=VARCHAR}
          AND (#{criteria.operator,jdbcType=VARCHAR} = ''
               OR LOCATE(BINARY #{criteria.operator,jdbcType=VARCHAR}, COALESCE(operator_username,X'')) &gt; 0)
          AND (#{criteria.module,jdbcType=VARCHAR} = ''
               OR LOCATE(BINARY #{criteria.module,jdbcType=VARCHAR}, BINARY 'auth') &gt; 0
               <if test="!criteria.moduleAliases.empty">
                 OR BINARY 'auth' IN <foreach collection="criteria.moduleAliases" item="alias" open="(" close=")" separator=",">BINARY #{alias}</foreach>
               </if>)
          AND (#{criteria.action,jdbcType=VARCHAR} = ''
               OR LOCATE(BINARY #{criteria.action,jdbcType=VARCHAR}, BINARY action_type) &gt; 0
               OR LOCATE(BINARY #{criteria.action,jdbcType=VARCHAR}, BINARY change_summary) &gt; 0
               <if test="!criteria.actionAliases.empty">
                 OR BINARY action_type IN <foreach collection="criteria.actionAliases" item="alias" open="(" close=")" separator=",">BINARY #{alias}</foreach>
               </if>)
          AND (#{criteria.keyword,jdbcType=VARCHAR} = ''
               OR LOCATE(BINARY #{criteria.keyword,jdbcType=VARCHAR}, target_code) &gt; 0
               OR LOCATE(BINARY #{criteria.keyword,jdbcType=VARCHAR}, BINARY change_summary) &gt; 0)
          AND (OCTET_LENGTH(#{criteria.ip,jdbcType=VARCHAR}) = 0 OR BINARY client_ip = BINARY #{criteria.ip,jdbcType=VARCHAR})
          AND (#{checkedProof.restrictedUserId,jdbcType=BIGINT} IS NULL OR operator_user_id = #{checkedProof.restrictedUserId,jdbcType=BIGINT})
          AND (#{criteria.userId,jdbcType=BIGINT} IS NULL OR operator_user_id = #{criteria.userId,jdbcType=BIGINT})
          AND (#{criteria.eventId,jdbcType=BIGINT} IS NULL OR event_id = #{criteria.eventId,jdbcType=BIGINT})
          <if test="criteria.cursorTime != null">
            AND (occurred_at_iso &lt; #{criteria.cursorTime} OR (occurred_at_iso=#{criteria.cursorTime} AND event_id &lt; #{criteria.cursorId}))
          </if>
        ORDER BY occurred_at_iso DESC, event_id DESC
        <if test="criteria.paged">LIMIT 200</if>
        </script>
        """)
    List<IdentityLoginRow> selectHomeIdentityLogin(@Param("proof") AuditService.QueryProof proof,
        @Param("criteria") Criteria criteria);
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checkedProof" value="@com.fms.audit.TenantAuditEventQueryMapper$Guard@requireCross(proof)"/>
        SELECT event_id AS eventId, tenant_code AS tenantCode, action_type AS action, target_type AS targetType,
               target_code AS targetCode, before_snapshot AS beforeSnapshot, after_snapshot AS afterSnapshot,
               operator_username AS operatorUsername, operator_real_name AS operatorRealName,
               cross_tenant AS crossTenant, source_tenant_code AS sourceTenantCode, module_code AS moduleCode,
               change_summary AS changeSummary, occurred_at_iso AS occurredAtIso,
               event_schema_version AS eventSchemaVersion, actor_kind AS actorKind,
               operator_user_id AS operatorUserId, tenant_name AS tenantName, client_ip AS clientIp
        FROM `${checkedProof.auditQueryTable}`
        WHERE BINARY tenant_code = BINARY #{proof.auditTenantCode,jdbcType=VARCHAR}
          AND occurred_at_iso &gt;= #{criteria.fromIso,jdbcType=VARCHAR}
          AND occurred_at_iso &lt;= #{criteria.toIso,jdbcType=VARCHAR}
          AND (#{criteria.operator,jdbcType=VARCHAR} = ''
               OR LOCATE(BINARY #{criteria.operator,jdbcType=VARCHAR}, BINARY COALESCE(operator_real_name,'')) &gt; 0
               OR LOCATE(BINARY #{criteria.operator,jdbcType=VARCHAR}, BINARY COALESCE(operator_username,'')) &gt; 0)
          AND (#{criteria.module,jdbcType=VARCHAR} = ''
               OR LOCATE(BINARY #{criteria.module,jdbcType=VARCHAR}, BINARY module_code) &gt; 0
               <if test="!criteria.moduleAliases.empty">
                 OR BINARY module_code IN <foreach collection="criteria.moduleAliases" item="alias" open="(" close=")" separator=",">BINARY #{alias}</foreach>
               </if>)
          AND (#{criteria.action,jdbcType=VARCHAR} = ''
               OR LOCATE(BINARY #{criteria.action,jdbcType=VARCHAR}, BINARY action_type) &gt; 0
               <if test="!criteria.actionAliases.empty">
                 OR BINARY action_type IN <foreach collection="criteria.actionAliases" item="alias" open="(" close=")" separator=",">BINARY #{alias}</foreach>
               </if>)
          AND (#{criteria.keyword,jdbcType=VARCHAR} = ''
               OR LOCATE(BINARY #{criteria.keyword,jdbcType=VARCHAR}, BINARY target_code) &gt; 0
               OR LOCATE(BINARY #{criteria.keyword,jdbcType=VARCHAR}, BINARY change_summary) &gt; 0)
          AND (OCTET_LENGTH(#{criteria.ip,jdbcType=VARCHAR}) = 0 OR BINARY client_ip = BINARY #{criteria.ip,jdbcType=VARCHAR})
          AND (#{criteria.userId,jdbcType=BIGINT} IS NULL OR operator_user_id = #{criteria.userId,jdbcType=BIGINT})
          AND (#{criteria.eventId,jdbcType=BIGINT} IS NULL OR event_id = #{criteria.eventId,jdbcType=BIGINT})
          AND (#{criteria.archivePart} = 'ALL'
               OR (#{criteria.archivePart} = 'ONLINE' AND occurred_at_iso &gt;= #{criteria.cutoffIso,jdbcType=VARCHAR})
               OR (#{criteria.archivePart} = 'ARCHIVED' AND occurred_at_iso &lt; #{criteria.cutoffIso,jdbcType=VARCHAR}))
          <if test="criteria.cursorTime != null">
            AND (occurred_at_iso &lt; #{criteria.cursorTime} OR (occurred_at_iso=#{criteria.cursorTime} AND event_id &lt; #{criteria.cursorId}))
          </if>
        ORDER BY occurred_at_iso DESC, event_id DESC
        <if test="criteria.paged">LIMIT 200</if>
        </script>
        """)
    List<EventRow> selectCross(@Param("proof") CrossTenantBusinessReadAuditService.Proof proof,
        @Param("criteria") Criteria criteria);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checkedProof\" value=\"@com.fms.audit.TenantAuditEventQueryMapper$Guard@requireHomeReadAllocation(proof)\"/> SELECT UUID_SHORT()</script>")
    BigInteger allocateHomeReadId(@Param("proof") AuditService.HomeReadProof proof);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checkedProof" value="@com.fms.audit.TenantAuditEventQueryMapper$Guard@requireHomeReadLock(proof)"/>
        SELECT guard_id FROM `${checkedProof.auditIdentityGuardTable}` ORDER BY guard_id FOR UPDATE
        </script>
        """)
    List<Integer> lockHomeReadIdentity(@Param("proof") AuditService.HomeReadProof proof);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedProof" value="@com.fms.audit.TenantAuditEventQueryMapper$Guard@requireHomeReadAppend(proof,row)"/>
        INSERT INTO `${checkedProof.auditTable}`
            (event_id,event_schema_version,tenant_code,tenant_name,actor_kind,operator_user_id,operator_username,operator_real_name,
             client_ip,module_code,action_type,target_type,target_code,change_summary,before_snapshot,after_snapshot,
             cross_tenant,source_tenant_code,occurred_at_iso)
        VALUES (#{row.eventId,jdbcType=BIGINT},1,#{row.tenantCode,jdbcType=VARCHAR},#{row.tenantName,jdbcType=VARCHAR},
            #{row.actorKind,jdbcType=VARCHAR},#{row.operatorUserId,jdbcType=BIGINT},#{row.operatorUsername,jdbcType=VARCHAR},
            #{row.operatorRealName,jdbcType=VARCHAR},#{row.clientIp,jdbcType=VARCHAR},#{row.moduleCode,jdbcType=VARCHAR},
            #{row.actionType,jdbcType=VARCHAR},#{row.targetType,jdbcType=VARCHAR},#{row.targetCode,jdbcType=VARCHAR},
            #{row.changeSummary,jdbcType=VARCHAR},#{row.beforeSnapshot,jdbcType=VARCHAR},#{row.afterSnapshot,jdbcType=VARCHAR},
            #{row.crossTenant,jdbcType=TINYINT},#{row.sourceTenantCode,jdbcType=VARCHAR},#{row.occurredAtIso,jdbcType=VARCHAR})
        </script>
        """)
    int appendHomeRead(@Param("proof") AuditService.HomeReadProof proof, @Param("row") TenantAuditEventRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checkedProof\" value=\"@com.fms.audit.TenantAuditEventQueryMapper$Guard@requireExportAllocation(proof)\"/> SELECT UUID_SHORT()</script>")
    BigInteger allocateExportId(@Param("proof") AuditService.ExportProof proof);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checkedProof" value="@com.fms.audit.TenantAuditEventQueryMapper$Guard@requireExportLock(proof)"/>
        SELECT guard_id FROM `${checkedProof.auditIdentityGuardTable}` ORDER BY guard_id FOR UPDATE
        </script>
        """)
    List<Integer> lockExportIdentity(@Param("proof") AuditService.ExportProof proof);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedProof" value="@com.fms.audit.TenantAuditEventQueryMapper$Guard@requireExportAppend(proof,row)"/>
        INSERT INTO `${checkedProof.auditTable}`
            (event_id,event_schema_version,tenant_code,tenant_name,actor_kind,operator_user_id,operator_username,operator_real_name,
             client_ip,module_code,action_type,target_type,target_code,change_summary,before_snapshot,after_snapshot,
             cross_tenant,source_tenant_code,occurred_at_iso)
        VALUES (#{row.eventId,jdbcType=BIGINT},1,#{row.tenantCode,jdbcType=VARCHAR},#{row.tenantName,jdbcType=VARCHAR},
            #{row.actorKind,jdbcType=VARCHAR},#{row.operatorUserId,jdbcType=BIGINT},#{row.operatorUsername,jdbcType=VARCHAR},
            #{row.operatorRealName,jdbcType=VARCHAR},#{row.clientIp,jdbcType=VARCHAR},#{row.moduleCode,jdbcType=VARCHAR},
            #{row.actionType,jdbcType=VARCHAR},#{row.targetType,jdbcType=VARCHAR},#{row.targetCode,jdbcType=VARCHAR},
            #{row.changeSummary,jdbcType=VARCHAR},#{row.beforeSnapshot,jdbcType=VARCHAR},#{row.afterSnapshot,jdbcType=VARCHAR},
            #{row.crossTenant,jdbcType=TINYINT},#{row.sourceTenantCode,jdbcType=VARCHAR},#{row.occurredAtIso,jdbcType=VARCHAR})
        </script>
        """)
    int appendExport(@Param("proof") AuditService.ExportProof proof,
        @Param("row") TenantAuditEventRow row);

    enum ArchivePart { ALL, ONLINE, ARCHIVED }

    record Criteria(String fromIso, String toIso, String cutoffIso, ArchivePart archivePart,
        String operator, String module, String action, String keyword, Long eventId, Long userId, String ip,
        boolean paged, String cursorTime, Long cursorId) {
        Criteria(String fromIso,String toIso,String cutoffIso,ArchivePart archivePart,String operator,String module,
            String action,String keyword,Long eventId,Long userId,String ip) {
            this(fromIso,toIso,cutoffIso,archivePart,operator,module,action,keyword,eventId,userId,ip,false,null,null);
        }
        Criteria pageAfter(AuditEvent last) {
            return new Criteria(fromIso,toIso,cutoffIso,archivePart,operator,module,action,keyword,eventId,userId,ip,true,
                last == null ? null : last.occurredAtIso(),last == null ? null : last.eventId());
        }
        Criteria(String fromIso, String toIso, String cutoffIso, ArchivePart archivePart,
            String operator, String module, String action, String keyword, Long eventId) {
            this(fromIso, toIso, cutoffIso, archivePart, operator, module, action, keyword, eventId, null, "");
        }
        public Criteria {
            if (fromIso == null || toIso == null || cutoffIso == null || archivePart == null
                || operator == null || module == null || action == null || keyword == null) {
                throw new IllegalArgumentException("审计查询条件不完整");
            }
        }

        boolean matches(AuditEvent event) {
            var facts = event.readFacts();
            if (facts == null) throw new IllegalStateException("审计字段事实缺失");
            return event.occurredAtIso().compareTo(fromIso) >= 0 && event.occurredAtIso().compareTo(toIso) <= 0
                && (eventId == null || event.eventId() == eventId)
                && (userId == null || userId.equals(facts.userId())) && (ip.isEmpty() || ip.equals(facts.ip()))
                && (operator.isEmpty() || contains(event.operator(),operator) || contains(facts.username(),operator))
                && (module.isEmpty() || contains(event.moduleCode(),module) || getModuleAliases().contains(event.moduleCode()))
                && (action.isEmpty() || contains(event.action(),action) || AuditLogView.actionName(event.action()).contains(action))
                && (keyword.isEmpty() || contains(event.targetCode(),keyword) || contains(event.changeSummary(),keyword));
        }
        private static boolean contains(String value, String text) { return value != null && value.contains(text); }

        public List<String> getActionAliases() { return AuditLogView.actionAliases(action); }

        public List<String> getModuleAliases() { return AuditLogView.moduleAliases(module); }

        Criteria withArchivePart(ArchivePart part) {
            return new Criteria(fromIso, toIso, cutoffIso, part, operator, module, action, keyword, eventId, userId, ip);
        }

        Criteria forEvent(long id) {
            return new Criteria("0001-01-01T00:00:00Z", "9999-12-31T23:59:59Z", cutoffIso,
                ArchivePart.ALL, "", "", "", "", id);
        }
    }

    record IdentityLoginRow(Long eventId, String actorKind, String actionType, String targetType,
        Long operatorUserId, byte[] operatorUsername, Long subjectUserId, byte[] subjectUsername,
        byte[] targetCode, String beforeState, String afterState, String changeSummary, String occurredAtIso, String clientIp) {
        private static final ObjectMapper JSON = new ObjectMapper(
            new JsonFactory().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION))
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

        AuditEvent toAuditEvent(AuditService.QueryProof proof) {
            if (proof == null || eventId == null || eventId <= 0
                || !Arrays.equals(targetCode, proof.getTenantCodeBytes()) || occurredAtIso == null) {
                throw new IllegalStateException("企业登录审计事实无效");
            }
            boolean success = "TENANT_USER".equals(actorKind) && "AUTH_LOGIN_SUCCESS".equals(actionType)
                && "TENANT_USER".equals(targetType);
            boolean knownFailure = "AUTHENTICATION_ATTEMPT".equals(actorKind)
                && "AUTH_LOGIN_FAILURE".equals(actionType) && "TENANT_USER".equals(targetType);
            boolean unknownFailure = "AUTHENTICATION_ATTEMPT".equals(actorKind)
                && "AUTH_LOGIN_FAILURE".equals(actionType) && "UNKNOWN_TENANT_ACCOUNT".equals(targetType);
            if (!success && !knownFailure && !unknownFailure) {
                throw new IllegalStateException("企业登录审计主体组合无效");
            }
            if (success) {
                if (operatorUserId == null || operatorUserId <= 0 || !operatorUserId.equals(subjectUserId)
                    || !Arrays.equals(operatorUsername, subjectUsername) || !"登录成功".equals(changeSummary)) {
                    throw new IllegalStateException("企业登录成功主体事实无效");
                }
            } else if (operatorUserId != null || operatorUsername != null
                || (knownFailure && (subjectUserId == null || subjectUserId <= 0 || !"登录失败".equals(changeSummary)))
                || (unknownFailure && (subjectUserId != null || subjectUsername != null
                    || !"未知账号登录失败".equals(changeSummary)))) {
                throw new IllegalStateException("企业登录失败主体事实无效");
            }
            String operator = decodeUsername(operatorUsername);
            decodeUsername(subjectUsername);
            JsonNode before = parseState(beforeState);
            JsonNode after = parseState(afterState);
            int beforeSize = stateKind(before);
            int afterSize = stateKind(after);
            if (beforeSize != afterSize || unknownFailure && beforeSize != 0
                || knownFailure && beforeSize != 4) {
                throw new IllegalStateException("企业登录审计状态不匹配");
            }
            Instant occurredAt;
            try { occurredAt = Instant.parse(occurredAtIso); }
            catch (RuntimeException invalid) { throw new IllegalStateException("企业登录审计时刻无效"); }
            if (!occurredAt.toString().equals(occurredAtIso) || occurredAtIso.length() != 20) {
                throw new IllegalStateException("企业登录审计时刻无效");
            }
            String tenant = proof.getTenantCode();
            return new AuditEvent(eventId, tenant, actionType, targetType, tenant, before.toString(), after.toString(),
                operator, false, null, occurredAt.atZone(ZoneId.systemDefault()).toLocalDateTime(),
                "auth", changeSummary, occurredAtIso)
                .withReadFacts(new AuditEvent.ReadFacts(actorKind, operatorUserId, operator, null, clientIp, null));
        }

        private static JsonNode parseState(String value) {
            try {
                JsonNode result = JSON.readTree(value);
                if (result != null && result.isObject()) return result;
            } catch (java.io.IOException | IllegalArgumentException invalid) {
                // 原文不回显。
            }
            throw new IllegalStateException("企业登录审计状态无效");
        }

        private static int stateKind(JsonNode state) {
            if (state.size() == 0) return 0;
            JsonNode count = state.path("loginFailCount");
            if (state.size() != 4 || !state.path("enabled").isBoolean() || !state.path("deleted").isBoolean()
                || !state.path("locked").isBoolean() || !count.isIntegralNumber()
                || !count.canConvertToInt() || count.intValue() < 0) {
                throw new IllegalStateException("企业登录审计状态白名单无效");
            }
            return 4;
        }

        private static String decodeUsername(byte[] value) {
            if (value == null) return null;
            if (value.length > 256) throw new IllegalStateException("企业登录审计主体无效");
            try { return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(value)).toString(); }
            catch (CharacterCodingException invalid) { throw new IllegalStateException("企业登录审计主体无效"); }
        }
    }
    record IdentityLogoutRow(Long eventId, Long operatorUserId, byte[] operatorUsername, Long subjectUserId,
        byte[] subjectUsername, byte[] targetCode, String beforeState, String afterState,
        String changeSummary, String occurredAtIso, String clientIp) {
        private static final ObjectMapper JSON = new ObjectMapper(
            new JsonFactory().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION))
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

        AuditEvent toAuditEvent(AuditService.QueryProof proof) {
            if (proof == null || eventId == null || eventId <= 0 || operatorUserId == null || operatorUserId <= 0
                || !operatorUserId.equals(subjectUserId) || !Arrays.equals(operatorUsername, subjectUsername)
                || !Arrays.equals(targetCode, proof.getTenantCodeBytes())
                || !"退出当前设备会话成功".equals(changeSummary)
                || !stateIs(beforeState, false) || !stateIs(afterState, true) || occurredAtIso == null) {
                throw new IllegalStateException("企业登出审计事实无效");
            }
            String operator = decodeUsername(operatorUsername);
            Instant occurredAt;
            try { occurredAt = Instant.parse(occurredAtIso); }
            catch (RuntimeException invalid) { throw new IllegalStateException("企业登出审计时刻无效"); }
            if (!occurredAt.toString().equals(occurredAtIso)) {
                throw new IllegalStateException("企业登出审计时刻无效");
            }
            String tenant = proof.getTenantCode();
            return new AuditEvent(eventId, tenant, "AUTH_LOGOUT", "TENANT_USER", tenant,
                "{\"session_revoked\":false}", "{\"session_revoked\":true}", operator, false, null,
                occurredAt.atZone(ZoneId.systemDefault()).toLocalDateTime(), "auth", changeSummary, occurredAtIso)
                .withReadFacts(new AuditEvent.ReadFacts("TENANT_USER", operatorUserId, operator, null, clientIp, null));
        }

        private static boolean stateIs(String value, boolean expected) {
            if (value == null) return false;
            try {
                JsonNode node = JSON.readTree(value);
                return node != null && node.isObject() && node.size() == 1
                    && node.path("session_revoked").isBoolean()
                    && node.path("session_revoked").booleanValue() == expected;
            } catch (java.io.IOException invalid) {
                return false;
            }
        }

        private static String decodeUsername(byte[] value) {
            if (value == null) return null;
            if (value.length > 256) throw new IllegalStateException("企业登出审计主体无效");
            try { return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(value)).toString(); }
            catch (CharacterCodingException invalid) { throw new IllegalStateException("企业登出审计主体无效"); }
        }
    }

    record EventRow(Long eventId, String tenantCode, String action, String targetType, String targetCode,
        String beforeSnapshot, String afterSnapshot, String operatorUsername, String operatorRealName,
        Integer crossTenant, String sourceTenantCode, String moduleCode, String changeSummary,
        String occurredAtIso, Integer eventSchemaVersion, String actorKind, Long operatorUserId,
        String tenantName, String clientIp) {
        @org.apache.ibatis.annotations.AutomapConstructor
        public EventRow { }

        EventRow(Long eventId, String tenantCode, String action, String targetType, String targetCode,
            String beforeSnapshot, String afterSnapshot, String operatorUsername, String operatorRealName,
            Integer crossTenant, String sourceTenantCode, String moduleCode, String changeSummary,
            String occurredAtIso, Integer eventSchemaVersion) {
            this(eventId, tenantCode, action, targetType, targetCode, beforeSnapshot, afterSnapshot, operatorUsername,
                operatorRealName, crossTenant, sourceTenantCode, moduleCode, changeSummary, occurredAtIso,
                eventSchemaVersion, null, null, null, null);
        }
        AuditEvent toAuditEvent() {
            if (eventSchemaVersion == null || (eventSchemaVersion != 0 && eventSchemaVersion != 1)) {
                throw new IllegalStateException("审计事件版本缺失或不可解释");
            }
            if (eventId == null || eventId <= 0 || tenantCode == null || action == null || action.isBlank()
                || targetType == null || targetType.isBlank() || targetCode == null || targetCode.isBlank()
                || beforeSnapshot == null || afterSnapshot == null || operatorUsername == null || operatorUsername.isBlank()
                || crossTenant == null || moduleCode == null || moduleCode.isBlank()
                || changeSummary == null || changeSummary.isBlank() || occurredAtIso == null) {
                throw new IllegalStateException("审计原行缺少必需字段");
            }
            if (crossTenant != 0 && crossTenant != 1) throw new IllegalStateException("审计原行跨企业标志无效");
            TenantCodeValidator.requireValid(tenantCode);
            if (crossTenant == 0 && sourceTenantCode != null) throw new IllegalStateException("审计原行来源企业无效");
            if (crossTenant == 1) {
                TenantCodeValidator.requireValid(sourceTenantCode);
                if (tenantCode.equalsIgnoreCase(sourceTenantCode)) throw new IllegalStateException("审计原行来源企业无效");
            }
            if (eventSchemaVersion == 1) {
                try {
                    TenantAuditEventRow.requireJsonObject(beforeSnapshot);
                    TenantAuditEventRow.requireJsonObject(afterSnapshot);
                } catch (IllegalArgumentException invalid) {
                    // 不回显原始快照；无法按当前版本解释时，整次读取保持失败。
                    throw new IllegalStateException("审计事件事实不符合当前版本");
                }
            }
            Instant occurredAt = Instant.parse(occurredAtIso);
            if (!occurredAt.toString().equals(occurredAtIso)) throw new IllegalStateException("审计原行时刻无效");
            return new AuditEvent(eventId, tenantCode, action, targetType, targetCode, beforeSnapshot,
                afterSnapshot, operatorRealName == null || operatorRealName.isBlank()
                    ? operatorUsername : operatorRealName,
                crossTenant == 1, sourceTenantCode,
                occurredAt.atZone(ZoneId.systemDefault()).toLocalDateTime(),
                moduleCode, changeSummary, occurredAtIso, null, eventSchemaVersion)
                .withReadFacts(new AuditEvent.ReadFacts(actorKind, operatorUserId, operatorUsername, tenantName, clientIp, null));
        }
    }

    final class Guard {
        private Guard() { }

        public static AuditService.QueryProof requireHome(AuditService.QueryProof proof) {
            if (proof == null) throw new IllegalArgumentException("本人审计查询证明不能为空");
            proof.getAuditTable();
            return proof;
        }

        public static CrossTenantBusinessReadAuditService.Proof requireCross(
            CrossTenantBusinessReadAuditService.Proof proof) {
            if (proof == null) throw new IllegalArgumentException("跨企业审计查询证明不能为空");
            proof.getAuditQueryTable();
            return proof;
        }

        public static AuditService.ExportProof requireExportAllocation(AuditService.ExportProof proof) {
            if (proof == null) throw new IllegalArgumentException("审计导出追加证明不能为空");
            AuditService.ExportProof claimed = proof.claimAllocation();
            claimed.getAuditTable();
            return claimed;
        }

        public static AuditService.HomeReadProof requireHomeReadAllocation(AuditService.HomeReadProof proof) {
            if (proof == null) throw new IllegalArgumentException("本人读取审计证明不能为空");
            return proof.claimAllocation();
        }

        public static AuditService.HomeReadProof requireHomeReadLock(AuditService.HomeReadProof proof) {
            if (proof == null) throw new IllegalArgumentException("本人读取审计证明不能为空");
            return proof.claimLock();
        }

        public static AuditService.HomeReadProof requireHomeReadAppend(AuditService.HomeReadProof proof,
            TenantAuditEventRow row) {
            if (proof == null) throw new IllegalArgumentException("本人读取审计证明不能为空");
            return proof.claimAppend(row);
        }

        public static AuditService.ExportProof requireExportAppend(AuditService.ExportProof proof,
            TenantAuditEventRow row) {
            if (proof == null) throw new IllegalArgumentException("审计导出追加证明不能为空");
            AuditService.ExportProof claimed = proof.claimAppend(row);
            claimed.getAuditTable();
            return claimed;
        }

        public static AuditService.ExportProof requireExportLock(AuditService.ExportProof proof) {
            if (proof == null) throw new IllegalArgumentException("审计导出追加证明不能为空");
            return proof.claimLock();
        }
    }
}
