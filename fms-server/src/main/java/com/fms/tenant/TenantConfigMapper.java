package com.fms.tenant;

import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.ObjectTypeHandler;

/** MyBatis-Plus 管理的显式 Mapper；只接受绑定主事务的可信路由能力。 */
@Mapper
public interface TenantConfigMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedContext" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        INSERT INTO `${checkedContext.configTable}`
          (id, accounting_standard, carry_forward_method, config_json, initialization_json, schema_version, period_obligation_revision)
        VALUES (1, #{accountingStandard,jdbcType=VARCHAR}, #{carryForwardMethod,jdbcType=VARCHAR},
                #{configJson,jdbcType=VARCHAR}, #{initializationJson,jdbcType=VARCHAR}, '1', 0)
        </script>
        """)
    int insertProvisioningConfiguration(
        @Param("context") TenantService.ProvisioningContext context,
        @Param("accountingStandard") String accountingStandard,
        @Param("carryForwardMethod") String carryForwardMethod,
        @Param("configJson") String configJson,
        @Param("initializationJson") String initializationJson
    );

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedContext" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        INSERT INTO `${checkedContext.initializationComponentResultTable}`
          (operation_id, component_code, result_seq, source_version, result_state, object_count, executed_at)
        VALUES (CAST(#{operationId,jdbcType=VARCHAR} AS BINARY), _binary'PRINT_TEMPLATES', 1,
                #{sourceVersion,jdbcType=VARCHAR},
                CASE WHEN #{sourceVersion,jdbcType=VARCHAR} IS NULL THEN 'NOT_STARTED' ELSE 'SUCCEEDED' END,
                #{objectCount,jdbcType=BIGINT}, #{executedAt,jdbcType=TIMESTAMP})
        </script>
        """)
    int insertPrintInitializationResult(
        @Param("context") TenantService.ProvisioningContext context,
        @Param("operationId") String operationId,
        @Param("sourceVersion") String sourceVersion,
        @Param("objectCount") Long objectCount,
        @Param("executedAt") java.time.LocalDateTime executedAt
    );

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedContext" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        INSERT INTO `${checkedContext.initializationComponentResultTable}`
          (operation_id, component_code, result_seq, source_version, result_state, object_count, executed_at)
        VALUES (CAST(#{operationId,jdbcType=VARCHAR} AS BINARY), _binary'ACCOUNTING_SUBJECTS', 1,
                #{sourceVersion,jdbcType=VARCHAR},
                CASE WHEN #{sourceVersion,jdbcType=VARCHAR} IS NULL THEN 'NOT_STARTED' ELSE 'SUCCEEDED' END,
                #{subjectCount,jdbcType=BIGINT}, #{executedAt,jdbcType=TIMESTAMP}),
               (CAST(#{operationId,jdbcType=VARCHAR} AS BINARY), _binary'SUBJECT_YEAR_VERSION', 1,
                #{sourceVersion,jdbcType=VARCHAR},
                CASE WHEN #{sourceVersion,jdbcType=VARCHAR} IS NULL THEN 'NOT_STARTED' ELSE 'SUCCEEDED' END,
                CASE WHEN #{subjectCount,jdbcType=BIGINT} IS NULL THEN NULL ELSE 1 END,
                #{executedAt,jdbcType=TIMESTAMP})
        </script>
        """)
    int insertSubjectInitializationResults(
        @Param("context") TenantService.ProvisioningContext context,
        @Param("operationId") String operationId,
        @Param("sourceVersion") String sourceVersion,
        @Param("subjectCount") Long subjectCount,
        @Param("executedAt") java.time.LocalDateTime executedAt
    );

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedContext" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        INSERT INTO `${checkedContext.initializationComponentResultTable}`
          (operation_id, component_code, result_seq, source_version, result_state, object_count, executed_at)
        VALUES (CAST(#{operationId,jdbcType=VARCHAR} AS BINARY), _binary'AUXILIARY_TYPES', 1,
                #{auxiliarySourceVersion,jdbcType=VARCHAR},
                CASE WHEN #{auxiliarySourceVersion,jdbcType=VARCHAR} IS NULL THEN 'NOT_STARTED' ELSE 'SUCCEEDED' END,
                #{auxiliaryCount,jdbcType=BIGINT}, #{executedAt,jdbcType=TIMESTAMP}),
               (CAST(#{operationId,jdbcType=VARCHAR} AS BINARY), _binary'ACCOUNTING_PERIODS', 1,
                #{periodSourceVersion,jdbcType=VARCHAR},
                CASE WHEN #{periodSourceVersion,jdbcType=VARCHAR} IS NULL THEN 'NOT_STARTED' ELSE 'SUCCEEDED' END,
                CASE WHEN #{periodSourceVersion,jdbcType=VARCHAR} IS NULL THEN NULL ELSE 1 END,
                #{executedAt,jdbcType=TIMESTAMP})
        </script>
        """)
    int insertAuxiliaryAndPeriodResults(
        @Param("context") TenantService.ProvisioningContext context,
        @Param("operationId") String operationId,
        @Param("auxiliarySourceVersion") String auxiliarySourceVersion,
        @Param("auxiliaryCount") Long auxiliaryCount,
        @Param("periodSourceVersion") String periodSourceVersion,
        @Param("executedAt") java.time.LocalDateTime executedAt
    );

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedContext" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        INSERT INTO `${checkedContext.initializationComponentResultTable}`
          (operation_id, component_code, result_seq, source_version, result_state, object_count, result_ref, executed_at)
        SELECT CAST(#{checkedContext.operationId,jdbcType=VARCHAR} AS BINARY), _binary'ADMIN_USER', 1,
               #{sourceVersion,jdbcType=VARCHAR}, 'SUCCEEDED', 1, CAST(u.user_id AS CHAR), #{executedAt,jdbcType=TIMESTAMP}
        FROM platform_identity_user p
        JOIN identity_tenant_member m ON m.user_id=p.user_id AND m.tenant_id=#{checkedContext.tenantId,jdbcType=BIGINT}
        JOIN `${checkedContext.userTable}` u ON u.user_id=p.user_id
        JOIN `${checkedContext.roleTable}` r ON r.role_code=_binary'company_admin' AND r.preset=1 AND r.enabled=1
        WHERE p.user_id=#{userId,jdbcType=BIGINT} AND p.force_change_password=1
          AND BINARY p.default_tenant_code=BINARY #{checkedContext.tenantCode,jdbcType=VARCHAR}
          AND BINARY p.login_normalization_version=BINARY #{normalization,jdbcType=VARCHAR}
          AND p.login_username=CAST(#{username,jdbcType=VARCHAR} AS BINARY)
          AND m.login_username=p.login_username AND u.username=m.login_username
          AND m.enabled=1 AND m.deleted=0 AND u.enabled=1 AND u.deleted=0
          AND BINARY u.real_name=BINARY #{realName,jdbcType=VARCHAR} AND u.role_codes=JSON_ARRAY('company_admin')
        </script>
        """)
    int insertAdministratorResult(@Param("context") TenantService.ProvisioningContext context,
        @Param("userId") long userId, @Param("username") String username, @Param("realName") String realName,
        @Param("normalization") String normalization, @Param("sourceVersion") String sourceVersion,
        @Param("executedAt") java.time.LocalDateTime executedAt);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedContext" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        INSERT INTO `${checkedContext.initializationComponentResultTable}`
          (operation_id, component_code, result_seq, source_version, result_state, object_count, executed_at)
        VALUES (CAST(#{checkedContext.operationId,jdbcType=VARCHAR} AS BINARY), _binary'PRESET_ROLES', 1,
                #{roleSource,jdbcType=VARCHAR}, 'SUCCEEDED', #{roleCount,jdbcType=INTEGER}, #{executedAt,jdbcType=TIMESTAMP}),
               (CAST(#{checkedContext.operationId,jdbcType=VARCHAR} AS BINARY), _binary'SETTLEMENT_METHODS', 1,
                #{settlementSource,jdbcType=VARCHAR}, 'SUCCEEDED', #{settlementCount,jdbcType=INTEGER}, #{executedAt,jdbcType=TIMESTAMP})
        </script>
        """)
    int insertCommonPresetResults(@Param("context") TenantService.ProvisioningContext context,
        @Param("roleSource") String roleSource, @Param("roleCount") int roleCount,
        @Param("settlementSource") String settlementSource, @Param("settlementCount") int settlementCount,
        @Param("executedAt") java.time.LocalDateTime executedAt);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedContext" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        INSERT INTO `${checkedContext.initializationComponentResultTable}` (operation_id, component_code, result_seq, result_state)
        VALUES (CAST(#{checkedContext.operationId,jdbcType=VARCHAR} AS BINARY), _binary'VOUCHER_RULES', 1, 'NOT_STARTED'),
               (CAST(#{checkedContext.operationId,jdbcType=VARCHAR} AS BINARY), _binary'VOUCHER_SUBJECT_MAPPINGS', 1, 'NOT_STARTED'),
               (CAST(#{checkedContext.operationId,jdbcType=VARCHAR} AS BINARY), _binary'VOUCHER_AUXILIARY_MAPPINGS', 1, 'NOT_STARTED'),
               (CAST(#{checkedContext.operationId,jdbcType=VARCHAR} AS BINARY), _binary'BUSINESS_VOUCHER_TEMPLATES', 1, 'NOT_STARTED'),
               (CAST(#{checkedContext.operationId,jdbcType=VARCHAR} AS BINARY), _binary'CARRY_FORWARD_RULES', 1, 'NOT_STARTED'),
               (CAST(#{checkedContext.operationId,jdbcType=VARCHAR} AS BINARY), _binary'ASSET_CATEGORIES', 1, 'NOT_STARTED'),
               (CAST(#{checkedContext.operationId,jdbcType=VARCHAR} AS BINARY), _binary'REPORT_TEMPLATES', 1, 'NOT_STARTED'),
               (CAST(#{checkedContext.operationId,jdbcType=VARCHAR} AS BINARY), _binary'REPORT_GENERATION_RULES', 1, 'NOT_STARTED')
        </script>
        """)
    int insertSkippedPackageResults(@Param("context") TenantService.ProvisioningContext context);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "operation_id", javaType = Object.class, jdbcType = JdbcType.VARBINARY, typeHandler = InitializationIdentifierTypeHandler.class),
        @Arg(column = "component_code", javaType = Object.class, jdbcType = JdbcType.VARBINARY, typeHandler = InitializationIdentifierTypeHandler.class),
        @Arg(column = "result_seq", javaType = Object.class, typeHandler = ObjectTypeHandler.class),
        @Arg(column = "source_version", javaType = Object.class, typeHandler = ObjectTypeHandler.class),
        @Arg(column = "result_state", javaType = Object.class, typeHandler = ObjectTypeHandler.class),
        @Arg(column = "object_count", javaType = Object.class, typeHandler = ObjectTypeHandler.class),
        @Arg(column = "result_ref", javaType = Object.class, typeHandler = ObjectTypeHandler.class),
        @Arg(column = "failure_code", javaType = Object.class, typeHandler = ObjectTypeHandler.class),
        @Arg(column = "executed_at", javaType = Object.class, typeHandler = ObjectTypeHandler.class)
    })
    @Select("""
        <script>
        <bind name="checkedContext" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        SELECT operation_id, component_code, result_seq, source_version, result_state,
               object_count, result_ref, failure_code, executed_at
        FROM `${checkedContext.initializationComponentResultTable}`
        ORDER BY component_code, result_seq, operation_id LIMIT 17
        </script>
        """)
    List<TenantQueryModels.InitializationRow> selectProvisionedInitializationRows(
        @Param("context") TenantService.ProvisioningContext context);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedContext" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        INSERT INTO `${checkedContext.initializationComponentResultTable}`
          (operation_id, component_code, result_seq, source_version, result_state, object_count, executed_at)
        VALUES (CAST(#{checkedContext.operationId,jdbcType=VARCHAR} AS BINARY), _binary'REPORT_TEMPLATES', 1,
                #{templateSource}, 'SUCCEEDED', #{templateCount}, #{executedAt}),
               (CAST(#{checkedContext.operationId,jdbcType=VARCHAR} AS BINARY), _binary'REPORT_GENERATION_RULES', 1,
                #{ruleSource}, 'SUCCEEDED', #{ruleCount}, #{executedAt})
        </script>
        """)
    int insertReportInitializationResults(@Param("context") TenantService.ProvisioningContext context,
        @Param("templateSource") String templateSource, @Param("templateCount") int templateCount,
        @Param("ruleSource") String ruleSource, @Param("ruleCount") int ruleCount,
        @Param("executedAt") java.time.LocalDateTime executedAt);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedContext" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        INSERT INTO `${checkedContext.initializationComponentResultTable}`
          (operation_id, component_code, result_seq, source_version, result_state, object_count, executed_at)
        VALUES (CAST(#{checkedContext.operationId,jdbcType=VARCHAR} AS BINARY), _binary'ASSET_CATEGORIES', 1,
                #{sourceVersion}, 'SUCCEEDED', #{objectCount}, #{executedAt})
        </script>
        """)
    int insertAssetInitializationResult(@Param("context") TenantService.ProvisioningContext context,
        @Param("sourceVersion") String sourceVersion, @Param("objectCount") int objectCount,
        @Param("executedAt") java.time.LocalDateTime executedAt);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedContext" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        INSERT INTO `${checkedContext.initializationComponentResultTable}`
          (operation_id, component_code, result_seq, source_version, result_state, object_count, executed_at)
        VALUES (CAST(#{checkedContext.operationId,jdbcType=VARCHAR} AS BINARY), _binary'CARRY_FORWARD_RULES', 1,
                #{sourceVersion}, 'SUCCEEDED', #{objectCount}, #{executedAt})
        </script>
        """)
    int insertCarryForwardInitializationResult(@Param("context") TenantService.ProvisioningContext context,
        @Param("sourceVersion") String sourceVersion, @Param("objectCount") int objectCount,
        @Param("executedAt") java.time.LocalDateTime executedAt);

    default TenantConfigRow findConfiguration(TenantTableRouteService.Route route) {
        route.getConfigTable();
        List<TenantConfigRow> rows = selectConfigurationRows(route);
        if (rows.size() != 1) throw new TenantLifecycleFenceException("企业配置行缺失或重复");
        TenantConfigRow row = rows.getFirst();
        row.requireValid();
        return row;
    }

    default TenantConfigRow findConfiguration(TenantDirectoryRow directory) {
        if (directory == null) throw new TenantLifecycleFenceException("企业公共目录缺失");
        directory.requireConsistent();
        List<TenantConfigRow> rows = selectConfigurationRowsForDirectory(directory);
        if (rows.size() != 1) throw new TenantLifecycleFenceException("企业配置行缺失或重复");
        TenantConfigRow row = rows.getFirst();
        row.requireValid();
        return row;
    }

    default TenantConfigRow findConfigurationForUpdate(TenantDirectoryRow directory) {
        if (directory == null) throw new TenantLifecycleFenceException("企业公共目录缺失");
        directory.requireConsistent();
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()
            || !org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()
            || org.springframework.transaction.support.TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new TenantLifecycleFenceException("企业配置写入必须处于原可写事务");
        }
        List<TenantConfigRow> rows = selectConfigurationRowsForUpdate(directory);
        if (rows == null || rows.size() != 1 || rows.getFirst() == null) throw new TenantLifecycleFenceException("企业配置行缺失或重复");
        TenantConfigRow row = rows.getFirst();
        row.requireValid();
        return row;
    }

    /** 返回同事务核过的配置行，包含由原锁定配置生成的修订和企微代际。 */
    default TenantConfigRow updateConfigurationJson(TenantDirectoryRow directory, String configJson) {
        if (directory == null || configJson == null) {
            throw new TenantLifecycleFenceException("企业配置更新事实缺失");
        }
        directory.requireConsistent();
        TenantConfigRow locked = findConfigurationForUpdate(directory);
        String effectiveJson = TenantWecomModuleGeneration.forLockedUpdate(locked.getConfigJson(), configJson);
        effectiveJson = TenantConfigurationRevision.forLockedUpdate(locked.getConfigJson(), effectiveJson);
        if (updateConfigurationJsonRow(directory, effectiveJson) != 1) {
            throw new TenantLifecycleFenceException("企业配置更新行数不符");
        }
        TenantConfigRow written = findConfiguration(directory);
        var effective = TenantQuerySourceReader.readRoot(effectiveJson);
        if (!effective.equals(TenantQuerySourceReader.readRoot(written.getConfigJson()))) {
            throw new TenantLifecycleFenceException("企业配置更新读回不一致");
        }
        return written;
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, accounting_standard, carry_forward_method,
               JSON_REMOVE(config_json,'$.interfaceThemeOperations') AS config_json, initialization_json,
               schema_version, create_time, update_time
        FROM `${route.configTable}` ORDER BY id LIMIT 2
        """)
    List<TenantConfigRow> selectConfigurationRows(@Param("route") TenantTableRouteService.Route route);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, accounting_standard, carry_forward_method,
               JSON_REMOVE(config_json,'$.interfaceThemeOperations') AS config_json, initialization_json,
               schema_version, create_time, update_time
        FROM `${directory.tenantConfigTable}` ORDER BY id LIMIT 2
        """)
    List<TenantConfigRow> selectConfigurationRowsForDirectory(
        @Param("directory") TenantDirectoryRow directory);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, accounting_standard, carry_forward_method,
               JSON_REMOVE(config_json,'$.interfaceThemeOperations') AS config_json, initialization_json,
               schema_version, create_time, update_time
        FROM `${directory.tenantConfigTable}`
        ORDER BY id LIMIT 2 FOR UPDATE
        """)
    List<TenantConfigRow> selectConfigurationRowsForUpdate(@Param("directory") TenantDirectoryRow directory);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @org.apache.ibatis.annotations.Update("""
        UPDATE `${directory.tenantConfigTable}`
        SET config_json=IF(JSON_CONTAINS_PATH(config_json,'one','$.interfaceThemeOperations'),
              JSON_SET(CAST(#{configJson,jdbcType=VARCHAR} AS JSON),'$.interfaceThemeOperations',
                       JSON_EXTRACT(config_json,'$.interfaceThemeOperations')),
              JSON_REMOVE(CAST(#{configJson,jdbcType=VARCHAR} AS JSON),'$.interfaceThemeOperations')),
            update_time=CURRENT_TIMESTAMP(6)
        WHERE id=1 AND schema_version='1'
        """)
    int updateConfigurationJsonRow(@Param("directory") TenantDirectoryRow directory,
        @Param("configJson") String configJson);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        INSERT INTO `${checked.initializationComponentResultTable}`
          (operation_id, component_code, result_seq, source_version, result_state, object_count, executed_at)
        VALUES (CAST(#{checked.operationId,jdbcType=VARCHAR} AS BINARY), _binary'VOUCHER_SUBJECT_MAPPINGS', 1,
                #{subjectVersion}, 'SUCCEEDED', #{subjectCount}, #{executedAt}),
               (CAST(#{checked.operationId,jdbcType=VARCHAR} AS BINARY), _binary'VOUCHER_AUXILIARY_MAPPINGS', 1,
                #{auxiliaryVersion}, 'SUCCEEDED', #{auxiliaryCount}, #{executedAt})
        </script>
        """)
    int insertAccountingMappingInitializationResults(@Param("context") TenantService.ProvisioningContext context,
        @Param("subjectVersion") String subjectVersion, @Param("subjectCount") int subjectCount,
        @Param("auxiliaryVersion") String auxiliaryVersion, @Param("auxiliaryCount") int auxiliaryCount,
        @Param("executedAt") java.time.LocalDateTime executedAt);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        INSERT INTO `${checked.initializationComponentResultTable}`
          (operation_id, component_code, result_seq, source_version, result_state, object_count, executed_at)
        VALUES (CAST(#{checked.operationId,jdbcType=VARCHAR} AS BINARY), _binary'VOUCHER_RULES', 1,
                #{ruleVersion}, 'SUCCEEDED', #{ruleCount}, #{executedAt}),
               (CAST(#{checked.operationId,jdbcType=VARCHAR} AS BINARY), _binary'BUSINESS_VOUCHER_TEMPLATES', 1,
                #{templateVersion}, 'SUCCEEDED', #{templateCount}, #{executedAt})
        </script>
        """)
    int insertAccountingRuleInitializationResults(@Param("context") TenantService.ProvisioningContext context,
        @Param("ruleVersion") String ruleVersion, @Param("ruleCount") int ruleCount,
        @Param("templateVersion") String templateVersion, @Param("templateCount") int templateCount,
        @Param("executedAt") java.time.LocalDateTime executedAt);
}
