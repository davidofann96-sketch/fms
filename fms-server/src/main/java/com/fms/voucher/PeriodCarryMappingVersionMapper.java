package com.fms.voucher;

import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;
import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 结转采用在同一企业锁和事务中绑定可复用的实际映射版本。 */
@Mapper
interface PeriodCarryMappingVersionMapper {
    BusinessTableAccess READ = BusinessTableAccess.select("accounting_mapping_version");
    BusinessTableAccess INSERT = BusinessTableAccess.insert("accounting_mapping_version");
    BusinessTableAccess AUXILIARY_READ = BusinessTableAccess.select("auxiliary_type");
    String READ_BIND = "<script><bind name='a' value=\"@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_mapping_version')\"/>";
    String WRITE_BIND = "<script><bind name='a' value=\"@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('accounting_mapping_version')\"/>";

    default List<AdoptedMapping> findActive(PeriodBusinessScope scope, String mappingKind, String sourceType,
                                           String presetId, String sourceVersionNo, int targetYear) {
        scope.requireCarryForwardAdoption();
        return PeriodCarryRuleVersionMapper.inScope(scope, READ,
            () -> queryActive(scope, mappingKind, sourceType, presetId, sourceVersionNo, targetYear));
    }

    // 同源映射按本企年度解析。读取至多两条精确候选，供采用端核对正文并拒绝多义复用。
    @Select(READ_BIND + """
        SELECT v.id AS versionId, m.id AS mappingId, v.version_no AS versionNo,
               v.role_key AS roleKey, v.event_type_id AS eventTypeId, v.type_version_id AS typeVersionId,
               v.valid_from AS validFrom, v.valid_to AS validTo,
               v.definition_json AS definitionJson, v.source_preset_json AS sourceJson
          FROM `${scope.getTable(a)}` v
          JOIN `${scope.getTable(a)}` m
            ON m.id=v.mapping_id AND m.mapping_kind=v.mapping_kind
           AND m.version_no=0 AND m.mapping_id IS NULL AND m.revision&gt;0
         WHERE v.version_no&gt;0 AND v.status='ACTIVE' AND v.mapping_kind=#{mappingKind}
           AND JSON_TYPE(JSON_EXTRACT(v.source_preset_json,'$.sourceType'))='STRING'
           AND BINARY JSON_UNQUOTE(JSON_EXTRACT(v.source_preset_json,'$.sourceType'))=BINARY #{sourceType}
           AND JSON_TYPE(JSON_EXTRACT(v.source_preset_json,'$.presetId'))='STRING'
           AND BINARY JSON_UNQUOTE(JSON_EXTRACT(v.source_preset_json,'$.presetId'))=BINARY #{presetId}
           AND JSON_TYPE(JSON_EXTRACT(v.source_preset_json,'$.sourceVersionNo'))='STRING'
           AND BINARY JSON_UNQUOTE(JSON_EXTRACT(v.source_preset_json,'$.sourceVersionNo'))=BINARY #{sourceVersionNo}
           AND JSON_TYPE(JSON_EXTRACT(v.source_preset_json,'$.targetYear'))='INTEGER'
           AND JSON_UNQUOTE(JSON_EXTRACT(v.source_preset_json,'$.targetYear'))=CAST(#{targetYear} AS CHAR)
         ORDER BY v.id LIMIT 2 FOR UPDATE
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<AdoptedMapping> queryActive(@Param("scope") PeriodBusinessScope scope,
        @Param("mappingKind") String mappingKind, @Param("sourceType") String sourceType,
        @Param("presetId") String presetId, @Param("sourceVersionNo") String sourceVersionNo,
        @Param("targetYear") int targetYear);

    default List<String> findEnabledAuxiliaryTypes(PeriodBusinessScope scope, List<String> codes) {
        scope.requireCarryForwardAdoption();
        return PeriodCarryRuleVersionMapper.inScope(scope, AUXILIARY_READ,
            () -> queryEnabledAuxiliaryTypes(scope, codes));
    }

    // 平台类型只能绑定本企仍启用的同码类型，库排序规则不能扩大稳定业务码的匹配范围。
    @Select("""
        <script>
        <bind name="a" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('auxiliary_type')"/>
        SELECT dim_code FROM `${scope.getTable(a)}`
         WHERE enabled=1 AND BINARY dim_code IN
           <foreach collection="codes" item="code" open="(" separator="," close=")">
             BINARY #{code}
           </foreach>
         ORDER BY BINARY dim_code
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<String> queryEnabledAuxiliaryTypes(@Param("scope") PeriodBusinessScope scope,
        @Param("codes") List<String> codes);

    default int insertMaster(PeriodBusinessScope scope, String mappingKind, Generated key) {
        scope.requireCarryForwardAdoption();
        return PeriodCarryRuleVersionMapper.inScope(scope, INSERT, () -> writeMaster(scope, mappingKind, key));
    }

    @Insert(WRITE_BIND + """
        INSERT INTO `${scope.getTable(a)}` (version_no,mapping_kind,revision)
        VALUES (0,#{mappingKind},1)
        </script>
        """)
    @Options(useGeneratedKeys = true, keyProperty = "key.id", keyColumn = "id", flushCache = Options.FlushCachePolicy.TRUE)
    int writeMaster(@Param("scope") PeriodBusinessScope scope, @Param("mappingKind") String mappingKind,
        @Param("key") Generated key);

    default int insertVersion(PeriodBusinessScope scope, long master, String mappingKind, byte[] roleKey,
        long eventTypeId, long typeVersionId, LocalDate validFrom, LocalDate validTo,
        String definitionJson, String sourceJson, Generated key) {
        scope.requireCarryForwardAdoption();
        return PeriodCarryRuleVersionMapper.inScope(scope, INSERT, () -> writeVersion(scope, master, mappingKind,
            roleKey, eventTypeId, typeVersionId, validFrom, validTo, definitionJson, sourceJson, key));
    }

    // 正版本留存本企解析结果和确切平台正文来源，后续生成才能按实际采用版解释历史。
    @Insert(WRITE_BIND + """
        INSERT INTO `${scope.getTable(a)}` (mapping_id,version_no,mapping_kind,role_key,status,event_type_id,
            type_version_id,valid_from,valid_to,definition_json,source_preset_json)
        VALUES (#{master},1,#{mappingKind},#{roleKey},'ACTIVE',#{eventTypeId},#{typeVersionId},
            #{validFrom},#{validTo},CAST(#{definitionJson} AS JSON),CAST(#{sourceJson} AS JSON))
        </script>
        """)
    @Options(useGeneratedKeys = true, keyProperty = "key.id", keyColumn = "id", flushCache = Options.FlushCachePolicy.TRUE)
    int writeVersion(@Param("scope") PeriodBusinessScope scope, @Param("master") long master,
        @Param("mappingKind") String mappingKind, @Param("roleKey") byte[] roleKey,
        @Param("eventTypeId") long eventTypeId, @Param("typeVersionId") long typeVersionId,
        @Param("validFrom") LocalDate validFrom, @Param("validTo") LocalDate validTo,
        @Param("definitionJson") String definitionJson, @Param("sourceJson") String sourceJson,
        @Param("key") Generated key);

    record AdoptedMapping(long versionId, long mappingId, long versionNo, byte[] roleKey,
        Long eventTypeId, Long typeVersionId, LocalDate validFrom, LocalDate validTo, String definitionJson, String sourceJson) { }

    final class Generated {
        public Long id;
    }
}
