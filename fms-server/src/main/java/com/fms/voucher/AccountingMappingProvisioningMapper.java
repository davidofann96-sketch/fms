package com.fms.voucher;

import com.fms.tenant.TenantService.ProvisioningContext;
import com.fms.tenant.TenantTableRouteService.MappingInitializationScope;
import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 仅在01持有本次新建能力的主事务内写入并读回07映射版本。 */
@Mapper
interface AccountingMappingProvisioningMapper {
    String SCOPE = """
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        """;

    @Select(SCOPE + """
        SELECT EXISTS(SELECT 1 FROM `${checked.accountingMappingInitializationTable}` LIMIT 1)
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    boolean hasMappings(@Param("context") ProvisioningContext context);

    @Select(SCOPE + """
        SELECT dim_code FROM `${checked.accountingMappingAuxiliaryTypeTable}`
         WHERE preset=1 AND enabled=1
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<String> findEnabledTypes(@Param("context") ProvisioningContext context);

    @Insert(SCOPE + """
        INSERT INTO `${checked.accountingMappingInitializationTable}` (version_no,mapping_kind,revision)
        VALUES (0,#{kind},1)
        </script>
        """)
    @Options(useGeneratedKeys = true, keyProperty = "key.id", keyColumn = "id", flushCache = Options.FlushCachePolicy.TRUE)
    int insertMaster(@Param("context") ProvisioningContext context, @Param("kind") String kind, @Param("key") Generated key);

    @Insert(SCOPE + """
        INSERT INTO `${checked.accountingMappingInitializationTable}`
          (mapping_id,version_no,mapping_kind,role_key,status,event_type_id,type_version_id,
           valid_from,valid_to,definition_json,source_preset_json)
        VALUES (#{mappingId},1,#{row.kind},#{row.roleKey},'ACTIVE',#{row.eventTypeId},#{row.typeVersionId},
                #{row.validFrom},#{row.validTo},CAST(#{row.definitionJson} AS JSON),CAST(#{row.sourceJson} AS JSON))
        </script>
        """)
    @Options(useGeneratedKeys = true, keyProperty = "key.id", keyColumn = "id", flushCache = Options.FlushCachePolicy.TRUE)
    int insertVersion(@Param("context") ProvisioningContext context, @Param("mappingId") long mappingId,
        @Param("row") MappingRow row, @Param("key") Generated key);

    @Select(SCOPE + """
        SELECT v.id AS versionId,m.id AS mappingId,v.mapping_kind AS kind,v.role_key AS roleKey,
               v.event_type_id AS eventTypeId,v.type_version_id AS typeVersionId,
               v.valid_from AS validFrom,v.valid_to AS validTo,
               v.definition_json AS definitionJson,v.source_preset_json AS sourceJson
          FROM `${checked.accountingMappingInitializationTable}` v
          JOIN `${checked.accountingMappingInitializationTable}` m
            ON m.id=v.mapping_id AND m.mapping_kind=v.mapping_kind
           AND m.version_no=0 AND m.mapping_id IS NULL AND m.revision=1
         WHERE v.id=#{versionId} AND v.version_no=1 AND v.status='ACTIVE'
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Saved findVersion(@Param("context") ProvisioningContext context, @Param("versionId") long versionId);

    @Insert("""
        <script>
        INSERT INTO `${scope.insertMappingTable}` (version_no,mapping_kind,revision)
        VALUES (0,#{scope.kind},1)
        </script>
        """)
    @Options(useGeneratedKeys = true, keyProperty = "key.id", keyColumn = "id", flushCache = Options.FlushCachePolicy.TRUE)
    int insertManualMaster(@Param("scope") MappingInitializationScope scope, @Param("key") Generated key);

    @Insert("""
        <script>
        INSERT INTO `${scope.insertMappingTable}`
          (mapping_id,version_no,mapping_kind,role_key,status,event_type_id,type_version_id,
           valid_from,valid_to,definition_json,source_preset_json)
        VALUES (#{mappingId},1,#{scope.kind},#{row.roleKey},'ACTIVE',#{row.eventTypeId},#{row.typeVersionId},
                #{row.validFrom},#{row.validTo},CAST(#{row.definitionJson} AS JSON),CAST(#{row.sourceJson} AS JSON))
        </script>
        """)
    @Options(useGeneratedKeys = true, keyProperty = "key.id", keyColumn = "id", flushCache = Options.FlushCachePolicy.TRUE)
    int insertManualVersion(@Param("scope") MappingInitializationScope scope, @Param("mappingId") long mappingId,
        @Param("row") MappingRow row, @Param("key") Generated key);

    @Select("""
        <script>
        <bind name="table" value="scope.readMappingTable"/>
        SELECT v.id AS versionId,m.id AS mappingId,v.mapping_kind AS kind,v.role_key AS roleKey,
               v.event_type_id AS eventTypeId,v.type_version_id AS typeVersionId,
               v.valid_from AS validFrom,v.valid_to AS validTo,v.definition_json AS definitionJson,
               v.source_preset_json AS sourceJson,v.version_no AS versionNo,v.status AS status,
               NOT EXISTS (SELECT 1 FROM `${table}` newer WHERE newer.mapping_id=m.id AND newer.version_no&gt;v.version_no) AS latest
          FROM `${table}` v
          JOIN `${table}` m ON m.id=v.mapping_id AND m.mapping_kind=#{scope.kind}
             AND m.version_no=0 AND m.mapping_id IS NULL AND m.revision&gt;0
         WHERE v.version_no&gt;0 AND v.mapping_kind=#{scope.kind}
           AND BINARY JSON_UNQUOTE(JSON_EXTRACT(v.source_preset_json,'$.sourceType'))=BINARY #{origin.sourceType}
           AND BINARY JSON_UNQUOTE(JSON_EXTRACT(v.source_preset_json,'$.presetId'))=BINARY #{origin.presetId}
           AND JSON_TYPE(JSON_EXTRACT(v.source_preset_json,'$.targetYear'))='INTEGER'
           AND BINARY JSON_UNQUOTE(JSON_EXTRACT(v.source_preset_json,'$.targetYear'))=BINARY CAST(#{year} AS CHAR)
         ORDER BY v.id LIMIT 2
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<ManualCopy> findManualCopies(@Param("scope") MappingInitializationScope scope,
        @Param("origin") AccountingMappingProvisioner.Origin origin, @Param("year") int year);

    @Select("""
        <script>
        SELECT dim_code FROM `${scope.readAuxiliaryTypeTable}` WHERE preset=1 AND enabled=1
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<String> findManualEnabledTypes(@Param("scope") MappingInitializationScope scope);

    record ManualCopy(long versionId, long mappingId, String kind, byte[] roleKey, long eventTypeId, long typeVersionId,
                      LocalDate validFrom, LocalDate validTo, String definitionJson, String sourceJson, long versionNo, String status,
                      boolean latest) { }

    record MappingRow(String kind, byte[] roleKey, long eventTypeId, long typeVersionId, LocalDate validFrom,
                      LocalDate validTo, String definitionJson, String sourceJson) { }

    record Saved(long versionId, long mappingId, String kind, byte[] roleKey, long eventTypeId, long typeVersionId,
                 LocalDate validFrom, LocalDate validTo, String definitionJson, String sourceJson) { }

    final class Generated {
        public Long id;
    }
}
