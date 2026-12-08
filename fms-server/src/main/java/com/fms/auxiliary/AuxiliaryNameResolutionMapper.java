package com.fms.auxiliary;

import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessWriteScope;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.ReportReadScope;
import com.fms.tenant.TenantTableRouteService.ReportWriteScope;
import java.util.List;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.type.JdbcType;

@Mapper
public interface AuxiliaryNameResolutionMapper {
    default List<AuxiliaryRuleBusinessCandidate> findBusinessRules(
        AccountingBusinessReadScope scope, String versionCode) {
        return findBusinessRules(scope, versionCode, null);
    }

    private List<AuxiliaryRuleBusinessCandidate> findBusinessRules(
        AccountingBusinessReadScope scope, String versionCode, Long ruleId) {
        if (versionCode == null || versionCode.isBlank()) throw new IllegalArgumentException("辅助规则来源版本无效");
        scope.beforeSql();
        AccountingBusinessReadScope sqlScope = AccountingBusinessReadScope.requireForSql(scope);
        try {
            return queryBusinessRules(sqlScope, versionCode, ruleId);
        } finally {
            scope.afterSql();
        }
    }

    default AuxiliaryRuleBusinessCandidate findSupplementRule(AccountingBusinessReadScope scope, long ruleId) {
        if (ruleId <= 0) throw new IllegalArgumentException("补录规则无效");
        var rows = findBusinessRules(scope, scope.getVersionCode(), ruleId);
        if (rows.size() > 1) throw new IllegalStateException("补录规则身份不唯一");
        return rows.isEmpty() ? null : rows.getFirst();
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "version_code", javaType = String.class),
        @Arg(column = "subject_scope", javaType = String.class),
        @Arg(column = "dim_types_json", javaType = String.class),
        @Arg(column = "required_code", javaType = String.class),
        @Arg(column = "allow_multi", javaType = Integer.class),
        @Arg(column = "applicable_businesses_json", javaType = String.class),
        @Arg(column = "status", javaType = String.class),
        @Arg(column = "rule_definition_json", javaType = String.class),
        @Arg(column = "rule_name_n1_version", javaType = String.class)
    })
    @Select("""
        <script>
        SELECT version_code, subject_scope, dim_types_json, required_code, allow_multi,
               applicable_businesses_json, status,
               CAST(rule_definition_json AS CHAR CHARACTER SET utf8mb4) AS rule_definition_json, rule_name_n1_version
        FROM `${scope.auxiliaryRuleTable}`
        WHERE BINARY version_code=BINARY #{versionCode}
        <if test="ruleId != null">AND rule_id=#{ruleId}</if>
        ORDER BY rule_id
        </script>
        """)
    List<AuxiliaryRuleBusinessCandidate> queryBusinessRules(
        @Param("scope") AccountingBusinessReadScope scope, @Param("versionCode") String versionCode,
        @Param("ruleId") Long ruleId);

    default List<AuxiliaryRuleBusinessCandidate> findReportRules(ReportReadScope scope, String versionCode) {
        if (versionCode == null || versionCode.isBlank()) throw new IllegalArgumentException("辅助规则来源版本无效");
        return withReportReadSelect(scope, () -> queryReportRules(scope, versionCode),
            BusinessTableAccess.select("auxiliary_rule"));
    }

    default List<AuxiliaryRuleBusinessCandidate> findReportRules(ReportWriteScope scope, String versionCode) {
        if (versionCode == null || versionCode.isBlank()) throw new IllegalArgumentException("辅助规则来源版本无效");
        return withReportWriteSelect(scope, () -> queryReportRulesForWrite(scope, versionCode),
            BusinessTableAccess.select("auxiliary_rule"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "version_code", javaType = String.class),
        @Arg(column = "subject_scope", javaType = String.class),
        @Arg(column = "dim_types_json", javaType = String.class),
        @Arg(column = "required_code", javaType = String.class),
        @Arg(column = "allow_multi", javaType = Integer.class),
        @Arg(column = "applicable_businesses_json", javaType = String.class),
        @Arg(column = "status", javaType = String.class),
        @Arg(column = "rule_definition_json", javaType = String.class),
        @Arg(column = "rule_name_n1_version", javaType = String.class)
    })
    @Select("""
        <script>
        <bind name="ruleAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('auxiliary_rule')"/>
        SELECT version_code, subject_scope, dim_types_json, required_code, allow_multi,
               applicable_businesses_json, status,
               CAST(rule_definition_json AS CHAR CHARACTER SET utf8mb4) AS rule_definition_json, rule_name_n1_version
        FROM `${scope.getTable(ruleAccess)}`
        WHERE BINARY version_code=BINARY #{versionCode}
        ORDER BY rule_id
        </script>
        """)
    List<AuxiliaryRuleBusinessCandidate> queryReportRules(@Param("scope") ReportReadScope scope,
        @Param("versionCode") String versionCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "version_code", javaType = String.class),
        @Arg(column = "subject_scope", javaType = String.class),
        @Arg(column = "dim_types_json", javaType = String.class),
        @Arg(column = "required_code", javaType = String.class),
        @Arg(column = "allow_multi", javaType = Integer.class),
        @Arg(column = "applicable_businesses_json", javaType = String.class),
        @Arg(column = "status", javaType = String.class),
        @Arg(column = "rule_definition_json", javaType = String.class),
        @Arg(column = "rule_name_n1_version", javaType = String.class)
    })
    @Select("""
        <script>
        <bind name="ruleAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('auxiliary_rule')"/>
        SELECT version_code, subject_scope, dim_types_json, required_code, allow_multi,
               applicable_businesses_json, status,
               CAST(rule_definition_json AS CHAR CHARACTER SET utf8mb4) AS rule_definition_json, rule_name_n1_version
        FROM `${scope.getTable(ruleAccess)}`
        WHERE BINARY version_code=BINARY #{versionCode}
        ORDER BY rule_id
        </script>
        """)
    List<AuxiliaryRuleBusinessCandidate> queryReportRulesForWrite(@Param("scope") ReportWriteScope scope,
        @Param("versionCode") String versionCode);

    private static <T> T withReportReadSelect(ReportReadScope scope, Supplier<T> query,
        BusinessTableAccess access) {
        if (scope == null) throw new IllegalArgumentException("报表辅助规则读取作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            ReportReadScope.requireForSql(scope, access);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            cleanup(scope::afterSql, failure, claimed ? null : scope::close);
        }
    }

    private static <T> T withReportWriteSelect(ReportWriteScope scope, Supplier<T> query,
        BusinessTableAccess access) {
        if (scope == null) throw new IllegalArgumentException("报表事务内辅助规则读取作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            ReportWriteScope.requireForSql(scope, access);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            cleanup(scope::afterSql, failure, claimed ? null : scope::close);
        }
    }

    private static void cleanup(Runnable afterSql, Throwable failure, Runnable close) {
        try {
            if (close == null) afterSql.run();
            else close.run();
        } catch (RuntimeException | Error cleanupFailure) {
            if (failure == null) throw cleanupFailure;
            if (failure != cleanupFailure) failure.addSuppressed(cleanupFailure);
        }
    }

    default List<AuxiliaryTypeNameCandidate> findTypeNameCandidates(
        AccountingBusinessReadScope scope, String name) {
        scope.beforeSql();
        AccountingBusinessReadScope sqlScope = AccountingBusinessReadScope.requireForSql(scope);
        try {
            return queryTypeNameCandidates(sqlScope, name);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "dim_code", javaType = String.class),
        @Arg(column = "dim_name", javaType = String.class),
        @Arg(column = "display_name", javaType = String.class),
        @Arg(column = "enabled", javaType = Integer.class)
    })
    @Select("""
        SELECT dim_code, dim_name, display_name, enabled
        FROM `${scope.auxiliaryTypeTable}`
        WHERE BINARY dim_name = BINARY #{name} OR BINARY display_name = BINARY #{name}
        """)
    List<AuxiliaryTypeNameCandidate> queryTypeNameCandidates(
        @Param("scope") AccountingBusinessReadScope scope, @Param("name") String name);

    default List<AuxiliaryValueNameCandidate> findValueNameCandidates(
        AccountingBusinessReadScope scope, String dimCode, String name) {
        byte[] key = AuxiliaryValueNameKey.forStoredName(name);
        if (key.length == 0) return List.of();
        scope.beforeSql();
        try {
            AuxiliaryValueNameKey.requireInstalled(queryValueNameSchemaDigest(
                AccountingBusinessReadScope.requireForSql(scope), AuxiliaryValueNameKey.SCHEMA_VERSION));
        } finally {
            scope.afterSql();
        }
        scope.beforeSql();
        AccountingBusinessReadScope sqlScope = AccountingBusinessReadScope.requireForSql(scope);
        try {
            return queryValueNameCandidates(sqlScope, dimCode, key, AuxiliaryValueNameKey.ALGORITHM_VERSION);
        } finally {
            scope.afterSql();
        }
    }

    @Select("""
        SELECT template_sha256 FROM `${scope.auxiliaryNameSchemaVersionTable}`
        WHERE BINARY template_code=BINARY #{templateCode}
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    String queryValueNameSchemaDigest(@Param("scope") AccountingBusinessReadScope scope,
        @Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "dim_code", javaType = String.class),
        @Arg(column = "value_code", javaType = String.class, jdbcType = JdbcType.VARBINARY,
            typeHandler = AuxiliaryValueCodeTypeHandler.class),
        @Arg(column = "value_name", javaType = String.class),
        @Arg(column = "enabled", javaType = Integer.class)
    })
    @Select("""
        SELECT dim_code, value_code, enabled,
               CASE WHEN BINARY value_name_n1_version=BINARY #{nameVersion} THEN value_name END AS value_name
        FROM `${scope.auxiliaryValueTable}`
        WHERE dim_code=#{dimCode} AND BINARY dim_code=BINARY #{dimCode}
          AND value_name_n1_key=#{nameKey,jdbcType=BLOB}
        LIMIT 2
        """)
    List<AuxiliaryValueNameCandidate> queryValueNameCandidates(
        @Param("scope") AccountingBusinessReadScope scope,
        @Param("dimCode") String dimCode,
        @Param("nameKey") byte[] nameKey, @Param("nameVersion") String nameVersion);

    default List<AuxiliaryTypeNameCandidate> findBusinessTypesByCode(
        AccountingBusinessReadScope scope, String dimCode) {
        if (scope == null || dimCode == null || dimCode.isBlank()) {
            throw new IllegalArgumentException("辅助维度读取范围无效");
        }
        scope.beforeSql();
        try {
            return queryBusinessTypesByCode(AccountingBusinessReadScope.requireForSql(scope), dimCode);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "dim_code", javaType = String.class),
        @Arg(column = "dim_name", javaType = String.class),
        @Arg(column = "display_name", javaType = String.class),
        @Arg(column = "enabled", javaType = Integer.class)
    })
    @Select("""
        SELECT dim_code, dim_name, display_name, enabled
        FROM `${scope.auxiliaryTypeTable}`
        WHERE BINARY dim_code = BINARY #{dimCode}
        """)
    List<AuxiliaryTypeNameCandidate> queryBusinessTypesByCode(
        @Param("scope") AccountingBusinessReadScope scope, @Param("dimCode") String dimCode);

    default List<AuxiliaryValueNameCandidate> findBusinessValuesByCode(
        AccountingBusinessReadScope scope, String dimCode, String valueCode) {
        if (scope == null || dimCode == null || dimCode.isBlank() || valueCode == null || valueCode.isBlank()) {
            throw new IllegalArgumentException("辅助值读取范围无效");
        }
        scope.beforeSql();
        try {
            return queryBusinessValuesByCode(AccountingBusinessReadScope.requireForSql(scope), dimCode, valueCode);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "dim_code", javaType = String.class),
        @Arg(column = "value_code", javaType = String.class, jdbcType = JdbcType.VARBINARY,
            typeHandler = AuxiliaryValueCodeTypeHandler.class),
        @Arg(column = "value_name", javaType = String.class),
        @Arg(column = "enabled", javaType = Integer.class),
        @Arg(column = "value_id", javaType = Long.class)
    })
    @Select("""
        SELECT dim_code, value_code, value_name, enabled, value_id
        FROM `${scope.auxiliaryValueTable}`
        WHERE BINARY dim_code = BINARY #{dimCode}
          AND BINARY value_code = #{valueCode,jdbcType=VARBINARY,typeHandler=com.fms.auxiliary.AuxiliaryValueCodeTypeHandler}
        """)
    List<AuxiliaryValueNameCandidate> queryBusinessValuesByCode(
        @Param("scope") AccountingBusinessReadScope scope,
        @Param("dimCode") String dimCode, @Param("valueCode") String valueCode);

    default List<AuxiliaryValueNameCandidate> findBusinessValueById(AccountingBusinessReadScope scope,
        String dimCode, long valueId) {
        return findBusinessValueById(scope, dimCode, valueId, false);
    }

    default List<AuxiliaryValueNameCandidate> findSelectableBusinessValueById(AccountingBusinessReadScope scope,
        String dimCode, long valueId) {
        return findBusinessValueById(scope, dimCode, valueId, true);
    }

    private List<AuxiliaryValueNameCandidate> findBusinessValueById(AccountingBusinessReadScope scope,
        String dimCode, long valueId, boolean selectable) {
        if (scope == null || dimCode == null || dimCode.isBlank() || valueId <= 0) {
            throw new IllegalArgumentException("辅助值稳定身份读取范围无效");
        }
        scope.beforeSql();
        try { return queryBusinessValueById(AccountingBusinessReadScope.requireForSql(scope), dimCode, valueId, selectable); }
        finally { scope.afterSql(); }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "dim_code", javaType = String.class),
        @Arg(column = "value_code", javaType = String.class, jdbcType = JdbcType.VARBINARY,
            typeHandler = AuxiliaryValueCodeTypeHandler.class),
        @Arg(column = "value_name", javaType = String.class),
        @Arg(column = "enabled", javaType = Integer.class),
        @Arg(column = "value_id", javaType = Long.class)
    })
    @Select("""
        <script>
        SELECT v.dim_code, v.value_code, v.value_name, v.enabled, v.value_id
        FROM `${scope.auxiliaryValueTable}` v
        WHERE v.value_id=#{valueId} AND BINARY v.dim_code=BINARY #{dimCode}
        <if test="selectable">
          AND v.enabled=1 AND EXISTS (
            SELECT 1 FROM `${scope.auxiliaryTypeTable}` t
            WHERE BINARY t.dim_code=BINARY v.dim_code AND t.enabled=1
          )
        </if>
        </script>
        """)
    List<AuxiliaryValueNameCandidate> queryBusinessValueById(@Param("scope") AccountingBusinessReadScope scope,
        @Param("dimCode") String dimCode, @Param("valueId") long valueId, @Param("selectable") boolean selectable);

    default List<AuxiliaryGroupFact> groupFactsForLedger(AccountingBusinessReadScope scope, String dimCode, long after) {
        scope.beforeSql();
        try { return queryGroupFactsForLedger(AccountingBusinessReadScope.requireForSql(scope), dimCode, after); }
        finally { scope.afterSql(); }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "group_id", javaType = Long.class),
        @Arg(column = "parent_group_id", javaType = Long.class),
        @Arg(column = "group_name", javaType = String.class)
    })
    @Select("""
        SELECT group_id, parent_group_id, group_name FROM `${scope.auxiliaryGroupTable}`
        WHERE BINARY dim_code=BINARY #{dimCode} AND group_id > #{after}
        ORDER BY group_id LIMIT 200
        """)
    List<AuxiliaryGroupFact> queryGroupFactsForLedger(@Param("scope") AccountingBusinessReadScope scope,
        @Param("dimCode") String dimCode, @Param("after") long after);

    default List<AuxiliaryGroupValueFact> groupValuesForLedger(AccountingBusinessReadScope scope, String dimCode, long after) {
        scope.beforeSql();
        try { return queryGroupValuesForLedger(AccountingBusinessReadScope.requireForSql(scope), dimCode, after); }
        finally { scope.afterSql(); }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "value_id", javaType = Long.class),
        @Arg(column = "parent_group_id", javaType = Long.class)
    })
    @Select("""
        SELECT value_id, parent_group_id FROM `${scope.auxiliaryValueTable}`
        WHERE BINARY dim_code=BINARY #{dimCode} AND parent_group_id IS NOT NULL AND value_id > #{after}
        ORDER BY value_id LIMIT 200
        """)
    List<AuxiliaryGroupValueFact> queryGroupValuesForLedger(@Param("scope") AccountingBusinessReadScope scope,
        @Param("dimCode") String dimCode, @Param("after") long after);

    default List<AuxiliaryTypeNameCandidate> findBusinessTypeOptions(AccountingBusinessReadScope scope, String afterCode) {
        if (scope == null) throw new IllegalArgumentException("辅助维度选项范围无效");
        scope.beforeSql();
        try { return queryBusinessTypeOptions(AccountingBusinessReadScope.requireForSql(scope), afterCode); }
        finally { scope.afterSql(); }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "dim_code", javaType = String.class),
        @Arg(column = "dim_name", javaType = String.class),
        @Arg(column = "display_name", javaType = String.class),
        @Arg(column = "enabled", javaType = Integer.class)
    })
    @Select("""
        <script>
        SELECT dim_code, dim_name, display_name, enabled FROM `${scope.auxiliaryTypeTable}`
        <if test="afterCode != null">WHERE BINARY dim_code &gt; BINARY #{afterCode}</if>
        ORDER BY BINARY dim_code LIMIT 200
        </script>
        """)
    List<AuxiliaryTypeNameCandidate> queryBusinessTypeOptions(@Param("scope") AccountingBusinessReadScope scope,
        @Param("afterCode") String afterCode);

    default List<AuxiliaryValueNameCandidate> findBusinessValueOptions(AccountingBusinessReadScope scope,
        String dimCode, String afterCode) {
        if (scope == null || dimCode == null || dimCode.isBlank()) throw new IllegalArgumentException("辅助值选项范围无效");
        scope.beforeSql();
        try { return queryBusinessValueOptions(AccountingBusinessReadScope.requireForSql(scope), dimCode, afterCode); }
        finally { scope.afterSql(); }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "dim_code", javaType = String.class),
        @Arg(column = "value_code", javaType = String.class, jdbcType = JdbcType.VARBINARY,
            typeHandler = AuxiliaryValueCodeTypeHandler.class),
        @Arg(column = "value_name", javaType = String.class),
        @Arg(column = "enabled", javaType = Integer.class),
        @Arg(column = "value_id", javaType = Long.class)
    })
    @Select("""
        <script>
        SELECT dim_code, value_code, value_name, enabled, value_id FROM `${scope.auxiliaryValueTable}`
        WHERE BINARY dim_code = BINARY #{dimCode}
        <if test="afterCode != null">
          AND BINARY value_code &gt; #{afterCode,jdbcType=VARBINARY,typeHandler=com.fms.auxiliary.AuxiliaryValueCodeTypeHandler}
        </if>
        ORDER BY BINARY value_code LIMIT 200
        </script>
        """)
    List<AuxiliaryValueNameCandidate> queryBusinessValueOptions(@Param("scope") AccountingBusinessReadScope scope,
        @Param("dimCode") String dimCode, @Param("afterCode") String afterCode);

    default int markBusinessValueUsed(AccountingBusinessWriteScope scope,
        String dimCode, String valueCode, String moduleName) {
        return markBusinessValueUsed(scope, dimCode, valueCode, null, moduleName);
    }

    default int markBusinessValueUsed(AccountingBusinessWriteScope scope,
        String dimCode, String valueCode, Long valueId, String moduleName) {
        if (scope == null || dimCode == null || dimCode.isBlank() || valueCode == null || valueCode.isBlank()
            || valueId != null && valueId <= 0 || moduleName == null || moduleName.isBlank()) {
            throw new IllegalArgumentException("辅助值使用引用无效");
        }
        scope.beforeSql();
        try {
            return appendBusinessValueUsage(AccountingBusinessWriteScope.requireForSql(scope),
                dimCode, valueCode, valueId, moduleName);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @org.apache.ibatis.annotations.Update("""
        UPDATE `${scope.auxiliaryValueTable}`
        SET used_by_json=CASE
            WHEN JSON_CONTAINS(used_by_json, JSON_QUOTE(#{moduleName}), '$') THEN used_by_json
            ELSE JSON_ARRAY_APPEND(used_by_json, '$', #{moduleName})
        END
        WHERE BINARY dim_code=BINARY #{dimCode}
          AND BINARY value_code=#{valueCode,jdbcType=VARBINARY,typeHandler=com.fms.auxiliary.AuxiliaryValueCodeTypeHandler}
          AND (#{valueId,jdbcType=BIGINT} IS NULL OR (value_id=#{valueId,jdbcType=BIGINT} AND enabled=1))
        """)
    int appendBusinessValueUsage(@Param("scope") AccountingBusinessWriteScope scope,
        @Param("dimCode") String dimCode, @Param("valueCode") String valueCode,
        @Param("valueId") Long valueId, @Param("moduleName") String moduleName);
}

record AuxiliaryTypeNameCandidate(String dimCode, String dimName, String displayName, Integer enabled) {}

record AuxiliaryGroupFact(Long groupId, Long parentGroupId, String groupName) { }

record AuxiliaryGroupValueFact(Long valueId, Long parentGroupId) { }

record AuxiliaryValueNameCandidate(String dimCode, String valueCode, String valueName, Integer enabled, Long valueId) {
    AuxiliaryValueNameCandidate(String dimCode, String valueCode, String valueName, Integer enabled) {
        this(dimCode, valueCode, valueName, enabled, null);
    }
}

record AuxiliaryRuleBusinessCandidate(String versionCode, String subjectScope, String dimTypesJson,
    String requiredCode, Integer allowMulti, String applicableBusinessesJson, String status, String ruleDefinitionJson,
    String ruleNameN1Version) {
    AuxiliaryRuleBusinessCandidate(String versionCode, String subjectScope, String dimTypesJson,
        String requiredCode, Integer allowMulti, String applicableBusinessesJson, String status) {
        this(versionCode, subjectScope, dimTypesJson, requiredCode, allowMulti, applicableBusinessesJson, status, null, null);
    }
}
