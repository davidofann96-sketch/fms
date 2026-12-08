package com.fms.tenant;

import com.fms.common.exception.BusinessException;
import java.util.List;
import java.util.Locale;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.springframework.http.HttpStatus;

/** 企业查询只读SQL；目录候选不签授权，人数仅消费当前窗口的可信目标。 */
@Mapper
public interface TenantQueryMapper {

    String CURRENT_INITIALIZATION_ROWS = """
        /*tenant_initialization_current*/
        WITH ranked_results AS (
            SELECT operation_id, component_code, result_seq, source_version, result_state,
                   object_count, result_ref, failure_code, executed_at,
                   DENSE_RANK() OVER (PARTITION BY component_code ORDER BY result_seq DESC) AS result_rank
            FROM `${checkedTarget.initializationTable}`
        )
        SELECT operation_id, component_code, result_seq, source_version, result_state,
               object_count, result_ref, failure_code, executed_at
        FROM ranked_results WHERE result_rank=1
        ORDER BY component_code, operation_id LIMIT 17
        """;

    String INITIALIZATION_OPERATION_RECEIPT = """
        SELECT JSON_OBJECT(
          'rootType', JSON_TYPE(JSON_EXTRACT(initialization_json, '$.manualOperations')),
          'ownerType', JSON_TYPE(JSON_EXTRACT(initialization_json, CONCAT('$.manualOperations."', #{actorId}, '"'))),
          'receipt', JSON_EXTRACT(initialization_json, CONCAT('$.manualOperations."', #{actorId}, '"."', #{requestKey}, '"'))
        )
        FROM `${checkedTarget.initializationOperationConfigTable}` WHERE id=1
        """;

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "initializationComponentRow")
    @ConstructorArgs({
        @Arg(column = "operation_id", javaType = Object.class, jdbcType = JdbcType.VARBINARY, typeHandler = InitializationIdentifierTypeHandler.class),
        @Arg(column = "component_code", javaType = Object.class, jdbcType = JdbcType.VARBINARY, typeHandler = InitializationIdentifierTypeHandler.class),
        @Arg(column = "result_seq", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
        @Arg(column = "source_version", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
        @Arg(column = "result_state", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
        @Arg(column = "object_count", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
        @Arg(column = "result_ref", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
        @Arg(column = "failure_code", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
        @Arg(column = "executed_at", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class)
    })
    @Select("<script><bind name='checkedTarget' value='@com.fms.tenant.TenantQueryTarget@require(target)'/>"
        + CURRENT_INITIALIZATION_ROWS + "</script>")
    List<TenantQueryModels.InitializationRow> selectCurrentInitializationRows(@Param("target") TenantQueryTarget target);

    // JSON路径只由已核稳定成员ID和规范UUID拼成，按当前成员定位原请求。
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name='checkedTarget' value='@com.fms.tenant.TenantQueryTarget@require(target)'/>"
        + INITIALIZATION_OPERATION_RECEIPT + "</script>")
    List<String> selectInitializationOperationReceipt(@Param("target") TenantQueryTarget target,
        @Param("actorId") String actorId, @Param("requestKey") String requestKey);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("initializationComponentRow")
    @Select("""
        <script>
        <bind name="checkedTarget" value="@com.fms.tenant.TenantQueryTarget@require(target)"/>
        SELECT operation_id, component_code, result_seq, source_version, result_state, object_count,
               result_ref, failure_code, executed_at
        FROM `${checkedTarget.initializationOperationResultTable}`
        WHERE operation_id=CAST(#{operationId} AS BINARY)
        ORDER BY component_code, result_seq LIMIT 17
        </script>
        """)
    List<TenantQueryModels.InitializationRow> selectInitializationOperationRows(@Param("target") TenantQueryTarget target,
        @Param("operationId") String operationId);

    // 只读历史来源中需要核验的固定子对象，普通详情不会打开此配置投影。
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checkedTarget" value="@com.fms.tenant.TenantQueryTarget@require(target)"/>
        SELECT JSON_OBJECT(
            'operationId', JSON_EXTRACT(initialization_json, '$.trustedCreation.operationId'),
            'ASSET_CATEGORIES', JSON_EXTRACT(initialization_json, '$.package_source.ASSET_CATEGORIES'),
            'manualAssetRef', JSON_EXTRACT(initialization_json, '$.manualOperations._componentRefs.ASSET_CATEGORIES'),
            'REPORT_TEMPLATES', JSON_EXTRACT(initialization_json, '$.package_source.REPORT_TEMPLATES'),
            'manualReportRef', JSON_EXTRACT(initialization_json, '$.manualOperations._componentRefs.REPORT_TEMPLATES'),
            'manualCarryRef', JSON_EXTRACT(initialization_json, '$.manualOperations._componentRefs.CARRY_FORWARD_RULES'),
            'CARRY_FORWARD_RULES', JSON_EXTRACT(initialization_json, '$.package_source.CARRY_FORWARD_RULES')
        ) FROM `${checkedTarget.initializationSourceConfigTable}` WHERE id=1
        </script>
        """)
    List<String> selectFrozenInitializationSources(@Param("target") TenantQueryTarget target);

    // 结果查询只取该原操作的公开模板来源证据，避免携带其他成员的整个原请求。
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checkedTarget" value="@com.fms.tenant.TenantQueryTarget@require(target)"/>
        SELECT JSON_OBJECT(
            'operationId', JSON_EXTRACT(initialization_json, CONCAT(#{path},'.operationId')),
            'status', JSON_EXTRACT(initialization_json, CONCAT(#{path},'.status')),
            'resultSeq', JSON_EXTRACT(initialization_json, CONCAT(#{path},'.resultSeqs.REPORT_TEMPLATES')),
            'reportSource', JSON_EXTRACT(initialization_json, CONCAT(#{path},'.reportSource'))
        ) FROM `${checkedTarget.initializationSourceConfigTable}` WHERE id=1
        </script>
        """)
    List<String> selectManualReportSource(@Param("target") TenantQueryTarget target, @Param("path") String path);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT JSON_OBJECT(
            'operationId', JSON_EXTRACT(initialization_json, CONCAT(#{path},'.operationId')),
            'status', JSON_EXTRACT(initialization_json, CONCAT(#{path},'.status')),
            'resultSeq', JSON_EXTRACT(initialization_json, CONCAT(#{path},'.resultSeqs.',#{component})),
            'componentSource', JSON_EXTRACT(initialization_json, CONCAT(#{path},'.componentResults.',#{component}))
        ) FROM `${target.initializationSourceConfigTable}` WHERE id=1
        """)
    List<String> selectManualComponentSource(@Param("target") TenantQueryTarget target, @Param("path") String path,
        @Param("component") TenantQueryModels.InitializationComponent component);

    // 从已核本企表读取该组件的失败定位，再仅反读该原键的必要证明字段。
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT JSON_OBJECT('locator',JSON_EXTRACT(initialization_json,CONCAT('$.manualOperations._componentRefs.',#{component})))
        FROM `${target.initializationRetryConfigTable}` WHERE id=1
        """)
    List<String> selectInitializationFailureLocator(@Param("target") TenantQueryTarget target,
        @Param("component") TenantQueryModels.InitializationComponent component);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        SELECT JSON_OBJECT(
            'actorId',JSON_EXTRACT(receipt,'$.actorId'),
            'requestKey',JSON_EXTRACT(receipt,'$.requestKey'),
            'action',JSON_EXTRACT(receipt,'$.action'),
            'operationId',JSON_EXTRACT(receipt,'$.operationId'),
            'status',JSON_EXTRACT(receipt,'$.status'),
            'resultSeqs',JSON_EXTRACT(receipt,'$.resultSeqs'),
            'rollbackConfirmed',JSON_EXTRACT(receipt,'$.rollbackConfirmed'),
            'failureAuditId',JSON_EXTRACT(receipt,'$.failureAuditId'),
            'openingPeriodSource',JSON_EXTRACT(receipt,'$.openingPeriodSource'),
            'baseResultSeqs',JSON_EXTRACT(receipt,'$.baseResultSeqs'),
            'componentCode',JSON_EXTRACT(receipt,'$.componentCode'),
            'expectedResultSeq',JSON_EXTRACT(receipt,'$.expectedResultSeq'),
            'selectedComponents',JSON_EXTRACT(receipt,'$.selectedComponents')
            <if test='sourceField != "openingPeriodSource"'>
                ,#{sourceField},JSON_EXTRACT(receipt,CONCAT('$.',#{sourceField}))
            </if>
        ) FROM (
            SELECT JSON_EXTRACT(initialization_json,#{path}) AS receipt
            FROM `${target.initializationRetryConfigTable}` WHERE id=1
        ) AS original_operation
        </script>
        """)
    List<String> selectInitializationFailureProof(@Param("target") TenantQueryTarget target, @Param("path") String path,
        @Param("sourceField") String sourceField);

    // 与创建持锁顺序相同，先查本平台主管的预留，再锁已提交企业目录和生命周期。
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "state", javaType = String.class),
        @Arg(column = "failure_recorded", javaType = Boolean.class)
    })
    @Select("""
        SELECT r.state, EXISTS (
            SELECT 1 FROM platform_identity_audit a
            WHERE a.actor_kind='PLATFORM_USER' AND a.operator_user_id=r.created_by_user_id
              AND a.module_code='tenant' AND a.action_type='TENANT_CREATE_FAILURE'
              AND a.target_type='TENANT_CREATION_RESERVATION' AND a.target_code=CAST(r.id AS BINARY)
        ) AS failure_recorded
        FROM tenant_creation_reservation r
        WHERE r.tenant_code=#{stableCode} AND r.created_by_user_id=#{owner}
        LIMIT 2 FOR SHARE
        """)
    List<InitializationReservation> selectOwnedInitializationReservation(@Param("stableCode") String stableCode,
        @Param("owner") long owner);

    record InitializationReservation(String state, Boolean failureRecorded) {}

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "member_count", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
        @Arg(column = "user_count", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
        @Arg(column = "identity_count", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
        @Arg(column = "member_id", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
        @Arg(column = "user_id", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
        @Arg(column = "identity_id", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
        @Arg(column = "member_username", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
        @Arg(column = "username", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
        @Arg(column = "member_enabled", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
        @Arg(column = "member_deleted", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
        @Arg(column = "enabled", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
        @Arg(column = "deleted", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
        @Arg(column = "real_name", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class)
    })
    @Select("""
        <script>
        <bind name="checkedTarget" value="@com.fms.tenant.TenantQueryTarget@require(target)"/>
        <bind name="checkedSummary" value="@com.fms.tenant.TenantQueryModels$InitializationSummary@requireAdministrator(summary,target)"/>
        /*tenant_initial_administrator*/
        SELECT (SELECT COUNT(*) FROM identity_tenant_member a
                WHERE a.tenant_id=#{checkedTarget.tenantId,jdbcType=BIGINT}
                  AND a.user_id=#{checkedSummary.administratorUserId,jdbcType=BIGINT}) AS member_count,
               (SELECT COUNT(*) FROM `${checkedTarget.userTable}` a
                WHERE a.user_id=#{checkedSummary.administratorUserId,jdbcType=BIGINT}) AS user_count,
               (SELECT COUNT(*) FROM platform_identity_user a
                WHERE a.user_id=#{checkedSummary.administratorUserId,jdbcType=BIGINT}) AS identity_count,
               m.user_id AS member_id, u.user_id, p.user_id AS identity_id,
               m.login_username AS member_username, u.username,
               m.enabled AS member_enabled, m.deleted AS member_deleted, u.enabled, u.deleted, u.real_name
        FROM (SELECT #{checkedSummary.administratorUserId,jdbcType=BIGINT} AS user_id) reference_user
        LEFT JOIN identity_tenant_member m ON m.tenant_id=#{checkedTarget.tenantId,jdbcType=BIGINT}
             AND m.user_id=reference_user.user_id
        LEFT JOIN `${checkedTarget.userTable}` u ON u.user_id=reference_user.user_id
        LEFT JOIN platform_identity_user p ON p.user_id=reference_user.user_id
        LIMIT 2 FOR SHARE
        </script>
        """)
    List<TenantQueryModels.AdministratorRow> selectInitialAdministratorRows(@Param("target") TenantQueryTarget target,
        @Param("summary") TenantQueryModels.InitializationSummary summary);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "id", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
        @Arg(column = "accounting_standard", javaType = String.class),
        @Arg(column = "carry_forward_method", javaType = String.class),
        @Arg(column = "config_json", javaType = String.class),
        @Arg(column = "schema_version", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class)
    })
    @Select("""
        <script>
        <bind name="checkedTarget" value="@com.fms.tenant.TenantQueryTarget@require(target)"/>
        /*tenant_query_configuration*/
        SELECT id, accounting_standard, carry_forward_method,
               JSON_REMOVE(config_json,'$.interfaceThemeOperations') AS config_json, schema_version
        FROM `${checkedTarget.configTable}` WHERE id=1 LIMIT 2 FOR SHARE
        </script>
        """)
    List<TenantQueryModels.ConfigurationRow> selectConfigurationRows(@Param("target") TenantQueryTarget target);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "schema_version", javaType = String.class),
        @Arg(column = "root_type", javaType = String.class),
        @Arg(column = "selection", javaType = String.class)
    })
    @Select("""
        <script>
        <bind name="checkedTarget" value="@com.fms.tenant.TenantQueryTarget@require(target)"/>
        SELECT schema_version, JSON_TYPE(config_json) AS root_type,
               CAST(JSON_EXTRACT(config_json, '$.interfaceTheme') AS CHAR CHARACTER SET utf8mb4) AS selection
        FROM `${checkedTarget.themeConfigTable}` WHERE id=1 LIMIT 2 FOR SHARE
        </script>
        """)
    List<TenantThemeAppearance.Stored> selectTheme(@Param("target") TenantQueryTarget target);

    String MEMBER_COUNT_SQL = """
        /*tenant_member_count*/
        WITH member_rows AS (
            SELECT user_id, login_username, enabled, deleted
            FROM identity_tenant_member WHERE tenant_id=#{checkedTarget.tenantId,jdbcType=BIGINT}
        ), user_rows AS (
            SELECT user_id, username, enabled, deleted FROM `${checkedTarget.userTable}`
        ), consistency AS (
            SELECT (
                EXISTS (SELECT 1 FROM member_rows m WHERE m.user_id IS NULL OR m.user_id &lt;=0
                    OR m.login_username IS NULL OR LENGTH(m.login_username)=0 OR LENGTH(m.login_username)&gt;256
                    OR m.enabled IS NULL OR m.enabled NOT IN (0,1) OR m.deleted IS NULL OR m.deleted NOT IN (0,1))
                OR EXISTS (SELECT 1 FROM user_rows u WHERE u.user_id IS NULL OR u.user_id &lt;=0
                    OR u.username IS NULL OR LENGTH(u.username)=0 OR LENGTH(u.username)&gt;256
                    OR u.enabled IS NULL OR u.enabled NOT IN (0,1) OR u.deleted IS NULL OR u.deleted NOT IN (0,1))
                OR EXISTS (SELECT 1 FROM member_rows GROUP BY user_id HAVING COUNT(*)&lt;&gt;1)
                OR EXISTS (SELECT 1 FROM user_rows GROUP BY user_id HAVING COUNT(*)&lt;&gt;1)
                OR EXISTS (SELECT 1 FROM member_rows WHERE deleted=0 GROUP BY login_username HAVING COUNT(*)&gt;1)
                OR EXISTS (SELECT 1 FROM user_rows WHERE deleted=0 GROUP BY username HAVING COUNT(*)&gt;1)
                OR EXISTS (SELECT 1 FROM member_rows m LEFT JOIN user_rows u ON u.user_id=m.user_id
                    WHERE u.user_id IS NULL OR m.login_username&lt;&gt;u.username OR m.enabled&lt;&gt;u.enabled OR m.deleted&lt;&gt;u.deleted)
                OR EXISTS (SELECT 1 FROM user_rows u LEFT JOIN member_rows m ON m.user_id=u.user_id WHERE m.user_id IS NULL)
                OR EXISTS (SELECT 1 FROM member_rows m
                    WHERE (SELECT COUNT(*) FROM platform_identity_user p WHERE p.user_id=m.user_id)&lt;&gt;1)
            ) AS inconsistent
        ), occupation AS (
            SELECT COUNT(*) AS occupied FROM member_rows WHERE deleted=0
        )
        SELECT CASE WHEN inconsistent THEN 'UNKNOWN' ELSE 'KNOWN' END AS count_state,
               CASE WHEN inconsistent THEN NULL ELSE CAST(occupied AS CHAR) END AS count_value
        FROM consistency CROSS JOIN occupation
        """;

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "count_state", javaType = TenantQueryModels.CountState.class, jdbcType = JdbcType.VARCHAR),
        @Arg(column = "count_value", javaType = String.class, jdbcType = JdbcType.VARCHAR)
    })
    @Select("""
        <script>
        <bind name="checkedTarget" value="@com.fms.tenant.TenantQueryTarget@require(target)"/>
        """ + MEMBER_COUNT_SQL + "</script>\n")
    TenantQueryModels.MemberCountFact countMembers(@Param("target") TenantQueryTarget target);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "count_state", javaType = TenantQueryModels.CountState.class, jdbcType = JdbcType.VARCHAR),
        @Arg(column = "count_value", javaType = String.class, jdbcType = JdbcType.VARCHAR)
    })
    @Select("""
        <script>
        <bind name="checkedTarget" value="@com.fms.tenant.TenantService$CapacityEditTarget@require(target)"/>
        """ + MEMBER_COUNT_SQL + "</script>\n")
    TenantQueryModels.MemberCountFact countMembersForCapacityEdit(@Param("target") TenantService.CapacityEditTarget target);

    /** 仅定位已知目录；调用方须已核授权和原主事务，返回行不携带路由或锁有效期证明。 */
    default TenantDirectoryRow lockKnownDirectoryForRead(Long expectedTenantId, String expectedTenantCode) {
        if (expectedTenantId == null || expectedTenantId <= 0) {
            throw new TenantLifecycleFenceException("企业目录定位身份无效");
        }
        try {
            TenantCodeValidator.requireValid(expectedTenantCode);
        } catch (IllegalArgumentException invalid) {
            throw new TenantLifecycleFenceException("企业目录定位编码无效", invalid);
        }
        String stableCode = expectedTenantCode.toUpperCase(Locale.ROOT);
        List<String> anchors = selectCodeAnchorForShare(stableCode);
        if (anchors == null || anchors.size() != 1 || !stableCode.equals(anchors.getFirst())) {
            throw new TenantLifecycleFenceException("企业目录编码稳定锚缺失或矛盾");
        }
        List<TenantDirectoryRow> rows = selectDirectoryCandidateForShare(expectedTenantId, expectedTenantCode);
        if (rows == null || rows.size() != 1) throw new TenantLifecycleFenceException("企业目录锁读结果缺失或重复");
        TenantDirectoryRow row = rows.getFirst();
        if (row == null || !expectedTenantId.equals(row.getId()) || !expectedTenantCode.equals(row.getTenantCode())) {
            throw new TenantLifecycleFenceException("企业目录锁读定位不一致");
        }
        row.requireConsistent();
        return row;
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT tenant_code_key FROM fms_tenant_code_lock
        WHERE tenant_code_key=#{stableCode,jdbcType=VARCHAR}
        FOR SHARE
        """)
    List<String> selectCodeAnchorForShare(@Param("stableCode") String stableCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT t.id, t.tenant_code, t.tenant_name, t.short_name, t.status, t.create_time, t.update_time,
               f.tenant_id AS fence_id, f.tenant_code AS fence_code, f.fence_key, f.status AS fence_status,
               r.tenant_id AS registry_id, r.tenant_code AS registry_code, r.retired_at,
               (SELECT COUNT(1) FROM fms_tenant_identity_registry a
                WHERE a.tenant_code=t.tenant_code AND a.retired_at IS NULL) AS active_identity_count
        FROM tenant t
        LEFT JOIN fms_tenant_lifecycle_fence f ON f.tenant_id=t.id
        LEFT JOIN fms_tenant_identity_registry r ON r.tenant_id=t.id
        WHERE t.id=#{tenantId,jdbcType=BIGINT} AND t.tenant_code=#{tenantCode,jdbcType=VARCHAR}
        FOR SHARE
        """)
    List<TenantDirectoryRow> selectDirectoryCandidateForShare(@Param("tenantId") Long tenantId,
                                                            @Param("tenantCode") String tenantCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        /*tenant_directory_detail*/
        SELECT 1 AS total, t.id, t.tenant_code, t.tenant_name, t.short_name, t.status, t.create_time, t.update_time
        FROM tenant t WHERE UPPER(t.tenant_code)=#{stableCode,jdbcType=VARCHAR}
        ORDER BY t.id LIMIT 2
        """)
    List<TenantQueryModels.DirectoryPageRow> selectDirectoryByStableCode(@Param("stableCode") String stableCode);

    /** 仅公共目录单语句快照；调用者须先核可信本企资格，结果不授目标访问能力。 */
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "inconsistent", javaType = Integer.class),
        @Arg(column = "total", javaType = Long.class),
        @Arg(column = "target_tenant_id", javaType = Long.class),
        @Arg(column = "tenant_code", javaType = String.class),
        @Arg(column = "tenant_name", javaType = String.class)
    })
    @Select("""
        <script>
        /*cross_target_directory*/
        WITH matching AS (
            SELECT t.id, t.tenant_code, t.tenant_name, t.status, t.create_time, t.update_time
            FROM tenant t
            WHERE t.tenant_code LIKE #{filter.likePattern,jdbcType=VARCHAR} ESCAPE '!'
               OR t.tenant_name LIKE #{filter.likePattern,jdbcType=VARCHAR} ESCAPE '!'
        ), verified AS (
            SELECT t.*,
                CASE WHEN t.id IS NOT NULL AND t.id&gt;0 AND t.tenant_name IS NOT NULL
                    AND t.create_time IS NOT NULL AND t.update_time IS NOT NULL
                    AND REGEXP_LIKE(t.tenant_code, '^[A-Za-z0-9]{1,32}$', 'c')
                    AND HEX(t.status) IN (HEX('enabled'),HEX('disabled'))
                    AND (SELECT COUNT(*) FROM tenant a WHERE a.id=t.id)=1
                    AND (SELECT COUNT(*) FROM tenant a WHERE UPPER(a.tenant_code)=UPPER(t.tenant_code))=1
                    AND (SELECT COUNT(*) FROM fms_tenant_code_lock a
                         WHERE HEX(a.tenant_code_key)=HEX(UPPER(t.tenant_code)))=1
                    AND (SELECT COUNT(*) FROM fms_tenant_lifecycle_fence a WHERE a.tenant_id=t.id)=1
                    AND EXISTS (SELECT 1 FROM fms_tenant_lifecycle_fence a WHERE a.tenant_id=t.id
                         AND HEX(a.tenant_code)=HEX(t.tenant_code)
                         AND HEX(a.fence_key)=HEX(CONCAT('tenant:',t.tenant_code))
                         AND HEX(a.status)=HEX(t.status))
                    AND (SELECT COUNT(*) FROM fms_tenant_identity_registry a WHERE a.tenant_id=t.id)=1
                    AND EXISTS (SELECT 1 FROM fms_tenant_identity_registry a WHERE a.tenant_id=t.id
                         AND HEX(a.tenant_code)=HEX(t.tenant_code) AND a.retired_at IS NULL)
                    AND (SELECT COUNT(*) FROM fms_tenant_identity_registry a
                         WHERE UPPER(a.tenant_code)=UPPER(t.tenant_code) AND a.retired_at IS NULL)=1
                THEN 0 ELSE 1 END AS invalid
            FROM matching t
        ), consistency AS (
            SELECT COALESCE(MAX(invalid),0) AS inconsistent FROM verified
        ), eligible AS (
            SELECT id,tenant_code,tenant_name FROM verified
            WHERE invalid=0 AND HEX(status)=HEX('enabled') AND id&lt;&gt;#{homeTenantId,jdbcType=BIGINT}
        ), totals AS (
            SELECT COUNT(*) AS total FROM eligible
        ), selected_page AS (
            SELECT id,tenant_code,tenant_name FROM eligible
            ORDER BY tenant_code,id
            LIMIT #{filter.pageSize,jdbcType=INTEGER} OFFSET #{filter.offset,jdbcType=BIGINT}
        )
        SELECT consistency.inconsistent,totals.total,selected_page.id AS target_tenant_id,
               selected_page.tenant_code,selected_page.tenant_name
        FROM consistency CROSS JOIN totals LEFT JOIN selected_page ON 1=1
        ORDER BY selected_page.tenant_code,selected_page.id
        </script>
        """)
    List<TenantQueryModels.CrossTargetRow> selectCrossTargetPage(@Param("filter") TenantQueryModels.CrossTargetFilter filter,
        @Param("homeTenantId") Long homeTenantId);

    default List<TenantQueryModels.DirectoryPageRow> findDirectoryPage(TenantQueryModels.PageFilter filter) {
        if (filter == null) throw new BusinessException(4001, "企业查询参数无效", HttpStatus.BAD_REQUEST);
        return selectDirectoryPageRows(filter);
    }

    String DIRECTORY_FILTER = """
        <script>
        WITH filtered AS (
            SELECT t.id, t.tenant_code, t.tenant_name, t.short_name, t.status, t.create_time, t.update_time
            FROM tenant t
            WHERE 1=1
            <if test="filter.keyword != null">
                AND (t.tenant_code LIKE #{filter.likePattern,jdbcType=VARCHAR} ESCAPE '!'
                  OR t.tenant_name LIKE #{filter.likePattern,jdbcType=VARCHAR} ESCAPE '!')
            </if>
            <if test="filter.status != null">
                AND t.status=#{filter.status,jdbcType=VARCHAR}
            </if>
        """;

    String EXPORT_SCOPE = """
            <if test="!directoryWide">
                <choose><when test="visible.size() > 0">
                    AND t.id IN <foreach item="id" collection="visible" open="(" separator="," close=")">#{id,jdbcType=BIGINT}</foreach>
                </when><otherwise>AND 1=0</otherwise></choose>
            </if>
            <if test="selected.size() > 0">
                AND UPPER(t.tenant_code) IN <foreach item="code" collection="selected" open="(" separator="," close=")">#{code,jdbcType=VARCHAR}</foreach>
            </if>
        """;

    String DIRECTORY_COUNT_AND_ORDER = """
        ), totals AS (
            SELECT COUNT(1) AS total FROM filtered
        ), selected_page AS (
            SELECT id, tenant_code, tenant_name, short_name, status, create_time, update_time
            FROM filtered
            ORDER BY create_time DESC, id DESC
        """;
    String DIRECTORY_RESULT = """
        )
        SELECT totals.total, selected_page.id, selected_page.tenant_code, selected_page.tenant_name,
               selected_page.short_name, selected_page.status, selected_page.create_time, selected_page.update_time
        FROM totals LEFT JOIN selected_page ON 1=1
        ORDER BY selected_page.create_time DESC, selected_page.id DESC
        </script>
        """;

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(DIRECTORY_FILTER + DIRECTORY_COUNT_AND_ORDER
        + " LIMIT #{filter.pageSize,jdbcType=INTEGER} OFFSET #{filter.offset,jdbcType=BIGINT} " + DIRECTORY_RESULT)
    List<TenantQueryModels.DirectoryPageRow> selectDirectoryPageRows(@Param("filter") TenantQueryModels.PageFilter filter);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(DIRECTORY_FILTER + EXPORT_SCOPE + DIRECTORY_COUNT_AND_ORDER
        + " LIMIT #{limit,jdbcType=INTEGER} OFFSET #{offset,jdbcType=BIGINT} " + DIRECTORY_RESULT)
    List<TenantQueryModels.DirectoryPageRow> selectFilteredDirectoryRows(@Param("filter") TenantQueryModels.PageFilter filter,
        @Param("directoryWide") boolean directoryWide, @Param("visible") java.util.Set<Long> visible,
        @Param("selected") List<String> selected,
        @Param("limit") int limit, @Param("offset") long offset);
}
