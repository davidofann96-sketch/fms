package com.fms.voucher;

import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;
import java.time.LocalDate;
import java.util.List;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 08采用前向规则的07固定写端，只能在原期间采用事务的表操作声明内使用。 */
@Mapper
interface PeriodCarryRuleVersionMapper {
    BusinessTableAccess READ = BusinessTableAccess.select("accounting_rule_version");
    BusinessTableAccess INSERT = BusinessTableAccess.insert("accounting_rule_version");
    BusinessTableAccess SCHEMA = BusinessTableAccess.select("schema_version");
    BusinessTableAccess NATIVE_READ = BusinessTableAccess.select("accounting_period_rule");
    BusinessTableAccess NATIVE_INSERT = BusinessTableAccess.insert("accounting_period_rule");
    String READ_BIND = "<script><bind name='a' value=\"@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_rule_version')\"/>";
    String WRITE_BIND = "<script><bind name='a' value=\"@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('accounting_rule_version')\"/>";

    static <T> T inScope(PeriodBusinessScope scope, BusinessTableAccess access, Supplier<T> query) {
        return inScope(scope, query, access);
    }

    private static <T> T inScope(PeriodBusinessScope scope, Supplier<T> query, BusinessTableAccess... access) {
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            PeriodBusinessScope.requireForSql(scope, access);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            try {
                if (claimed) scope.afterSql(); else scope.close();
            } catch (RuntimeException | Error cleanup) {
                if (failure == null) throw cleanup;
                failure.addSuppressed(cleanup);
            }
        }
    }

    default List<BoundRule> readBoundRules(PeriodBusinessScope scope) {
        scope.requireCarryForwardInput();
        return inScope(scope, () -> queryBoundRules(scope), NATIVE_READ, READ);
    }

    // 原规则与07正版本要同时命中同一原码、主档和本企业。缺任何一段仍返回原规则供明确诊断。
    @Select("""
        <script>
        <bind name="nativeTable" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period_rule')"/>
        <bind name="versionTable" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_rule_version')"/>
        SELECT r.rule_code AS code, r.rule_name AS name, r.enabled + 0 AS enabled, r.system_preset + 0 AS systemPreset,
               r.frequency, r.direction, r.source_scope AS sourceScope,
               r.target_subject_code AS targetCode, r.carry_forward_voucher_mode AS voucherMode,
               r.accounting_rule_id AS declaredRuleId, r.accounting_rule_version_id AS declaredVersionId,
               m.id AS ruleId, v.id AS versionId, v.version_no AS versionNo, v.status,
               v.event_type_id AS eventTypeId, v.type_version_id AS typeVersionId,
               v.valid_from AS validFrom, v.valid_to AS validTo, v.definition_json AS definitionJson
          FROM `${scope.getTable(nativeTable)}` r
          LEFT JOIN `${scope.getTable(versionTable)}` m
            ON m.id=r.accounting_rule_id AND m.version_no=0 AND m.rule_id IS NULL
           AND m.rule_purpose='PERIOD_CARRY_RULE' AND m.owner_module='08'
           AND m.native_rule_resource='PERIOD_CARRY_RULE' AND m.native_rule_code=r.rule_code
          LEFT JOIN `${scope.getTable(versionTable)}` v
            ON v.id=r.accounting_rule_version_id AND v.rule_id=m.id AND v.version_no&gt;0
         ORDER BY r.rule_code
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<BoundRule> queryBoundRules(@Param("scope") PeriodBusinessScope scope);

    record BoundRule(byte[] code, String name, Integer enabled, Integer systemPreset, String frequency, String direction,
                     String sourceScope, byte[] targetCode, String voucherMode, Long declaredRuleId, Long declaredVersionId,
                     Long ruleId, Long versionId, Long versionNo, String status, Long eventTypeId, Long typeVersionId,
                     LocalDate validFrom, LocalDate validTo, String definitionJson) { }

    @Insert("""
        <script><bind name="n" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('accounting_period_rule')"/>
        INSERT INTO `${scope.getTable(n)}`
            (rule_code,rule_name,source_scope,target_subject_code,direction,frequency,carry_forward_voucher_mode,
             enabled,system_preset,accounting_rule_id,accounting_rule_version_id)
        VALUES (#{code},#{row.name},#{row.sourceScope},#{target},#{row.direction},#{row.frequency},
                #{row.voucherMode,jdbcType=VARCHAR},#{row.enabled},1,#{ruleId},#{versionId})
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    int insertAdoptedRule(@Param("scope") PeriodBusinessScope scope, @Param("code") byte[] code,
        @Param("target") byte[] target, @Param("row") PeriodCarryRuleVersionWriter.NativeRule row,
        @Param("ruleId") long ruleId, @Param("versionId") long versionId);

    @Select("""
        <script><bind name="n" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period_rule')"/>
        SELECT rule_name AS name, source_scope AS sourceScope, target_subject_code AS target, direction, frequency,
               carry_forward_voucher_mode AS voucherMode, enabled + 0 AS enabled, system_preset + 0 AS systemPreset,
               accounting_rule_id AS ruleId, accounting_rule_version_id AS versionId
        FROM `${scope.getTable(n)}` WHERE rule_code=#{code}
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    AdoptedRule readAdoptedRule(@Param("scope") PeriodBusinessScope scope, @Param("code") byte[] code);

    record AdoptedRule(String name, String sourceScope, byte[] target, String direction, String frequency,
                       String voucherMode, Integer enabled, Integer systemPreset, Long ruleId, Long versionId) { }

    @Select("""
        <script><bind name="a" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('schema_version')"/>
        SELECT template_sha256 FROM `${scope.getTable(a)}`
        WHERE BINARY template_code=BINARY #{templateCode} FOR UPDATE</script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    String installedSchema(@Param("scope") PeriodBusinessScope scope, @Param("templateCode") String templateCode);

    @Select("""
        <script><bind name="a" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period_rule')"/>
        SELECT rule_code AS code, rule_name AS name FROM `${scope.getTable(a)}`</script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<NativeName> nativeNames(@Param("scope") PeriodBusinessScope scope);

    @Select(READ_BIND + """
        SELECT EXISTS(SELECT 1 FROM `${scope.getTable(a)}` WHERE version_no=0 AND (
            (owner_module='08' AND native_rule_resource='PERIOD_CARRY_RULE' AND native_rule_code=#{code})
            OR (rule_purpose=#{purpose} AND
                (rule_name_n1_key=#{nameKey} OR rule_name_n1_key IS NULL OR n1_algorithm_version IS NULL
                    OR n1_algorithm_version!=#{algorithm} OR capacity_version IS NULL))
            OR (rule_purpose IS NULL AND (owner_module IS NULL OR owner_module='08'))))
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    boolean occupiedOrUnknown(@Param("scope") PeriodBusinessScope scope, @Param("code") byte[] code,
        @Param("purpose") String purpose, @Param("nameKey") byte[] nameKey, @Param("algorithm") String algorithm);

    @Insert(WRITE_BIND + """
        INSERT INTO `${scope.getTable(a)}` (version_no,rule_purpose,owner_module,native_rule_resource,native_rule_code,
            rule_name,rule_name_n1_key,n1_algorithm_version,capacity_version,revision)
        VALUES (0,#{purpose},'08','PERIOD_CARRY_RULE',#{code},#{name},#{nameKey},#{algorithm},#{capacity},1)
        </script>
        """)
    @Options(useGeneratedKeys = true, keyProperty = "key.id", keyColumn = "id", flushCache = Options.FlushCachePolicy.TRUE)
    int insertMaster(@Param("scope") PeriodBusinessScope scope, @Param("purpose") String purpose,
        @Param("code") byte[] code, @Param("name") String name, @Param("nameKey") byte[] nameKey,
        @Param("algorithm") String algorithm, @Param("capacity") String capacity, @Param("key") Generated key);

    @Insert(WRITE_BIND + """
        INSERT INTO `${scope.getTable(a)}` (rule_id,version_no,rule_name,status,event_type_id,type_version_id,
            valid_from,valid_to,priority,definition_json,source_preset_json)
        VALUES (#{master},1,#{name},'ACTIVE',#{event},#{version},#{start},#{end},#{priority},
            CAST(#{definition} AS JSON),CAST(#{source} AS JSON))
        </script>
        """)
    @Options(useGeneratedKeys = true, keyProperty = "key.id", keyColumn = "id", flushCache = Options.FlushCachePolicy.TRUE)
    int insertVersion(@Param("scope") PeriodBusinessScope scope, @Param("master") long master,
        @Param("name") String name, @Param("event") long event, @Param("version") long version,
        @Param("start") LocalDate start, @Param("end") LocalDate end, @Param("priority") int priority,
        @Param("definition") String definition, @Param("source") String source, @Param("key") Generated key);

    @Select(READ_BIND + """
        SELECT v.rule_id AS ruleId,v.version_no AS versionNo,v.id AS versionId,m.native_rule_code AS code,v.source_preset_json AS source
        FROM `${scope.getTable(a)}` v JOIN `${scope.getTable(a)}` m ON m.id=v.rule_id AND m.version_no=0
        WHERE m.owner_module='08' AND m.native_rule_resource='PERIOD_CARRY_RULE' AND v.version_no&gt;0
          AND BINARY JSON_UNQUOTE(JSON_EXTRACT(v.source_preset_json,'$.actorId'))=BINARY #{actor}
          AND BINARY JSON_UNQUOTE(JSON_EXTRACT(v.source_preset_json,'$.command.requestKey'))=BINARY #{requestKey}
          <choose>
            <when test="creationOperationId != null">
              AND BINARY JSON_UNQUOTE(JSON_EXTRACT(v.source_preset_json,'$.creationOperationId'))=BINARY #{creationOperationId}
            </when>
            <otherwise>AND JSON_EXTRACT(v.source_preset_json,'$.creationOperationId') IS NULL</otherwise>
          </choose>
        LIMIT 2 FOR UPDATE
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<Receipt> findReceipts(@Param("scope") PeriodBusinessScope scope, @Param("actor") String actor,
        @Param("requestKey") String requestKey, @Param("creationOperationId") String creationOperationId);

    @Select(READ_BIND + """
        SELECT v.version_no AS versionNo, v.source_preset_json AS source
        FROM `${scope.getTable(a)}` v
        JOIN `${scope.getTable(a)}` m ON m.id=v.rule_id AND m.version_no=0 AND m.rule_id IS NULL
        WHERE v.id=#{versionId} AND v.rule_id=#{ruleId} AND v.version_no&gt;0 AND v.status='ACTIVE'
          AND v.event_type_id=#{eventTypeId} AND v.type_version_id=#{typeVersionId}
          AND m.rule_purpose='PERIOD_CARRY_RULE' AND m.owner_module='08' AND m.native_rule_resource='PERIOD_CARRY_RULE'
          AND m.native_rule_code=#{code}
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<CurrentAdoption> readCurrentAdoption(@Param("scope") PeriodBusinessScope scope, @Param("code") byte[] code,
        @Param("ruleId") long ruleId, @Param("versionId") long versionId,
        @Param("eventTypeId") long eventTypeId, @Param("typeVersionId") long typeVersionId);

    record CurrentAdoption(long versionNo, String source) {}

    final class Generated {
        public Long id;
    }

    final class NativeName {
        public byte[] code;
        public String name;
    }

    final class Receipt {
        public long ruleId;
        public long versionNo;
        public long versionId;
        public byte[] code;
        public String source;
    }
}
