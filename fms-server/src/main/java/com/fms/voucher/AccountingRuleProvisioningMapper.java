package com.fms.voucher;

import com.fms.tenant.TenantService.ProvisioningContext;
import com.fms.tenant.TenantTableRouteService.RuleInitializationScope;
import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 01创建事务写入07企业规则主档和正版本。 */
@Mapper
interface AccountingRuleProvisioningMapper {
    String SCOPE = """
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        """;
    String AUTO_TABLE = SCOPE + """
        <bind name="table" value="checked.accountingRuleInitializationTable"/>
        """;
    String MANUAL_INSERT = """
        <script>
        <bind name="table" value="scope.insertRuleTable"/>
        """;
    String MANUAL_READ = """
        <script>
        <bind name="table" value="scope.readRuleTable"/>
        """;

    @Select(SCOPE + """
        SELECT EXISTS(SELECT 1 FROM `${checked.accountingRuleInitializationTable}` LIMIT 1)
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    boolean hasRules(@Param("context") ProvisioningContext context);

    String INSERT_MASTER = """
        INSERT INTO `${table}`
          (version_no,rule_purpose,owner_module,rule_name,rule_name_n1_key,n1_algorithm_version,capacity_version,revision)
        VALUES (0,#{purpose},#{owner},#{name},#{nameKey},#{algorithm},'1.1.42',1)
        </script>
        """;

    @Insert(AUTO_TABLE + INSERT_MASTER)
    @Options(useGeneratedKeys = true, keyProperty = "key.id", keyColumn = "id", flushCache = Options.FlushCachePolicy.TRUE)
    int insertMaster(@Param("context") ProvisioningContext context, @Param("purpose") String purpose,
        @Param("owner") String owner, @Param("name") String name, @Param("nameKey") byte[] nameKey,
        @Param("algorithm") String algorithm, @Param("key") Generated key);

    @Insert(MANUAL_INSERT + INSERT_MASTER)
    @Options(useGeneratedKeys = true, keyProperty = "key.id", keyColumn = "id", flushCache = Options.FlushCachePolicy.TRUE)
    int insertManualMaster(@Param("scope") RuleInitializationScope scope, @Param("purpose") String purpose,
        @Param("owner") String owner, @Param("name") String name, @Param("nameKey") byte[] nameKey,
        @Param("algorithm") String algorithm, @Param("key") Generated key);

    String INSERT_VERSION = """
        INSERT INTO `${table}`
          (rule_id,version_no,rule_name,status,event_type_id,type_version_id,valid_from,valid_to,priority,definition_json,source_preset_json)
        VALUES (#{ruleId},1,#{row.name},'ACTIVE',#{row.eventTypeId},#{row.typeVersionId},
                #{row.validFrom},#{row.validTo},#{row.priority},CAST(#{row.definitionJson} AS JSON),CAST(#{row.sourceJson} AS JSON))
        </script>
        """;

    @Insert(AUTO_TABLE + INSERT_VERSION)
    @Options(useGeneratedKeys = true, keyProperty = "key.id", keyColumn = "id", flushCache = Options.FlushCachePolicy.TRUE)
    int insertVersion(@Param("context") ProvisioningContext context, @Param("ruleId") long ruleId,
        @Param("row") VersionRow row, @Param("key") Generated key);

    @Insert(MANUAL_INSERT + INSERT_VERSION)
    @Options(useGeneratedKeys = true, keyProperty = "key.id", keyColumn = "id", flushCache = Options.FlushCachePolicy.TRUE)
    int insertManualVersion(@Param("scope") RuleInitializationScope scope, @Param("ruleId") long ruleId,
        @Param("row") VersionRow row, @Param("key") Generated key);

    String READ_VERSION = """
        SELECT v.id AS versionId,m.id AS ruleId,m.rule_purpose AS purpose,m.owner_module AS owner,
               v.rule_name AS name,m.rule_name_n1_key AS nameKey,m.n1_algorithm_version AS algorithm,
               v.event_type_id AS eventTypeId,v.type_version_id AS typeVersionId,
               v.valid_from AS validFrom,v.valid_to AS validTo,v.priority,
               v.definition_json AS definitionJson,v.source_preset_json AS sourceJson
          FROM `${table}` v
          JOIN `${table}` m
            ON m.id=v.rule_id AND m.version_no=0 AND m.rule_id IS NULL AND m.revision=1
           AND m.native_rule_resource IS NULL AND m.native_rule_code IS NULL AND m.capacity_version='1.1.42'
           AND BINARY m.rule_name=BINARY v.rule_name
         WHERE v.version_no=1 AND v.status='ACTIVE'
        """;

    @Select(AUTO_TABLE + READ_VERSION + """
           AND v.id=#{versionId}
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Saved findVersion(@Param("context") ProvisioningContext context, @Param("versionId") long versionId);

    @Select(MANUAL_READ + READ_VERSION + """
           AND m.id=#{ruleId}
           AND NOT EXISTS (SELECT 1 FROM `${table}` n WHERE n.rule_id=m.id AND n.version_no&gt;v.version_no)
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Saved findManualVersion(@Param("scope") RuleInitializationScope scope, @Param("ruleId") long ruleId);

    @Select(MANUAL_READ + """
        SELECT m.id FROM `${table}` m
         WHERE m.version_no=0 AND ((m.rule_purpose=#{purpose} AND m.rule_name_n1_key=#{nameKey})
            OR EXISTS (SELECT 1 FROM `${table}` v WHERE v.rule_id=m.id AND v.version_no&gt;0
                 AND BINARY JSON_UNQUOTE(JSON_EXTRACT(v.source_preset_json,'$.sourceType'))=BINARY #{source.sourceType}
                 AND BINARY JSON_UNQUOTE(JSON_EXTRACT(v.source_preset_json,'$.presetId'))=BINARY #{source.presetId}))
         ORDER BY m.id LIMIT 2
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<Long> findManualCandidates(@Param("scope") RuleInitializationScope scope, @Param("purpose") String purpose,
        @Param("nameKey") byte[] nameKey, @Param("source") AccountingRuleProvisioner.Origin source);

    record VersionRow(String name, long eventTypeId, long typeVersionId, LocalDate validFrom, LocalDate validTo,
                      int priority, String definitionJson, String sourceJson) { }

    record Saved(long versionId, long ruleId, String purpose, String owner, String name, byte[] nameKey, String algorithm,
                 long eventTypeId, long typeVersionId, LocalDate validFrom, LocalDate validTo, int priority,
                 String definitionJson, String sourceJson) { }

    final class Generated {
        public Long id;
    }
}
