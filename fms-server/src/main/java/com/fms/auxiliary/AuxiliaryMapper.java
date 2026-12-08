package com.fms.auxiliary;

import com.fms.common.exception.BusinessException;
import com.fms.auxiliary.AuxiliaryManagementAccessService.SqlOperation;
import com.fms.period.PeriodIdentifierTypeHandler;
import com.fms.tenant.TenantLifecycleFenceException;
import java.math.BigDecimal;
import java.util.List;
import java.util.EnumSet;
import java.util.Set;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.type.IntegerTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.springframework.http.HttpStatus;

/** 辅助组、值、规则及必要引用的固定表映射。所有生产入口经原动作Access逐SQL核验。 */
@Mapper
public interface AuxiliaryMapper {
    String VALUE_LIST_FILTER = """
          FROM `${access.auxiliaryValueTable}`
         WHERE dim_code=#{dimCode} AND BINARY dim_code=BINARY #{dimCode}
         <if test="parentGroupId != null">AND parent_group_id=#{parentGroupId,jdbcType=BIGINT}</if>
         <if test="enabled != null">AND enabled=#{enabled,jdbcType=BOOLEAN}</if>
        """;

    default List<AuxiliaryGroupRow> findGroups(AuxiliaryManagementAccessService.Access access, String dimCode) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.GROUP_SELECT,
            () -> queryGroups(access, dimCode));
    }

    default List<AuxiliaryGroupRow> findGroupsByName(AuxiliaryManagementAccessService.Access access,
        String dimCode, String groupName) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.GROUP_SELECT,
            () -> queryGroupsByName(access, dimCode, groupName));
    }

    default List<AuxiliaryGroupRow> findGroupById(AuxiliaryManagementAccessService.Access access, long groupId) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.GROUP_SELECT,
            () -> queryGroupById(access, groupId));
    }

    default long insertGroup(AuxiliaryManagementAccessService.Access access, GroupInsert row) {
        int affected = access.execute(AuxiliaryManagementAccessService.SqlOperation.GROUP_INSERT,
            () -> insertGroupRow(access, row));
        if (affected != 1 || row.groupId == null || row.groupId <= 0) {
            throw new IllegalStateException("辅助分组插入未生成唯一有效ID");
        }
        return row.groupId;
    }

    default List<AuxiliaryValueRow> findValues(AuxiliaryManagementAccessService.Access access, String dimCode) {
        return findValues(access, dimCode, null);
    }

    default List<AuxiliaryValueRow> findValues(AuxiliaryManagementAccessService.Access access, String dimCode,
        Long parentGroupId) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.VALUE_SELECT,
            () -> queryValues(access, dimCode, parentGroupId, null, null, null));
    }

    default List<AuxiliaryValueRow> findValuePage(AuxiliaryManagementAccessService.Access access, String dimCode,
        Long parentGroupId, Boolean enabled, long offset, int pageSize) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.VALUE_SELECT,
            () -> queryValues(access, dimCode, parentGroupId, enabled, offset, pageSize));
    }

    default long countValues(AuxiliaryManagementAccessService.Access access, String dimCode,
        Long parentGroupId, Boolean enabled) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.VALUE_SELECT,
            () -> queryValueCount(access, dimCode, parentGroupId, enabled));
    }

    default List<AuxiliaryValueRow> findAllValuesForTypeList(AuxiliaryManagementAccessService.Access access) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.VALUE_SELECT,
            () -> queryAllValuesForTypeList(access));
    }

    default List<AuxiliaryValueRow> findValueById(AuxiliaryManagementAccessService.Access access, long valueId,
        boolean lock) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.VALUE_SELECT,
            () -> lock ? queryValueByIdForUpdate(access, valueId) : queryValueById(access, valueId));
    }

    default List<AuxiliaryValueRow> findExternalSuggestionTarget(
        AuxiliaryManagementAccessService.Access access) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.EXTERNAL_SUGGESTION_TARGET_SELECT,
            () -> queryExternalSuggestionTarget(access));
    }

    default List<AuxiliaryValueRow> findValueByCode(AuxiliaryManagementAccessService.Access access,
        String dimCode, String valueCode) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.VALUE_SELECT,
            () -> queryValueByCode(access, dimCode, valueCode));
    }

    default long insertValue(AuxiliaryManagementAccessService.Access access, ValueInsert row) {
        byte[] nameKey = requireAvailableValueNameKey(access, row.dimCode, row.valueName, 0);
        int affected = access.execute(AuxiliaryManagementAccessService.SqlOperation.VALUE_INSERT,
            () -> insertValueRow(access, row, nameKey, AuxiliaryValueNameKey.ALGORITHM_VERSION));
        if (affected != 1 || row.valueId == null || row.valueId <= 0) {
            throw new IllegalStateException("辅助值插入未生成唯一有效ID");
        }
        verifyValueNameKey(access, row.valueId, row.valueName, nameKey);
        return row.valueId;
    }

    default int updateValueDetails(AuxiliaryManagementAccessService.Access access, long valueId, String valueName,
        Long parentGroupId, String remark, String updatedAt) {
        var matches = findValueById(access, valueId, true);
        if (matches.isEmpty()) return 0;
        if (matches.size() != 1) throw new TenantLifecycleFenceException("辅助值更新目标不唯一");
        return updateValueDetails(access, matches.getFirst(), valueName, parentGroupId, remark, updatedAt);
    }

    default int updateValueDetails(AuxiliaryManagementAccessService.Access access, AuxiliaryValueRow current,
        String valueName, Long parentGroupId, String remark, String updatedAt) {
        byte[] nameKey = current.valueName().equals(valueName) ? null
            : requireAvailableValueNameKey(access, current.dimCode(), valueName, current.valueId());
        int updated = access.execute(AuxiliaryManagementAccessService.SqlOperation.VALUE_UPDATE,
            () -> updateValueDetailsRow(access, current, valueName, nameKey,
                AuxiliaryValueNameKey.ALGORITHM_VERSION, parentGroupId, remark, updatedAt));
        if (updated == 1 && nameKey != null) verifyValueNameKey(access, current.valueId(), valueName, nameKey);
        return updated;
    }

    private byte[] requireAvailableValueNameKey(AuxiliaryManagementAccessService.Access access,
        String dimCode, String name, long excludedId) {
        byte[] key = AuxiliaryValueNameKey.forNewName(name);
        AuxiliaryValueNameKey.requireInstalled(access.execute(AuxiliaryManagementAccessService.SqlOperation.VALUE_NAME_SCHEMA,
            () -> queryValueNameSchemaDigest(access, AuxiliaryValueNameKey.SCHEMA_VERSION)));
        if (access.execute(AuxiliaryManagementAccessService.SqlOperation.VALUE_SELECT,
            () -> queryValueNameKeyOccupied(access, dimCode, key, excludedId))) {
            throw new BusinessException(2106, "维度值名称不可用", HttpStatus.BAD_REQUEST);
        }
        return key;
    }

    private void verifyValueNameKey(AuxiliaryManagementAccessService.Access access, long valueId, String name,
        byte[] key) {
        if (!access.execute(AuxiliaryManagementAccessService.SqlOperation.VALUE_SELECT,
            () -> queryValueNameKeyMatches(access, valueId, name, key, AuxiliaryValueNameKey.ALGORITHM_VERSION))) {
            throw new TenantLifecycleFenceException("辅助值名称键写入后不一致");
        }
    }

    default int updateValueEnabled(AuxiliaryManagementAccessService.Access access, long valueId,
        boolean enabled, String updatedAt) {
        var rows = findValueById(access, valueId, true);
        if (rows.isEmpty()) return 0;
        if (rows.size() != 1) throw new IllegalStateException("辅助值状态更新目标不唯一");
        return updateValueEnabled(access, rows.getFirst(), enabled, updatedAt);
    }

    default int updateValueEnabled(AuxiliaryManagementAccessService.Access access, AuxiliaryValueRow current,
        boolean enabled, String updatedAt) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.VALUE_UPDATE,
            () -> updateValueEnabledRow(access, current, enabled ? 1 : 0, updatedAt));
    }

    default int deleteValue(AuxiliaryManagementAccessService.Access access, long valueId) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.VALUE_DELETE,
            () -> deleteValueRow(access, valueId));
    }

    default void requireProjectParentSchema(AuxiliaryManagementAccessService.Access access) {
        access.requireProjectParentSchema(() -> projectParentSchemaDigest(access, AuxiliaryProjectTree.VERSION));
    }

    record ProjectLink(long id, Long parentId, Long actualParentId) { }

    @Select("""
        SELECT template_sha256 FROM `${access.projectParentSchemaTable}`
        WHERE BINARY template_code=BINARY #{version}
          AND EXISTS (SELECT 1 FROM information_schema.columns
             WHERE table_schema=DATABASE() AND BINARY table_name=BINARY #{access.auxiliaryValueTable}
               AND column_name='project_parent_value_id' AND data_type='bigint'
               AND column_type NOT LIKE '%unsigned%' AND is_nullable='YES' AND column_default IS NULL
               AND extra='')
          AND (SELECT COUNT(*)=1 AND MIN(non_unique)=1 AND MIN(seq_in_index)=1
                  AND MIN(column_name)='project_parent_value_id' AND COUNT(sub_part)=0
               FROM information_schema.statistics WHERE table_schema=DATABASE()
                 AND BINARY table_name=BINARY #{access.auxiliaryValueTable} AND index_name='idx_project_parent_value')
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    String projectParentSchemaDigest(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("version") String version);

    @Select("""
        SELECT value_id, dim_code, project_parent_value_id, enabled FROM `${access.auxiliaryValueTable}`
        WHERE BINARY dim_code=BINARY 'PROJECT' OR project_parent_value_id IS NOT NULL
        """)
    @ConstructorArgs({@Arg(column = "value_id", javaType = long.class), @Arg(column = "dim_code", javaType = String.class),
        @Arg(column = "project_parent_value_id", javaType = Long.class), @Arg(column = "enabled", javaType = int.class)})
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<AuxiliaryProjectTree.Node> queryProjectTree(@Param("access") AuxiliaryManagementAccessService.Access access);

    @Select("""
        <script>
        SELECT c.value_id, c.project_parent_value_id, p.value_id AS actual_parent_id
        FROM `${access.auxiliaryValueTable}` c LEFT JOIN `${access.auxiliaryValueTable}` p
          ON p.value_id=c.project_parent_value_id AND BINARY p.dim_code=BINARY 'PROJECT'
        WHERE BINARY c.dim_code=BINARY 'PROJECT' AND c.value_id IN
        <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
        </script>
        """)
    @ConstructorArgs({@Arg(column = "value_id", javaType = long.class),
        @Arg(column = "project_parent_value_id", javaType = Long.class), @Arg(column = "actual_parent_id", javaType = Long.class)})
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<ProjectLink> queryProjectLinks(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("ids") List<Long> ids);

    @Select("""
        SELECT EXISTS(SELECT 1 FROM `${access.auxiliaryValueTable}` WHERE project_parent_value_id=#{id})
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    boolean queryIncomingProjectLink(@Param("access") AuxiliaryManagementAccessService.Access access, @Param("id") long id);

    @Update("""
        UPDATE `${access.auxiliaryValueUpdateTable}` SET project_parent_value_id=#{parentId,jdbcType=BIGINT}
        WHERE value_id=#{id} AND BINARY dim_code=BINARY 'PROJECT'
        """)
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    int updateProjectParent(@Param("access") AuxiliaryManagementAccessService.Access access, @Param("id") long id,
        @Param("parentId") Long parentId);

    default List<AuxiliaryRuleRow> findRules(AuxiliaryManagementAccessService.Access access) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.RULE_SELECT,
            () -> queryRules(access));
    }

    default List<AuxiliaryRuleRow> findRulesByVersion(AuxiliaryManagementAccessService.Access access,
        String versionCode) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.RULE_SELECT,
            () -> queryRulesByVersion(access, versionCode));
    }

    default List<RuleListVersion> findRuleListVersions(AuxiliaryManagementAccessService.Access access,
        Integer year, String versionCode) {
        return access.execute(Set.of(SqlOperation.SUBJECT_VERSION_SELECT, SqlOperation.SUBJECT_YEAR_VERSION_SELECT),
            () -> queryRuleListVersions(access, year, versionCode));
    }

    @Select("""
        <script>
        SELECT yv.year, yv.version_code
          FROM `${access.accountingSubjectYearVersionTable}` yv
          INNER JOIN `${access.accountingSubjectVersionTable}` v
            ON v.version_code=yv.version_code AND BINARY v.version_code=BINARY yv.version_code
         WHERE v.code_retired=0 AND v.origin_year&gt;0 AND yv.year BETWEEN 1000 AND 9999
        <if test="year != null">AND yv.year=#{year}</if>
        <choose>
          <when test="versionCode != null">
            AND yv.version_code=#{versionCode} AND BINARY yv.version_code=BINARY #{versionCode}
            AND ((yv.active_year=yv.year AND BINARY yv.status='启用' AND BINARY v.lifecycle_status='ACTIVE')
              OR (yv.active_year IS NULL AND BINARY yv.status='停用'
                AND BINARY v.lifecycle_status IN ('DRAFT','ACTIVE')))
          </when>
          <otherwise>
            AND yv.active_year=yv.year AND BINARY yv.status='启用' AND BINARY v.lifecycle_status='ACTIVE'
          </otherwise>
        </choose>
        ORDER BY yv.year, BINARY yv.version_code LIMIT 2
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "year", javaType = Integer.class),
        @Arg(column = "version_code", javaType = String.class)
    })
    List<RuleListVersion> queryRuleListVersions(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("year") Integer year, @Param("versionCode") String versionCode);

    record RuleListVersion(Integer year, String versionCode) { }

    default List<AuxiliaryRuleRow> findRuleById(AuxiliaryManagementAccessService.Access access, long ruleId,
        boolean lock) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.RULE_SELECT,
            () -> lock ? queryRuleByIdForUpdate(access, ruleId) : queryRuleById(access, ruleId));
    }

    default List<AuxiliaryRuleRow> findRuleByName(AuxiliaryManagementAccessService.Access access, String ruleName) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.RULE_SELECT,
            () -> queryRuleByName(access, ruleName));
    }

    default long insertRule(AuxiliaryManagementAccessService.Access access, RuleInsert row) {
        int affected = access.execute(AuxiliaryManagementAccessService.SqlOperation.RULE_INSERT,
            () -> insertRuleRow(access, row));
        if (affected != 1 || row.ruleId == null || row.ruleId <= 0) {
            throw new IllegalStateException("辅助规则插入未生成唯一有效ID");
        }
        return row.ruleId;
    }

    default long insertCompleteRule(AuxiliaryManagementAccessService.Access access, CompleteRuleInsert row) {
        int affected = access.execute(SqlOperation.RULE_INSERT, () -> insertCompleteRuleRow(access, row));
        if (affected != 1 || row.ruleId == null || row.ruleId <= 0) {
            throw new TenantLifecycleFenceException("完整辅助规则未生成唯一有效ID");
        }
        return row.ruleId;
    }

    default String findRuleDefinitionSchemaDigest(AuxiliaryManagementAccessService.Access access, String templateCode) {
        return access.execute(SqlOperation.RULE_DEFINITION_SCHEMA, () -> queryRuleDefinitionSchemaDigest(access, templateCode));
    }

    default boolean matchesCompleteRuleNameKey(AuxiliaryManagementAccessService.Access access, long ruleId, byte[] key) {
        return access.execute(SqlOperation.RULE_SELECT, () -> queryCompleteRuleNameKeyMatches(access, ruleId, key));
    }

    default void updateCompleteRule(AuxiliaryManagementAccessService.Access access, long ruleId, String name,
        byte[] nameKey, String definitionJson, String businessesJson, String updatedAt) {
        int affected = access.execute(SqlOperation.RULE_UPDATE, () -> updateCompleteRuleRow(access, ruleId,
            name, nameKey, definitionJson, businessesJson, updatedAt));
        if (affected != 1) throw new TenantLifecycleFenceException("完整辅助规则编辑未写入唯一目标");
    }

    default int updateRuleStatus(AuxiliaryManagementAccessService.Access access, long ruleId, String status,
        String updatedAt) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.RULE_UPDATE,
            () -> updateRuleStatusRow(access, ruleId, status, updatedAt));
    }

    default int deleteRule(AuxiliaryManagementAccessService.Access access, long ruleId) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.RULE_DELETE,
            () -> deleteRuleRow(access, ruleId));
    }

    default List<AuxiliaryRuleChangeRow> findLatestRuleChange(AuxiliaryManagementAccessService.Access access,
        long ruleId, String versionCode) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.RULE_CHANGE_SELECT,
            () -> queryLatestRuleChange(access, ruleId, versionCode));
    }

    default List<AuxiliaryRuleChangeRow> findFirstRuleChange(AuxiliaryManagementAccessService.Access access,
        long ruleId, String versionCode) {
        return access.execute(SqlOperation.RULE_CHANGE_SELECT, () -> queryFirstRuleChange(access, ruleId, versionCode));
    }

    default List<AuxiliaryRuleChangeRow> findRuleChangeHistory(AuxiliaryManagementAccessService.Access access,
        long ruleId) {
        return access.execute(SqlOperation.RULE_CHANGE_SELECT, () -> queryRuleChangeHistory(access, ruleId));
    }

    default List<AuxiliaryRuleChangeRow> findRuleChangeById(AuxiliaryManagementAccessService.Access access,
        long changeId) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.RULE_CHANGE_SELECT,
            () -> queryRuleChangeById(access, changeId));
    }

    default long appendRuleChange(AuxiliaryManagementAccessService.Access access, RuleChangeInsert row) {
        int affected = access.execute(AuxiliaryManagementAccessService.SqlOperation.RULE_CHANGE_INSERT,
            () -> insertRuleChangeRow(access, row));
        if (affected != 1 || row.changeId == null || row.changeId <= 0) {
            throw new IllegalStateException("辅助规则历史追加未生成唯一有效ID");
        }
        return row.changeId;
    }

    default List<AssetDimensionConfigRow> readAssetDimensionConfig(AuxiliaryManagementAccessService.Access access) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_ASSET_CONFIG,
            () -> queryAssetDimensionConfig(access));
    }

    default List<ValueReferenceRow> findVoucherDimensionReferences(AuxiliaryManagementAccessService.Access access,
        String dimCode) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_VOUCHER,
            () -> queryVoucherDimensionReferences(access, dimCode));
    }

    default List<ValueReferenceRow> findInitialDimensionReferences(AuxiliaryManagementAccessService.Access access,
        String dimCode) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_INITIAL_DETAIL,
            () -> queryInitialDimensionReferences(access, dimCode));
    }

    default List<ValueReferenceRow> findAssetDimensionReferences(AuxiliaryManagementAccessService.Access access,
        String dimCode) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_ASSET,
            () -> queryAssetDimensionReferences(access, dimCode));
    }

    default List<ValueReferenceRow> findFundDimensionReferences(AuxiliaryManagementAccessService.Access access,
        String dimCode) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_FUND,
            () -> queryFundDimensionReferences(access, dimCode));
    }

    default List<ValueReferenceRow> findEmployeeDimensionReferences(AuxiliaryManagementAccessService.Access access) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_EMPLOYEE,
            () -> queryEmployeeDimensionReferences(access));
    }

    default List<ValueReferenceRow> findVoucherTemplateDimensionReferences(
        AuxiliaryManagementAccessService.Access access, String dimCode) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_VOUCHER_TEMPLATE,
            () -> queryVoucherTemplateDimensionReferences(access, dimCode));
    }

    default List<ValueReferenceRow> findVoucherValueReferences(AuxiliaryManagementAccessService.Access access,
        String dimCode, String valueCode) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_VOUCHER,
            () -> queryVoucherValueReferences(access, dimCode, valueCode));
    }

    default List<ValueReferenceRow> findInitialValueReferences(AuxiliaryManagementAccessService.Access access,
        String dimCode, String valueCode) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_INITIAL_DETAIL,
            () -> queryInitialValueReferences(access, dimCode, valueCode));
    }

    default boolean hasStableCombinationValueReference(AuxiliaryManagementAccessService.Access access, long valueId) {
        return access.execute(Set.of(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_INITIAL_COMBINATION_VALUE,
            AuxiliaryManagementAccessService.SqlOperation.REFERENCE_VOUCHER_COMBINATION_VALUE),
            () -> queryStableCombinationValueReference(access, valueId));
    }

    default List<ValueReferenceRow> findAssetValueReferences(AuxiliaryManagementAccessService.Access access,
        String dimCode, String valueCode) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_ASSET,
            () -> queryAssetValueReferences(access, dimCode, valueCode));
    }

    default boolean hasStableAssetValueReference(AuxiliaryManagementAccessService.Access access,
        String dimCode, long valueId) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_ASSET,
            () -> queryStableAssetValueReference(access, dimCode, valueId));
    }

    default List<ValueReferenceRow> findFundValueReferences(AuxiliaryManagementAccessService.Access access,
        String dimCode, String valueCode) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_FUND,
            () -> queryFundValueReferences(access, dimCode, valueCode));
    }

    default List<ValueReferenceRow> findEmployeeValueReferences(AuxiliaryManagementAccessService.Access access,
        String dimCode, String valueCode) {
        if (!"EMPLOYEE".equals(dimCode)) return List.of();
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_EMPLOYEE,
            () -> queryEmployeeValueReferences(access, valueCode));
    }

    default boolean hasUnverifiedEmployeeAssociations(AuxiliaryManagementAccessService.Access access) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_EMPLOYEE_ASSOCIATION,
            () -> queryUnverifiedEmployeeAssociations(access));
    }

    default List<ValueReferenceRow> findVoucherTemplateValueReferences(AuxiliaryManagementAccessService.Access access,
        String dimCode, String valueCode) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_VOUCHER_TEMPLATE,
            () -> queryVoucherTemplateValueReferences(access, dimCode, valueCode));
    }

    // 仅解析原规则精确指向的末级科目。其他范围及身份不完整的旧来源由响应保留未知。
    String IMPACT_SUBJECT = """
        FROM `${access.auxiliaryRuleTable}` r
        JOIN `${access.accountingSubjectVersionTable}` v ON BINARY v.version_code=BINARY r.version_code
            AND v.code_retired=0 AND BINARY v.lifecycle_status IN ('ACTIVE','DRAFT')
        JOIN `${access.accountingSubjectYearVersionTable}` y ON BINARY y.version_code=BINARY v.version_code
            AND y.year=v.origin_year AND y.year>0 AND BINARY y.status IN ('启用','停用')
        JOIN `${access.accountingSubjectTable}` s ON s.year=y.year AND BINARY s.version_code=BINARY y.version_code
            AND BINARY s.subject_code=BINARY r.subject_scope AND s.leaf=1
            AND s.subject_id>0 AND s.stable_subject_id>0
        """;

    String IMPACT_SCOPE_FILTER = """
        WHERE r.rule_id=#{rule.id} AND BINARY r.version_code=BINARY #{rule.versionCode}
          AND BINARY r.subject_scope=BINARY #{rule.subjectScope}
          AND NOT EXISTS (SELECT 1 FROM `${access.accountingSubjectYearVersionTable}` other_year
              WHERE BINARY other_year.version_code=BINARY v.version_code AND other_year.year<>y.year)
          AND NOT EXISTS (SELECT 1 FROM `${access.accountingSubjectYearEventTable}` year_event
              WHERE BINARY year_event.version_code=BINARY v.version_code AND year_event.year<>y.year)
          AND NOT EXISTS (SELECT 1 FROM `${access.accountingSubjectTable}` child
              WHERE child.year=s.year AND BINARY child.version_code=BINARY s.version_code
                AND BINARY child.parent_code=BINARY s.subject_code)
          AND NOT EXISTS (SELECT 1 FROM `${access.accountingSubjectTable}` other_scope
              WHERE other_scope.year=s.year AND BINARY other_scope.version_code=BINARY s.version_code
                AND (BINARY other_scope.category=BINARY r.subject_scope
                     OR BINARY other_scope.subject_name=BINARY r.subject_scope))
        """;

    default List<AuxiliaryRuleImpactItemResponse.Source> findSealedRuleSources(
        AuxiliaryManagementAccessService.Access access, AuxiliaryRuleRecord rule) {
        return access.execute(EnumSet.of(SqlOperation.RULE_SELECT, SqlOperation.SUBJECT_VERSION_SELECT,
            SqlOperation.SUBJECT_YEAR_VERSION_SELECT, SqlOperation.SUBJECT_YEAR_EVENT_SELECT,
            SqlOperation.SUBJECT_SELECT, SqlOperation.REFERENCE_INITIAL, SqlOperation.INITIAL_YEAR_STATE_SELECT,
            SqlOperation.PERIOD_SELECT, SqlOperation.ENABLED_PERIOD_SELECT), () -> querySealedRuleSources(access, rule));
    }

    String SEALED_IMPACT_SELECT = """
        SELECT 'SEALED' AS source_state, s.year, s.version_code, s.subject_code, s.subject_id, s.stable_subject_id,
               b.period_id, NULL AS voucher_id, NULL AS entry_id
        """;

    String SEALED_IMPACT_JOINS = """
        JOIN `${access.initialBalanceTable}` b ON b.year=s.year AND BINARY b.version_code=BINARY s.version_code
            AND BINARY b.subject_code=BINARY s.subject_code
        JOIN `${access.initialYearStateTable}` ys ON ys.year=b.year AND ys.sealed=1
        JOIN `${access.enabledPeriodTable}` anchor ON anchor.year=b.year AND anchor.period_id=b.period_id
        JOIN `${access.accountingPeriodTable}` p ON p.id=b.period_id AND p.year=b.year AND p.month BETWEEN 1 AND 12
        """;

    @Select(SEALED_IMPACT_SELECT + IMPACT_SUBJECT + SEALED_IMPACT_JOINS + IMPACT_SCOPE_FILTER + """
          AND JSON_CONTAINS(r.applicable_businesses_json, JSON_QUOTE('期初'))
          AND OCTET_LENGTH(b.period_id)>0
        ORDER BY s.year, b.period_id, BINARY s.subject_code
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "ruleImpactSource")
    @ConstructorArgs({@Arg(column="source_state", javaType=String.class), @Arg(column="year", javaType=int.class),
        @Arg(column="version_code", javaType=String.class), @Arg(column="subject_code", javaType=String.class),
        @Arg(column="subject_id", javaType=String.class), @Arg(column="stable_subject_id", javaType=String.class),
        @Arg(column="period_id", javaType=String.class, typeHandler=PeriodIdentifierTypeHandler.class),
        @Arg(column="voucher_id", javaType=String.class), @Arg(column="entry_id", javaType=String.class)})
    List<AuxiliaryRuleImpactItemResponse.Source> querySealedRuleSources(
        @Param("access") AuxiliaryManagementAccessService.Access access, @Param("rule") AuxiliaryRuleRecord rule);

    default List<AuxiliaryRuleImpactItemResponse.Source> findPostedRuleSources(
        AuxiliaryManagementAccessService.Access access, AuxiliaryRuleRecord rule) {
        return access.execute(EnumSet.of(SqlOperation.RULE_SELECT, SqlOperation.SUBJECT_VERSION_SELECT,
            SqlOperation.SUBJECT_YEAR_VERSION_SELECT, SqlOperation.SUBJECT_YEAR_EVENT_SELECT,
            SqlOperation.SUBJECT_SELECT, SqlOperation.REFERENCE_VOUCHER_HEADER, SqlOperation.REFERENCE_VOUCHER_ENTRY,
            SqlOperation.PERIOD_SELECT), () -> queryPostedRuleSources(access, rule));
    }

    String POSTED_IMPACT_SELECT = """
        SELECT 'POSTED' AS source_state, s.year, s.version_code, s.subject_code, s.subject_id, s.stable_subject_id,
               h.period_id, h.voucher_id, e.entry_id
        """;

    String POSTED_IMPACT_JOINS = """
        JOIN `${access.voucherEntryTable}` e ON BINARY e.subject_code=BINARY s.subject_code AND e.entry_id>0
        JOIN `${access.voucherTable}` h ON h.voucher_id=e.voucher_id AND h.voucher_id>0 AND h.year=s.year
            AND BINARY h.version_code=BINARY s.version_code AND BINARY h.status=BINARY '已记账'
            AND h.ever_posted=1 AND h.entries_is_null=0
        JOIN `${access.accountingPeriodTable}` p ON p.id=h.period_id AND p.year=h.year AND p.month=h.month
            AND p.month BETWEEN 1 AND 12
        """;

    @Select(POSTED_IMPACT_SELECT + IMPACT_SUBJECT + POSTED_IMPACT_JOINS + IMPACT_SCOPE_FILTER + """
          AND JSON_CONTAINS(r.applicable_businesses_json, JSON_QUOTE('凭证'))
          AND OCTET_LENGTH(h.period_id)>0
        ORDER BY s.year, h.voucher_id, e.entry_id
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("ruleImpactSource")
    List<AuxiliaryRuleImpactItemResponse.Source> queryPostedRuleSources(
        @Param("access") AuxiliaryManagementAccessService.Access access, @Param("rule") AuxiliaryRuleRecord rule);

    String COMPLETE_IMPACT_SUBJECT = "FROM `${access.accountingSubjectTable}` s\n";

    String COMPLETE_IMPACT_FILTER = """
        WHERE s.year=#{year} AND BINARY s.version_code=BINARY #{versionCode}
          AND s.enabled=1 AND s.leaf=1 AND s.subject_id>0 AND s.stable_subject_id>0
          AND s.stable_subject_id IN
          <foreach collection="subjectIds" item="subjectId" open="(" separator="," close=")">
              #{subjectId}
          </foreach>
        """;

    default List<AuxiliaryRuleImpactItemResponse.Source> findCompleteRuleSources(
        AuxiliaryManagementAccessService.Access access, int year, String versionCode, Set<Long> subjectIds,
        boolean initial) {
        if (subjectIds.isEmpty()) return List.of();
        if (initial) {
            return access.execute(EnumSet.of(SqlOperation.SUBJECT_SELECT, SqlOperation.REFERENCE_INITIAL,
                SqlOperation.INITIAL_YEAR_STATE_SELECT, SqlOperation.PERIOD_SELECT, SqlOperation.ENABLED_PERIOD_SELECT),
                () -> querySealedCompleteRuleSources(access, year, versionCode, subjectIds));
        }
        return access.execute(EnumSet.of(SqlOperation.SUBJECT_SELECT, SqlOperation.REFERENCE_VOUCHER_HEADER,
            SqlOperation.REFERENCE_VOUCHER_ENTRY, SqlOperation.PERIOD_SELECT),
            () -> queryPostedCompleteRuleSources(access, year, versionCode, subjectIds));
    }

    @Select("<script>\n" + SEALED_IMPACT_SELECT + COMPLETE_IMPACT_SUBJECT + SEALED_IMPACT_JOINS
        + COMPLETE_IMPACT_FILTER + """
          AND OCTET_LENGTH(b.period_id)>0
        ORDER BY b.period_id, BINARY s.subject_code
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("ruleImpactSource")
    List<AuxiliaryRuleImpactItemResponse.Source> querySealedCompleteRuleSources(
        @Param("access") AuxiliaryManagementAccessService.Access access, @Param("year") int year,
        @Param("versionCode") String versionCode, @Param("subjectIds") Set<Long> subjectIds);

    @Select("<script>\n" + POSTED_IMPACT_SELECT + COMPLETE_IMPACT_SUBJECT + POSTED_IMPACT_JOINS
        + COMPLETE_IMPACT_FILTER + """
          AND OCTET_LENGTH(h.period_id)>0
        ORDER BY h.voucher_id, e.entry_id
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("ruleImpactSource")
    List<AuxiliaryRuleImpactItemResponse.Source> queryPostedCompleteRuleSources(
        @Param("access") AuxiliaryManagementAccessService.Access access, @Param("year") int year,
        @Param("versionCode") String versionCode, @Param("subjectIds") Set<Long> subjectIds);

    default List<RuleImpactCombinationRow> findRuleImpactCombinations(AuxiliaryManagementAccessService.Access access,
        int year, String versionCode, Set<Long> subjectIds, boolean initial) {
        if (subjectIds.isEmpty()) return List.of();
        if (initial) {
            return access.execute(EnumSet.of(SqlOperation.SUBJECT_SELECT, SqlOperation.REFERENCE_INITIAL,
                SqlOperation.INITIAL_YEAR_STATE_SELECT, SqlOperation.PERIOD_SELECT, SqlOperation.ENABLED_PERIOD_SELECT,
                SqlOperation.REFERENCE_INITIAL_DETAIL, SqlOperation.REFERENCE_INITIAL_COMBINATION,
                SqlOperation.REFERENCE_INITIAL_COMBINATION_VALUE),
                () -> querySealedRuleImpactCombinations(access, year, versionCode, subjectIds));
        }
        return access.execute(EnumSet.of(SqlOperation.SUBJECT_SELECT, SqlOperation.REFERENCE_VOUCHER_HEADER,
            SqlOperation.REFERENCE_VOUCHER_ENTRY, SqlOperation.PERIOD_SELECT, SqlOperation.REFERENCE_VOUCHER,
            SqlOperation.REFERENCE_VOUCHER_COMBINATION, SqlOperation.REFERENCE_VOUCHER_COMBINATION_VALUE),
            () -> queryPostedRuleImpactCombinations(access, year, versionCode, subjectIds));
    }

    @Select("""
        <script>
        SELECT s.subject_code, b.period_id, NULL AS entry_id, c.combination_key, c.combination_ordinal,
               CASE WHEN BINARY b.balance_direction=BINARY '借' THEN b.debit_amount ELSE b.credit_amount END AS original_debit,
               CAST(0 AS DECIMAL(18,6)) AS original_credit, c.opening_balance AS group_debit,
               CAST(0 AS DECIMAL(18,6)) AS group_credit, v.dim_type_id, v.value_id
        """ + COMPLETE_IMPACT_SUBJECT + SEALED_IMPACT_JOINS + """
        JOIN `${access.initialBalanceCombinationTable}` c ON c.year=b.year AND c.period_id=b.period_id
            AND BINARY c.subject_code=BINARY b.subject_code
        LEFT JOIN `${access.initialBalanceCombinationValueTable}` v ON v.year=c.year AND v.period_id=c.period_id
            AND BINARY v.subject_code=BINARY c.subject_code AND v.combination_key=c.combination_key
        """ + COMPLETE_IMPACT_FILTER + """
          AND OCTET_LENGTH(b.period_id)>0
          AND b.debit_amount IS NOT NULL AND b.credit_amount IS NOT NULL
          AND ((BINARY b.balance_direction=BINARY '借' AND b.credit_amount=0)
               OR (BINARY b.balance_direction=BINARY '贷' AND b.debit_amount=0))
          AND NOT EXISTS (SELECT 1 FROM `${access.initialBalanceDetailTable}` d
              WHERE d.year=b.year AND d.period_id=b.period_id AND BINARY d.subject_code=BINARY b.subject_code)
          AND NOT EXISTS (SELECT 1 FROM `${access.initialBalanceCombinationValueTable}` orphan
              WHERE orphan.year=b.year AND orphan.period_id=b.period_id AND BINARY orphan.subject_code=BINARY b.subject_code
               AND NOT EXISTS (SELECT 1 FROM `${access.initialBalanceCombinationTable}` parent
                 WHERE parent.year=orphan.year AND parent.period_id=orphan.period_id
                  AND BINARY parent.subject_code=BINARY orphan.subject_code AND parent.combination_key=orphan.combination_key))
        ORDER BY b.period_id, BINARY s.subject_code, c.combination_ordinal, v.dimension_ordinal
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "ruleImpactCombination")
    @ConstructorArgs({@Arg(column = "subject_code", javaType = String.class),
        @Arg(column = "period_id", javaType = String.class, typeHandler = PeriodIdentifierTypeHandler.class),
        @Arg(column = "entry_id", javaType = String.class), @Arg(column = "combination_key", javaType = String.class),
        @Arg(column = "combination_ordinal", javaType = Integer.class), @Arg(column = "original_debit", javaType = BigDecimal.class),
        @Arg(column = "original_credit", javaType = BigDecimal.class), @Arg(column = "group_debit", javaType = BigDecimal.class),
        @Arg(column = "group_credit", javaType = BigDecimal.class), @Arg(column = "dim_type_id", javaType = String.class),
        @Arg(column = "value_id", javaType = Long.class)})
    List<RuleImpactCombinationRow> querySealedRuleImpactCombinations(
        @Param("access") AuxiliaryManagementAccessService.Access access, @Param("year") int year,
        @Param("versionCode") String versionCode, @Param("subjectIds") Set<Long> subjectIds);

    @Select("""
        <script>
        SELECT s.subject_code, h.period_id, e.entry_id, c.combination_key, c.combination_ordinal,
               e.debit_amount AS original_debit, e.credit_amount AS original_credit, c.debit_amount AS group_debit,
               c.credit_amount AS group_credit, v.dim_type_id, v.value_id
        """ + COMPLETE_IMPACT_SUBJECT + POSTED_IMPACT_JOINS + """
        JOIN `${access.voucherEntryCombinationTable}` c ON c.entry_id=e.entry_id AND c.combination_id>0
        LEFT JOIN `${access.voucherEntryCombinationValueTable}` v ON v.combination_id=c.combination_id
        """ + COMPLETE_IMPACT_FILTER + """
          AND OCTET_LENGTH(h.period_id)>0 AND e.auxiliaries_is_null=1
          AND NOT EXISTS (SELECT 1 FROM `${access.voucherEntryAuxiliaryTable}` a WHERE a.entry_id=e.entry_id)
        ORDER BY h.voucher_id, e.entry_id, c.combination_ordinal, BINARY v.dim_type_id
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("ruleImpactCombination")
    List<RuleImpactCombinationRow> queryPostedRuleImpactCombinations(
        @Param("access") AuxiliaryManagementAccessService.Access access, @Param("year") int year,
        @Param("versionCode") String versionCode, @Param("subjectIds") Set<Long> subjectIds);

    record RuleImpactCombinationRow(String subjectCode, String periodId, String entryId, String combinationKey,
        Integer ordinal, BigDecimal originalDebit, BigDecimal originalCredit, BigDecimal groupDebit, BigDecimal groupCredit,
        String dimTypeId, Long valueId) { }

    default List<RuleBusinessReferenceRow> findInitialRuleReferences(
        AuxiliaryManagementAccessService.Access access, int year, String versionCode,
        List<String> subjectCodes, List<String> dimTypes) {
        requireRuleReferenceQuery(access, year, versionCode, subjectCodes, dimTypes);
        if (subjectCodes.isEmpty() || dimTypes.isEmpty()) return List.of();
        return access.execute(EnumSet.of(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_INITIAL,
            AuxiliaryManagementAccessService.SqlOperation.REFERENCE_INITIAL_DETAIL),
            () -> queryInitialRuleReference(access, year, versionCode, subjectCodes, dimTypes));
    }

    default List<RuleBusinessReferenceRow> findVoucherRuleReferences(
        AuxiliaryManagementAccessService.Access access, int year, String versionCode,
        List<String> subjectCodes, List<String> dimTypes) {
        requireRuleReferenceQuery(access, year, versionCode, subjectCodes, dimTypes);
        if (subjectCodes.isEmpty() || dimTypes.isEmpty()) return List.of();
        return access.execute(EnumSet.of(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_VOUCHER,
            AuxiliaryManagementAccessService.SqlOperation.REFERENCE_VOUCHER_ENTRY,
            AuxiliaryManagementAccessService.SqlOperation.REFERENCE_VOUCHER_HEADER),
            () -> queryVoucherRuleReference(access, year, versionCode, subjectCodes, dimTypes));
    }

    default List<RuleBusinessReferenceRow> findVoucherTemplateRuleReferences(
        AuxiliaryManagementAccessService.Access access, int year, String versionCode,
        List<String> subjectCodes, List<String> dimTypes) {
        requireRuleReferenceQuery(access, year, versionCode, subjectCodes, dimTypes);
        if (subjectCodes.isEmpty() || dimTypes.isEmpty()) return List.of();
        return access.execute(EnumSet.of(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_VOUCHER_TEMPLATE,
            AuxiliaryManagementAccessService.SqlOperation.REFERENCE_VOUCHER_TEMPLATE_HEADER,
            AuxiliaryManagementAccessService.SqlOperation.REFERENCE_VOUCHER_TEMPLATE_LINE),
            () -> queryVoucherTemplateRuleReference(access, year, versionCode, subjectCodes, dimTypes));
    }

    private static void requireRuleReferenceQuery(AuxiliaryManagementAccessService.Access access, int year,
        String versionCode, List<String> subjectCodes, List<String> dimTypes) {
        if (access == null || year <= 0 || versionCode == null || versionCode.isBlank()
            || subjectCodes == null || dimTypes == null
            || subjectCodes.stream().anyMatch(code -> code == null || code.isBlank())
            || dimTypes.stream().anyMatch(code -> code == null || code.isBlank())) {
            throw new TenantLifecycleFenceException("辅助规则真实引用查询参数无法核实");
        }
    }

    default boolean hasVoucherDimensionReference(AuxiliaryManagementAccessService.Access access, String dimCode) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_VOUCHER,
            () -> !queryVoucherDimensionReferences(access, dimCode).isEmpty());
    }

    default boolean hasInitialDimensionReference(AuxiliaryManagementAccessService.Access access, String dimCode) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_INITIAL_DETAIL,
            () -> !queryInitialDimensionReferences(access, dimCode).isEmpty());
    }

    default boolean hasAssetDimensionReference(AuxiliaryManagementAccessService.Access access, String dimCode) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_ASSET,
            () -> !queryAssetDimensionReferences(access, dimCode).isEmpty());
    }

    default boolean hasFundDimensionReference(AuxiliaryManagementAccessService.Access access, String dimCode) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_FUND,
            () -> !queryFundDimensionReferences(access, dimCode).isEmpty());
    }

    default boolean hasEmployeeDimensionReference(AuxiliaryManagementAccessService.Access access, String dimCode) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_EMPLOYEE,
            () -> "EMPLOYEE".equals(dimCode) && !queryEmployeeDimensionReferences(access).isEmpty());
    }

    default boolean hasVoucherTemplateDimensionReference(AuxiliaryManagementAccessService.Access access,
        String dimCode) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.REFERENCE_VOUCHER_TEMPLATE,
            () -> !queryVoucherTemplateDimensionReferences(access, dimCode).isEmpty());
    }

    @Select("""
        SELECT group_id, dim_code, group_name, parent_group_id, sort_order, original_updated_at_iso
          FROM `${access.auxiliaryGroupTable}`
         WHERE BINARY dim_code=BINARY #{dimCode}
         ORDER BY sort_order, group_id
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "group_id", javaType = Long.class),
        @Arg(column = "dim_code", javaType = String.class),
        @Arg(column = "group_name", javaType = String.class),
        @Arg(column = "parent_group_id", javaType = Long.class),
        @Arg(column = "sort_order", javaType = Integer.class, jdbcType = JdbcType.INTEGER, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "original_updated_at_iso", javaType = String.class)
    })
    List<AuxiliaryGroupRow> queryGroups(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("dimCode") String dimCode);

    @Select("""
        SELECT group_id, dim_code, group_name, parent_group_id, sort_order, original_updated_at_iso
          FROM `${access.auxiliaryGroupTable}`
         WHERE BINARY dim_code=BINARY #{dimCode} AND BINARY group_name=BINARY #{groupName}
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "group_id", javaType = Long.class), @Arg(column = "dim_code", javaType = String.class),
        @Arg(column = "group_name", javaType = String.class), @Arg(column = "parent_group_id", javaType = Long.class),
        @Arg(column = "sort_order", javaType = Integer.class, jdbcType = JdbcType.INTEGER, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "original_updated_at_iso", javaType = String.class)
    })
    List<AuxiliaryGroupRow> queryGroupsByName(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("dimCode") String dimCode, @Param("groupName") String groupName);

    @Select("""
        SELECT group_id, dim_code, group_name, parent_group_id, sort_order, original_updated_at_iso
          FROM `${access.auxiliaryGroupTable}`
         WHERE group_id=#{groupId}
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "group_id", javaType = Long.class), @Arg(column = "dim_code", javaType = String.class),
        @Arg(column = "group_name", javaType = String.class), @Arg(column = "parent_group_id", javaType = Long.class),
        @Arg(column = "sort_order", javaType = Integer.class, jdbcType = JdbcType.INTEGER, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "original_updated_at_iso", javaType = String.class)
    })
    List<AuxiliaryGroupRow> queryGroupById(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("groupId") long groupId);

    @Insert("""
        INSERT INTO `${access.auxiliaryGroupInsertTable}`
            (dim_code, group_name, parent_group_id, sort_order, original_updated_at_iso)
        VALUES (#{row.dimCode}, #{row.groupName}, #{row.parentGroupId}, #{row.sortOrder}, #{row.updatedAt})
        """)
    @Options(useGeneratedKeys = true, keyProperty = "row.groupId", keyColumn = "group_id",
        flushCache = Options.FlushCachePolicy.TRUE)
    int insertGroupRow(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("row") GroupInsert row);

    default int renameGroup(AuxiliaryManagementAccessService.Access access, long groupId, String dimCode,
        String expectedName, String name, String occurredAt) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.GROUP_UPDATE,
            () -> renameGroupRow(access, groupId, dimCode, expectedName, name, occurredAt));
    }

    @Update("""
        UPDATE `${access.auxiliaryGroupUpdateTable}` SET group_name=#{name}, original_updated_at_iso=#{occurredAt}
        WHERE group_id=#{groupId} AND BINARY dim_code=BINARY #{dimCode} AND BINARY group_name=BINARY #{expectedName}
        """)
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    int renameGroupRow(@Param("access") AuxiliaryManagementAccessService.Access access, @Param("groupId") long groupId,
        @Param("dimCode") String dimCode, @Param("expectedName") String expectedName,
        @Param("name") String name, @Param("occurredAt") String occurredAt);

    default GroupDirectReferences findGroupDirectReferences(AuxiliaryManagementAccessService.Access access, long groupId) {
        return access.execute(EnumSet.of(SqlOperation.GROUP_SELECT, SqlOperation.GROUP_VALUE_REFERENCE),
            () -> queryGroupDirectReferences(access, groupId));
    }

    @Select("""
        SELECT (SELECT COUNT(*) FROM `${access.auxiliaryGroupTable}` WHERE parent_group_id=#{groupId}) AS child_groups,
               (SELECT COUNT(*) FROM `${access.auxiliaryGroupValueReferenceTable}` WHERE parent_group_id=#{groupId}) AS assigned_values
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column="child_groups", javaType=Long.class), @Arg(column="assigned_values", javaType=Long.class)})
    GroupDirectReferences queryGroupDirectReferences(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("groupId") long groupId);

    record GroupDirectReferences(Long childGroups, Long assignedValues) { }

    @Select("""
        <script>
        SELECT value_id, dim_code, value_code, value_name, parent_group_id, enabled, remark,
               CAST(used_by_json AS CHAR) AS used_by_json, original_updated_at_iso
        """ + VALUE_LIST_FILTER + """
         ORDER BY value_code, value_id
         <if test="pageSize != null">LIMIT #{pageSize,jdbcType=INTEGER} OFFSET #{offset,jdbcType=BIGINT}</if>
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "value_id", javaType = Long.class), @Arg(column = "dim_code", javaType = String.class),
        @Arg(column = "value_code", javaType = String.class, jdbcType = JdbcType.VARBINARY,
            typeHandler = AuxiliaryValueCodeTypeHandler.class),
        @Arg(column = "value_name", javaType = String.class),
        @Arg(column = "parent_group_id", javaType = Long.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "remark", javaType = String.class), @Arg(column = "used_by_json", javaType = String.class),
        @Arg(column = "original_updated_at_iso", javaType = String.class)
    })
    List<AuxiliaryValueRow> queryValues(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("dimCode") String dimCode, @Param("parentGroupId") Long parentGroupId,
        @Param("enabled") Boolean enabled, @Param("offset") Long offset, @Param("pageSize") Integer pageSize);

    @Select("""
        <script>
        SELECT COUNT(*)
        """ + VALUE_LIST_FILTER + """
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    long queryValueCount(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("dimCode") String dimCode, @Param("parentGroupId") Long parentGroupId, @Param("enabled") Boolean enabled);

    @Select("""
        SELECT value_id, dim_code, value_code, value_name, parent_group_id, enabled, remark,
               CAST(used_by_json AS CHAR) AS used_by_json, original_updated_at_iso
          FROM `${access.auxiliaryValueTable}` ORDER BY dim_code, value_code
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "value_id", javaType = Long.class), @Arg(column = "dim_code", javaType = String.class),
        @Arg(column = "value_code", javaType = String.class, jdbcType = JdbcType.VARBINARY,
            typeHandler = AuxiliaryValueCodeTypeHandler.class),
        @Arg(column = "value_name", javaType = String.class),
        @Arg(column = "parent_group_id", javaType = Long.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "remark", javaType = String.class), @Arg(column = "used_by_json", javaType = String.class),
        @Arg(column = "original_updated_at_iso", javaType = String.class)
    })
    List<AuxiliaryValueRow> queryAllValuesForTypeList(
        @Param("access") AuxiliaryManagementAccessService.Access access);

    @Select("""
        SELECT value_id, dim_code, value_code, value_name, parent_group_id, enabled, remark,
               CAST(used_by_json AS CHAR) AS used_by_json, original_updated_at_iso
          FROM `${access.auxiliaryValueTable}` WHERE value_id=#{valueId}
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "value_id", javaType = Long.class), @Arg(column = "dim_code", javaType = String.class),
        @Arg(column = "value_code", javaType = String.class, jdbcType = JdbcType.VARBINARY,
            typeHandler = AuxiliaryValueCodeTypeHandler.class),
        @Arg(column = "value_name", javaType = String.class),
        @Arg(column = "parent_group_id", javaType = Long.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "remark", javaType = String.class), @Arg(column = "used_by_json", javaType = String.class),
        @Arg(column = "original_updated_at_iso", javaType = String.class)
    })
    List<AuxiliaryValueRow> queryValueById(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("valueId") long valueId);

    @Select("""
        SELECT value_id, dim_code, value_code, value_name, parent_group_id, enabled, remark,
               CAST(used_by_json AS CHAR) AS used_by_json, original_updated_at_iso
          FROM `${access.auxiliaryValueTable}` WHERE value_id=#{valueId} FOR UPDATE
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "value_id", javaType = Long.class), @Arg(column = "dim_code", javaType = String.class),
        @Arg(column = "value_code", javaType = String.class, jdbcType = JdbcType.VARBINARY,
            typeHandler = AuxiliaryValueCodeTypeHandler.class),
        @Arg(column = "value_name", javaType = String.class),
        @Arg(column = "parent_group_id", javaType = Long.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "remark", javaType = String.class), @Arg(column = "used_by_json", javaType = String.class),
        @Arg(column = "original_updated_at_iso", javaType = String.class)
    })
    List<AuxiliaryValueRow> queryValueByIdForUpdate(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("valueId") long valueId);

    @Select("""
        SELECT value_id, dim_code, value_code, value_name, parent_group_id, enabled, remark,
               CAST(used_by_json AS CHAR) AS used_by_json, original_updated_at_iso
          FROM `${access.externalSuggestionTargetTable}`
         WHERE value_id=#{access.externalSuggestionTargetValueId} FOR UPDATE
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "value_id", javaType = Long.class), @Arg(column = "dim_code", javaType = String.class),
        @Arg(column = "value_code", javaType = String.class, jdbcType = JdbcType.VARBINARY,
            typeHandler = AuxiliaryValueCodeTypeHandler.class),
        @Arg(column = "value_name", javaType = String.class),
        @Arg(column = "parent_group_id", javaType = Long.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "remark", javaType = String.class), @Arg(column = "used_by_json", javaType = String.class),
        @Arg(column = "original_updated_at_iso", javaType = String.class)
    })
    List<AuxiliaryValueRow> queryExternalSuggestionTarget(
        @Param("access") AuxiliaryManagementAccessService.Access access);

    @Select("""
        SELECT value_id, dim_code, value_code, value_name, parent_group_id, enabled, remark,
               CAST(used_by_json AS CHAR) AS used_by_json, original_updated_at_iso
          FROM `${access.auxiliaryValueTable}`
         WHERE BINARY dim_code=BINARY #{dimCode}
           AND BINARY value_code=#{valueCode,jdbcType=VARBINARY,typeHandler=com.fms.auxiliary.AuxiliaryValueCodeTypeHandler}
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "value_id", javaType = Long.class), @Arg(column = "dim_code", javaType = String.class),
        @Arg(column = "value_code", javaType = String.class, jdbcType = JdbcType.VARBINARY,
            typeHandler = AuxiliaryValueCodeTypeHandler.class),
        @Arg(column = "value_name", javaType = String.class),
        @Arg(column = "parent_group_id", javaType = Long.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "remark", javaType = String.class), @Arg(column = "used_by_json", javaType = String.class),
        @Arg(column = "original_updated_at_iso", javaType = String.class)
    })
    List<AuxiliaryValueRow> queryValueByCode(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("dimCode") String dimCode, @Param("valueCode") String valueCode);

    @Select("""
        SELECT template_sha256 FROM `${access.auxiliaryValueNameSchemaTable}`
         WHERE BINARY template_code=BINARY #{templateCode}
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    String queryValueNameSchemaDigest(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("templateCode") String templateCode);

    @Select("""
        SELECT EXISTS(SELECT 1 FROM `${access.auxiliaryValueTable}`
         WHERE dim_code=#{dimCode} AND BINARY dim_code=BINARY #{dimCode}
           AND value_name_n1_key=#{nameKey,jdbcType=BLOB} AND value_id != #{excludedId})
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    boolean queryValueNameKeyOccupied(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("dimCode") String dimCode, @Param("nameKey") byte[] nameKey, @Param("excludedId") long excludedId);

    @Select("""
        SELECT EXISTS(SELECT 1 FROM `${access.auxiliaryValueTable}` WHERE value_id=#{valueId}
           AND BINARY value_name=BINARY #{name,jdbcType=LONGVARCHAR}
           AND value_name_n1_key=#{nameKey,jdbcType=BLOB} AND BINARY value_name_n1_version=BINARY #{nameVersion})
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    boolean queryValueNameKeyMatches(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("valueId") long valueId, @Param("name") String name, @Param("nameKey") byte[] nameKey,
        @Param("nameVersion") String nameVersion);

    @Insert("""
        <script>
        INSERT INTO `${access.auxiliaryValueInsertTable}`
            (dim_code, value_code, value_name, parent_group_id, enabled, remark, used_by_json, original_updated_at_iso,
             value_name_n1_key, value_name_n1_version<if test="row.projectParentValueId != null">, project_parent_value_id</if>)
        VALUES (#{row.dimCode},
                #{row.valueCode,jdbcType=VARBINARY,typeHandler=com.fms.auxiliary.AuxiliaryValueCodeTypeHandler},
                #{row.valueName}, #{row.parentGroupId}, #{row.enabled}, #{row.remark}, #{row.usedByJson}, #{row.updatedAt},
                #{nameKey,jdbcType=BLOB}, #{nameVersion}<if test="row.projectParentValueId != null">, #{row.projectParentValueId,jdbcType=BIGINT}</if>)
        </script>
        """)
    @Options(useGeneratedKeys = true, keyProperty = "row.valueId", keyColumn = "value_id",
        flushCache = Options.FlushCachePolicy.TRUE)
    int insertValueRow(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("row") ValueInsert row, @Param("nameKey") byte[] nameKey, @Param("nameVersion") String nameVersion);

    @Update("""
        <script>
        UPDATE `${access.auxiliaryValueUpdateTable}`
           SET <if test="nameKey != null">value_name=#{valueName}, value_name_n1_key=#{nameKey,jdbcType=BLOB},
               value_name_n1_version=#{nameVersion},</if>
               parent_group_id=#{parentGroupId}, remark=#{remark},
               original_updated_at_iso=#{updatedAt}
         WHERE value_id=#{current.valueId} AND BINARY dim_code=BINARY #{current.dimCode}
           AND BINARY value_name=BINARY #{current.valueName,jdbcType=LONGVARCHAR}
        </script>
        """)
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    int updateValueDetailsRow(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("current") AuxiliaryValueRow current, @Param("valueName") String valueName,
        @Param("nameKey") byte[] nameKey, @Param("nameVersion") String nameVersion,
        @Param("parentGroupId") Long parentGroupId, @Param("remark") String remark,
        @Param("updatedAt") String updatedAt);

    @Update("""
        UPDATE `${access.auxiliaryValueUpdateTable}` SET enabled=#{enabled}, original_updated_at_iso=#{updatedAt}
         WHERE value_id=#{current.valueId} AND enabled=#{current.enabled}
           AND BINARY original_updated_at_iso=BINARY #{current.originalUpdatedAtIso}
        """)
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    int updateValueEnabledRow(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("current") AuxiliaryValueRow current, @Param("enabled") int enabled, @Param("updatedAt") String updatedAt);

    @Delete("DELETE FROM `${access.auxiliaryValueDeleteTable}` WHERE value_id=#{valueId}")
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    int deleteValueRow(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("valueId") long valueId);

    @Select("""
        SELECT rule_id, version_code, rule_name, subject_scope, CAST(dim_types_json AS CHAR) AS dim_types_json,
               required_code, allow_multi, CAST(applicable_businesses_json AS CHAR) AS applicable_businesses_json,
               status, source_type, source_template_code, source_template_version, generated_at_utc,
               generated_by_user_id, original_updated_at_iso,
               CAST(rule_definition_json AS CHAR CHARACTER SET utf8mb4) AS rule_definition_json, rule_name_n1_version
          FROM `${access.auxiliaryRuleTable}` ORDER BY rule_id
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "rule_id", javaType = Long.class), @Arg(column = "version_code", javaType = String.class),
        @Arg(column = "rule_name", javaType = String.class), @Arg(column = "subject_scope", javaType = String.class),
        @Arg(column = "dim_types_json", javaType = String.class), @Arg(column = "required_code", javaType = String.class),
        @Arg(column = "allow_multi", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "applicable_businesses_json", javaType = String.class), @Arg(column = "status", javaType = String.class),
        @Arg(column = "source_type", javaType = String.class), @Arg(column = "source_template_code", javaType = String.class),
        @Arg(column = "source_template_version", javaType = String.class), @Arg(column = "generated_at_utc", javaType = java.sql.Timestamp.class),
        @Arg(column = "generated_by_user_id", javaType = Long.class), @Arg(column = "original_updated_at_iso", javaType = String.class),
        @Arg(column = "rule_definition_json", javaType = String.class), @Arg(column = "rule_name_n1_version", javaType = String.class)
    })
    List<AuxiliaryRuleRow> queryRules(@Param("access") AuxiliaryManagementAccessService.Access access);

    @Select("""
        SELECT rule_id, version_code, rule_name, subject_scope, CAST(dim_types_json AS CHAR) AS dim_types_json,
               required_code, allow_multi, CAST(applicable_businesses_json AS CHAR) AS applicable_businesses_json,
               status, source_type, source_template_code, source_template_version, generated_at_utc,
               generated_by_user_id, original_updated_at_iso,
               CAST(rule_definition_json AS CHAR CHARACTER SET utf8mb4) AS rule_definition_json, rule_name_n1_version
          FROM `${access.auxiliaryRuleTable}` WHERE BINARY version_code=BINARY #{versionCode} ORDER BY rule_id
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "rule_id", javaType = Long.class), @Arg(column = "version_code", javaType = String.class),
        @Arg(column = "rule_name", javaType = String.class), @Arg(column = "subject_scope", javaType = String.class),
        @Arg(column = "dim_types_json", javaType = String.class), @Arg(column = "required_code", javaType = String.class),
        @Arg(column = "allow_multi", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "applicable_businesses_json", javaType = String.class), @Arg(column = "status", javaType = String.class),
        @Arg(column = "source_type", javaType = String.class), @Arg(column = "source_template_code", javaType = String.class),
        @Arg(column = "source_template_version", javaType = String.class), @Arg(column = "generated_at_utc", javaType = java.sql.Timestamp.class),
        @Arg(column = "generated_by_user_id", javaType = Long.class), @Arg(column = "original_updated_at_iso", javaType = String.class),
        @Arg(column = "rule_definition_json", javaType = String.class), @Arg(column = "rule_name_n1_version", javaType = String.class)
    })
    List<AuxiliaryRuleRow> queryRulesByVersion(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("versionCode") String versionCode);

    @Select("""
        SELECT rule_id, version_code, rule_name, subject_scope, CAST(dim_types_json AS CHAR) AS dim_types_json,
               required_code, allow_multi, CAST(applicable_businesses_json AS CHAR) AS applicable_businesses_json,
               status, source_type, source_template_code, source_template_version, generated_at_utc,
               generated_by_user_id, original_updated_at_iso,
               CAST(rule_definition_json AS CHAR CHARACTER SET utf8mb4) AS rule_definition_json, rule_name_n1_version
          FROM `${access.auxiliaryRuleTable}` WHERE rule_id=#{ruleId}
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "rule_id", javaType = Long.class), @Arg(column = "version_code", javaType = String.class),
        @Arg(column = "rule_name", javaType = String.class), @Arg(column = "subject_scope", javaType = String.class),
        @Arg(column = "dim_types_json", javaType = String.class), @Arg(column = "required_code", javaType = String.class),
        @Arg(column = "allow_multi", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "applicable_businesses_json", javaType = String.class), @Arg(column = "status", javaType = String.class),
        @Arg(column = "source_type", javaType = String.class), @Arg(column = "source_template_code", javaType = String.class),
        @Arg(column = "source_template_version", javaType = String.class), @Arg(column = "generated_at_utc", javaType = java.sql.Timestamp.class),
        @Arg(column = "generated_by_user_id", javaType = Long.class), @Arg(column = "original_updated_at_iso", javaType = String.class),
        @Arg(column = "rule_definition_json", javaType = String.class), @Arg(column = "rule_name_n1_version", javaType = String.class)
    })
    List<AuxiliaryRuleRow> queryRuleById(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("ruleId") long ruleId);

    @Select("""
        SELECT rule_id, version_code, rule_name, subject_scope, CAST(dim_types_json AS CHAR) AS dim_types_json,
               required_code, allow_multi, CAST(applicable_businesses_json AS CHAR) AS applicable_businesses_json,
               status, source_type, source_template_code, source_template_version, generated_at_utc,
               generated_by_user_id, original_updated_at_iso,
               CAST(rule_definition_json AS CHAR CHARACTER SET utf8mb4) AS rule_definition_json, rule_name_n1_version
          FROM `${access.auxiliaryRuleTable}` WHERE rule_id=#{ruleId} FOR UPDATE
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "rule_id", javaType = Long.class), @Arg(column = "version_code", javaType = String.class),
        @Arg(column = "rule_name", javaType = String.class), @Arg(column = "subject_scope", javaType = String.class),
        @Arg(column = "dim_types_json", javaType = String.class), @Arg(column = "required_code", javaType = String.class),
        @Arg(column = "allow_multi", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "applicable_businesses_json", javaType = String.class), @Arg(column = "status", javaType = String.class),
        @Arg(column = "source_type", javaType = String.class), @Arg(column = "source_template_code", javaType = String.class),
        @Arg(column = "source_template_version", javaType = String.class), @Arg(column = "generated_at_utc", javaType = java.sql.Timestamp.class),
        @Arg(column = "generated_by_user_id", javaType = Long.class), @Arg(column = "original_updated_at_iso", javaType = String.class),
        @Arg(column = "rule_definition_json", javaType = String.class), @Arg(column = "rule_name_n1_version", javaType = String.class)
    })
    List<AuxiliaryRuleRow> queryRuleByIdForUpdate(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("ruleId") long ruleId);

    @Select("""
        SELECT rule_id, version_code, rule_name, subject_scope, CAST(dim_types_json AS CHAR) AS dim_types_json,
               required_code, allow_multi, CAST(applicable_businesses_json AS CHAR) AS applicable_businesses_json,
               status, source_type, source_template_code, source_template_version, generated_at_utc,
               generated_by_user_id, original_updated_at_iso,
               CAST(rule_definition_json AS CHAR CHARACTER SET utf8mb4) AS rule_definition_json, rule_name_n1_version
          FROM `${access.auxiliaryRuleTable}` WHERE BINARY rule_name=BINARY #{ruleName}
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "rule_id", javaType = Long.class), @Arg(column = "version_code", javaType = String.class),
        @Arg(column = "rule_name", javaType = String.class), @Arg(column = "subject_scope", javaType = String.class),
        @Arg(column = "dim_types_json", javaType = String.class), @Arg(column = "required_code", javaType = String.class),
        @Arg(column = "allow_multi", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "applicable_businesses_json", javaType = String.class), @Arg(column = "status", javaType = String.class),
        @Arg(column = "source_type", javaType = String.class), @Arg(column = "source_template_code", javaType = String.class),
        @Arg(column = "source_template_version", javaType = String.class), @Arg(column = "generated_at_utc", javaType = java.sql.Timestamp.class),
        @Arg(column = "generated_by_user_id", javaType = Long.class), @Arg(column = "original_updated_at_iso", javaType = String.class),
        @Arg(column = "rule_definition_json", javaType = String.class), @Arg(column = "rule_name_n1_version", javaType = String.class)
    })
    List<AuxiliaryRuleRow> queryRuleByName(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("ruleName") String ruleName);

    @Insert("""
        INSERT INTO `${access.auxiliaryRuleInsertTable}`
            (version_code, rule_name, subject_scope, dim_types_json, required_code, allow_multi,
             applicable_businesses_json, status, source_type, source_template_code, source_template_version,
             generated_at_utc, generated_by_user_id, original_updated_at_iso)
        VALUES (#{row.versionCode}, #{row.ruleName}, #{row.subjectScope}, #{row.dimTypesJson}, #{row.requiredCode},
                #{row.allowMulti}, #{row.applicableBusinessesJson}, #{row.status}, #{row.sourceType},
                #{row.sourceTemplateCode}, #{row.sourceTemplateVersion}, #{row.generatedAtUtc},
                #{row.generatedByUserId}, #{row.updatedAt})
        """)
    @Options(useGeneratedKeys = true, keyProperty = "row.ruleId", keyColumn = "rule_id",
        flushCache = Options.FlushCachePolicy.TRUE)
    int insertRuleRow(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("row") RuleInsert row);

    @Insert("""
        INSERT INTO `${access.auxiliaryRuleInsertTable}`
            (version_code, rule_name, rule_name_n1_key, rule_name_n1_version, rule_definition_json,
             applicable_businesses_json, status, source_type, source_template_code, source_template_version,
             generated_at_utc, generated_by_user_id, original_updated_at_iso)
        VALUES (#{row.versionCode}, #{row.ruleName}, #{row.nameKey,jdbcType=BLOB}, 'N1-U15.1',
                #{row.definitionJson}, #{row.businessesJson}, '草稿', #{row.sourceType},
                #{row.sourceTemplateCode,jdbcType=VARCHAR}, #{row.sourceTemplateVersion,jdbcType=VARCHAR},
                #{row.generatedAtUtc,jdbcType=TIMESTAMP}, #{row.generatedByUserId,jdbcType=BIGINT}, #{row.updatedAt})
        """)
    @Options(useGeneratedKeys = true, keyProperty = "row.ruleId", keyColumn = "rule_id",
        flushCache = Options.FlushCachePolicy.TRUE)
    int insertCompleteRuleRow(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("row") CompleteRuleInsert row);

    @Select("""
        SELECT template_sha256 FROM `${access.ruleDefinitionSchemaTable}`
        WHERE BINARY template_code=BINARY #{templateCode}
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    String queryRuleDefinitionSchemaDigest(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("templateCode") String templateCode);

    @Select("""
        SELECT EXISTS(SELECT 1 FROM `${access.auxiliaryRuleTable}` WHERE rule_id=#{ruleId}
            AND rule_name_n1_key=#{key,jdbcType=BLOB} AND BINARY rule_name_n1_version=BINARY 'N1-U15.1')
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    boolean queryCompleteRuleNameKeyMatches(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("ruleId") long ruleId, @Param("key") byte[] key);

    @Update("""
        UPDATE `${access.auxiliaryRuleUpdateTable}`
           SET rule_name=#{name}, rule_name_n1_key=#{nameKey,jdbcType=BLOB}, rule_definition_json=#{definitionJson},
               applicable_businesses_json=#{businessesJson}, original_updated_at_iso=#{updatedAt}
         WHERE rule_id=#{ruleId} AND BINARY rule_name_n1_version=BINARY 'N1-U15.1'
        """)
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    int updateCompleteRuleRow(@Param("access") AuxiliaryManagementAccessService.Access access, @Param("ruleId") long ruleId,
        @Param("name") String name, @Param("nameKey") byte[] nameKey, @Param("definitionJson") String definitionJson,
        @Param("businessesJson") String businessesJson, @Param("updatedAt") String updatedAt);

    @Update("""
        UPDATE `${access.auxiliaryRuleUpdateTable}` SET status=#{status}, original_updated_at_iso=#{updatedAt}
         WHERE rule_id=#{ruleId}
        """)
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    int updateRuleStatusRow(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("ruleId") long ruleId, @Param("status") String status, @Param("updatedAt") String updatedAt);

    @Delete("DELETE FROM `${access.auxiliaryRuleDeleteTable}` WHERE rule_id=#{ruleId}")
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    int deleteRuleRow(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("ruleId") long ruleId);

    @Select("""
        SELECT change_id, year, version_code, rule_id, CAST(before_rule_json AS CHAR) AS before_rule_json,
               CAST(after_rule_json AS CHAR) AS after_rule_json, effective_at_iso, operator_identifier, change_reason
          FROM `${access.auxiliaryRuleChangeTable}`
         WHERE rule_id=#{ruleId} AND BINARY version_code=BINARY #{versionCode}
         ORDER BY change_id DESC LIMIT 1
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "auxiliaryRuleChangeRow")
    @ConstructorArgs({
        @Arg(column = "change_id", javaType = Long.class), @Arg(column = "year", javaType = Integer.class),
        @Arg(column = "version_code", javaType = String.class), @Arg(column = "rule_id", javaType = Long.class),
        @Arg(column = "before_rule_json", javaType = String.class), @Arg(column = "after_rule_json", javaType = String.class),
        @Arg(column = "effective_at_iso", javaType = String.class), @Arg(column = "operator_identifier", javaType = String.class),
        @Arg(column = "change_reason", javaType = String.class)
    })
    List<AuxiliaryRuleChangeRow> queryLatestRuleChange(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("ruleId") long ruleId, @Param("versionCode") String versionCode);

    @Select("""
        SELECT change_id, year, version_code, rule_id, CAST(before_rule_json AS CHAR) AS before_rule_json,
               CAST(after_rule_json AS CHAR) AS after_rule_json, effective_at_iso, operator_identifier, change_reason
          FROM `${access.auxiliaryRuleChangeTable}`
         WHERE rule_id=#{ruleId} AND BINARY version_code=BINARY #{versionCode}
         ORDER BY change_id ASC LIMIT 1
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("auxiliaryRuleChangeRow")
    List<AuxiliaryRuleChangeRow> queryFirstRuleChange(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("ruleId") long ruleId, @Param("versionCode") String versionCode);

    @Select("""
        SELECT change_id, year, version_code, rule_id, CAST(before_rule_json AS CHAR) AS before_rule_json,
               CAST(after_rule_json AS CHAR) AS after_rule_json, effective_at_iso, operator_identifier, change_reason
          FROM `${access.auxiliaryRuleChangeTable}`
         WHERE rule_id=#{ruleId}
         ORDER BY change_id ASC
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("auxiliaryRuleChangeRow")
    List<AuxiliaryRuleChangeRow> queryRuleChangeHistory(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("ruleId") long ruleId);

    @Select("""
        SELECT change_id, year, version_code, rule_id, CAST(before_rule_json AS CHAR) AS before_rule_json,
               CAST(after_rule_json AS CHAR) AS after_rule_json, effective_at_iso, operator_identifier, change_reason
          FROM `${access.auxiliaryRuleChangeTable}`
         WHERE change_id=#{changeId}
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("auxiliaryRuleChangeRow")
    List<AuxiliaryRuleChangeRow> queryRuleChangeById(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("changeId") long changeId);

    @Insert("""
        INSERT INTO `${access.auxiliaryRuleChangeInsertTable}`
            (year, version_code, rule_id, before_rule_json, after_rule_json,
             effective_at_iso, operator_identifier, change_reason)
        VALUES (#{row.year}, #{row.versionCode}, #{row.ruleId}, #{row.beforeRuleJson}, #{row.afterRuleJson},
                #{row.effectiveAtIso}, #{row.operatorIdentifier}, #{row.changeReason})
        """)
    @Options(useGeneratedKeys = true, keyProperty = "row.changeId", keyColumn = "change_id",
        flushCache = Options.FlushCachePolicy.TRUE)
    int insertRuleChangeRow(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("row") RuleChangeInsert row);

    @Select("""
        SELECT config_id, CAST(dimension_codes_json AS CHAR) AS dimension_codes_json
          FROM `${access.fixedAssetDimensionConfigTable}` ORDER BY config_id LIMIT 2
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "config_id", javaType = Long.class),
        @Arg(column = "dimension_codes_json", javaType = String.class)
    })
    List<AssetDimensionConfigRow> queryAssetDimensionConfig(
        @Param("access") AuxiliaryManagementAccessService.Access access);

    @Select("""
        SELECT entry_id AS source_id, dim_code, value_code
          FROM `${access.voucherEntryAuxiliaryTable}`
         WHERE BINARY dim_code=BINARY #{dimCode} AND BINARY value_code=BINARY #{valueCode} LIMIT 1
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "source_id", javaType = Long.class),
        @Arg(column = "dim_code", javaType = String.class), @Arg(column = "value_code", javaType = String.class)})
    List<ValueReferenceRow> queryVoucherValueReferences(
        @Param("access") AuxiliaryManagementAccessService.Access access, @Param("dimCode") String dimCode,
        @Param("valueCode") String valueCode);

    @Select("""
        SELECT year AS source_id, dim_code, value_code
          FROM `${access.initialBalanceDetailTable}`
         WHERE BINARY dim_code=BINARY #{dimCode} AND BINARY value_code=BINARY #{valueCode} LIMIT 1
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "source_id", javaType = Long.class),
        @Arg(column = "dim_code", javaType = String.class), @Arg(column = "value_code", javaType = String.class)})
    List<ValueReferenceRow> queryInitialValueReferences(
        @Param("access") AuxiliaryManagementAccessService.Access access, @Param("dimCode") String dimCode,
        @Param("valueCode") String valueCode);

    @Select("""
        SELECT EXISTS(SELECT 1 FROM `${access.initialBalanceCombinationValueTable}` WHERE value_id = #{valueId})
            OR EXISTS(SELECT 1 FROM `${access.voucherEntryCombinationValueTable}` WHERE value_id = #{valueId})
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    boolean queryStableCombinationValueReference(
        @Param("access") AuxiliaryManagementAccessService.Access access, @Param("valueId") long valueId);

    @Select("""
        SELECT asset_id AS source_id, CAST(dimension_code AS CHAR) AS dim_code, CAST(value_code AS CHAR) AS value_code
          FROM `${access.fixedAssetDimensionTable}`
         WHERE auxiliary_value_id IS NULL AND dimension_code=BINARY #{dimCode}
           AND BINARY CAST(value_code AS CHAR)=BINARY #{valueCode} LIMIT 1
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "source_id", javaType = Long.class),
        @Arg(column = "dim_code", javaType = String.class), @Arg(column = "value_code", javaType = String.class)})
    List<ValueReferenceRow> queryAssetValueReferences(
        @Param("access") AuxiliaryManagementAccessService.Access access, @Param("dimCode") String dimCode,
        @Param("valueCode") String valueCode);

    @Select("""
        SELECT EXISTS(SELECT 1 FROM `${access.fixedAssetDimensionTable}`
            WHERE dimension_code=BINARY #{dimCode} AND auxiliary_value_id=#{valueId})
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    boolean queryStableAssetValueReference(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("dimCode") String dimCode, @Param("valueId") long valueId);

    @Select("""
        SELECT transaction_id AS source_id, dim_code, value_code
          FROM `${access.fundTransactionDimensionTable}`
         WHERE BINARY dim_code=BINARY #{dimCode} AND BINARY value_code=BINARY #{valueCode} LIMIT 1
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "source_id", javaType = Long.class),
        @Arg(column = "dim_code", javaType = String.class), @Arg(column = "value_code", javaType = String.class)})
    List<ValueReferenceRow> queryFundValueReferences(
        @Param("access") AuxiliaryManagementAccessService.Access access, @Param("dimCode") String dimCode,
        @Param("valueCode") String valueCode);

    @Select("""
        SELECT id AS source_id, 'EMPLOYEE' AS dim_code, association_value_code AS value_code
          FROM `${access.employeeTable}`
         WHERE BINARY association_value_code=BINARY #{valueCode} LIMIT 1
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "source_id", javaType = Long.class),
        @Arg(column = "dim_code", javaType = String.class), @Arg(column = "value_code", javaType = String.class)})
    List<ValueReferenceRow> queryEmployeeValueReferences(
        @Param("access") AuxiliaryManagementAccessService.Access access, @Param("valueCode") String valueCode);

    @Select("""
        SELECT EXISTS (
            SELECT 1 FROM `${access.associationValueCodeTable}`
            WHERE association_status IS NULL
               OR BINARY association_status NOT IN ('VERIFIED', 'PENDING_TYPE_MISSING', 'PENDING_TYPE_DISABLED')
               OR association_checked_at_iso IS NULL OR TRIM(association_checked_at_iso) = ''
               OR (BINARY association_status = BINARY 'VERIFIED' AND association_value_code IS NULL)
               OR (association_value_code IS NOT NULL AND (id <= 0 OR
                   BINARY association_value_code <> BINARY CONCAT('EMP-',
                       LPAD(CAST(id AS CHAR), GREATEST(6, CHAR_LENGTH(CAST(id AS CHAR))), '0'))))
        )
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    boolean queryUnverifiedEmployeeAssociations(@Param("access") AuxiliaryManagementAccessService.Access access);

    @Select("""
        SELECT template_id AS source_id, dim_code, value_code
          FROM `${access.voucherEntryTemplateAuxTable}`
         WHERE BINARY dim_code=BINARY #{dimCode} AND BINARY value_code=BINARY #{valueCode} LIMIT 1
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "source_id", javaType = Long.class),
        @Arg(column = "dim_code", javaType = String.class), @Arg(column = "value_code", javaType = String.class)})
    List<ValueReferenceRow> queryVoucherTemplateValueReferences(
        @Param("access") AuxiliaryManagementAccessService.Access access, @Param("dimCode") String dimCode,
        @Param("valueCode") String valueCode);

    @Select("""
        <script>
        SELECT d.year AS ref_year, m.version_code AS ref_version_code,
               d.subject_code AS subject_code, d.detail_ordinal AS source_id
        FROM `${access.initialBalanceDetailTable}` d
        LEFT JOIN `${access.initialBalanceTable}` m
          ON m.year=d.year AND m.period_id=d.period_id AND BINARY m.subject_code=BINARY d.subject_code
        WHERE d.year=#{year}
          AND d.dim_code IN <foreach collection="dimTypes" item="dim" open="(" separator="," close=")">#{dim}</foreach>
          AND d.subject_code IN <foreach collection="subjectCodes" item="subject" open="(" separator="," close=")">#{subject}</foreach>
          AND (m.version_code IS NULL OR TRIM(m.version_code)='' OR BINARY m.version_code=BINARY #{versionCode})
        LIMIT 1
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "ref_year", javaType = Integer.class),
        @Arg(column = "ref_version_code", javaType = String.class),
        @Arg(column = "subject_code", javaType = String.class),
        @Arg(column = "source_id", javaType = Long.class)})
    List<RuleBusinessReferenceRow> queryInitialRuleReference(
        @Param("access") AuxiliaryManagementAccessService.Access access, @Param("year") int year,
        @Param("versionCode") String versionCode, @Param("subjectCodes") List<String> subjectCodes,
        @Param("dimTypes") List<String> dimTypes);

    @Select("""
        <script>
        SELECT v.year AS ref_year, v.version_code AS ref_version_code,
               e.subject_code AS subject_code, a.entry_id AS source_id
        FROM `${access.voucherEntryAuxiliaryTable}` a
        LEFT JOIN `${access.voucherEntryTable}` e ON e.entry_id=a.entry_id
        LEFT JOIN `${access.voucherTable}` v ON v.voucher_id=e.voucher_id
        WHERE a.dim_code IN <foreach collection="dimTypes" item="dim" open="(" separator="," close=")">#{dim}</foreach>
          AND (e.entry_id IS NULL OR e.subject_code IS NULL OR BINARY e.subject_code IN
              <foreach collection="subjectCodes" item="subject" open="(" separator="," close=")">#{subject}</foreach>)
          AND (v.voucher_id IS NULL OR v.version_code IS NULL OR TRIM(v.version_code)=''
              OR (BINARY v.version_code=BINARY #{versionCode} AND v.year=#{year}))
        LIMIT 1
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "ref_year", javaType = Integer.class),
        @Arg(column = "ref_version_code", javaType = String.class),
        @Arg(column = "subject_code", javaType = String.class),
        @Arg(column = "source_id", javaType = Long.class)})
    List<RuleBusinessReferenceRow> queryVoucherRuleReference(
        @Param("access") AuxiliaryManagementAccessService.Access access, @Param("year") int year,
        @Param("versionCode") String versionCode, @Param("subjectCodes") List<String> subjectCodes,
        @Param("dimTypes") List<String> dimTypes);

    @Select("""
        <script>
        SELECT t.year AS ref_year, t.version_code AS ref_version_code,
               l.subject_code AS subject_code, a.template_id AS source_id
        FROM `${access.voucherEntryTemplateAuxTable}` a
        LEFT JOIN `${access.voucherEntryTemplateTable}` t ON t.template_id=a.template_id
        LEFT JOIN `${access.voucherEntryTemplateLineTable}` l
          ON l.template_id=a.template_id AND l.entry_ordinal=a.entry_ordinal
        WHERE a.dim_code IN <foreach collection="dimTypes" item="dim" open="(" separator="," close=")">#{dim}</foreach>
          AND (t.template_id IS NULL OR l.entry_ordinal IS NULL OR l.subject_code IS NULL
              OR BINARY l.subject_code IN
                  <foreach collection="subjectCodes" item="subject" open="(" separator="," close=")">#{subject}</foreach>)
          AND (t.template_id IS NULL OR t.version_code IS NULL OR TRIM(t.version_code)=''
              OR (BINARY t.version_code=BINARY #{versionCode} AND t.year=#{year}))
        LIMIT 1
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "ref_year", javaType = Integer.class),
        @Arg(column = "ref_version_code", javaType = String.class),
        @Arg(column = "subject_code", javaType = String.class),
        @Arg(column = "source_id", javaType = Long.class)})
    List<RuleBusinessReferenceRow> queryVoucherTemplateRuleReference(
        @Param("access") AuxiliaryManagementAccessService.Access access, @Param("year") int year,
        @Param("versionCode") String versionCode, @Param("subjectCodes") List<String> subjectCodes,
        @Param("dimTypes") List<String> dimTypes);

    @Select("""
        SELECT entry_id AS source_id, dim_code, value_code
          FROM `${access.voucherEntryAuxiliaryTable}`
         WHERE BINARY dim_code=BINARY #{dimCode} LIMIT 1
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "source_id", javaType = Long.class),
        @Arg(column = "dim_code", javaType = String.class), @Arg(column = "value_code", javaType = String.class)})
    List<ValueReferenceRow> queryVoucherDimensionReferences(
        @Param("access") AuxiliaryManagementAccessService.Access access, @Param("dimCode") String dimCode);

    @Select("""
        SELECT year AS source_id, dim_code, value_code
          FROM `${access.initialBalanceDetailTable}`
         WHERE BINARY dim_code=BINARY #{dimCode} LIMIT 1
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "source_id", javaType = Long.class),
        @Arg(column = "dim_code", javaType = String.class), @Arg(column = "value_code", javaType = String.class)})
    List<ValueReferenceRow> queryInitialDimensionReferences(
        @Param("access") AuxiliaryManagementAccessService.Access access, @Param("dimCode") String dimCode);

    @Select("""
        SELECT asset_id AS source_id, CAST(dimension_code AS CHAR) AS dim_code, CAST(value_code AS CHAR) AS value_code
          FROM `${access.fixedAssetDimensionTable}`
         WHERE BINARY dimension_code=BINARY #{dimCode} LIMIT 1
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "source_id", javaType = Long.class),
        @Arg(column = "dim_code", javaType = String.class), @Arg(column = "value_code", javaType = String.class)})
    List<ValueReferenceRow> queryAssetDimensionReferences(
        @Param("access") AuxiliaryManagementAccessService.Access access, @Param("dimCode") String dimCode);

    @Select("""
        SELECT transaction_id AS source_id, dim_code, value_code
          FROM `${access.fundTransactionDimensionTable}`
         WHERE BINARY dim_code=BINARY #{dimCode} LIMIT 1
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "source_id", javaType = Long.class),
        @Arg(column = "dim_code", javaType = String.class), @Arg(column = "value_code", javaType = String.class)})
    List<ValueReferenceRow> queryFundDimensionReferences(
        @Param("access") AuxiliaryManagementAccessService.Access access, @Param("dimCode") String dimCode);

    @Select("SELECT id AS source_id, 'EMPLOYEE' AS dim_code, association_value_code AS value_code "
        + "FROM `${access.employeeTable}` WHERE association_value_code IS NOT NULL LIMIT 1")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "source_id", javaType = Long.class),
        @Arg(column = "dim_code", javaType = String.class), @Arg(column = "value_code", javaType = String.class)})
    List<ValueReferenceRow> queryEmployeeDimensionReferences(
        @Param("access") AuxiliaryManagementAccessService.Access access);

    @Select("""
        SELECT template_id AS source_id, dim_code, value_code
          FROM `${access.voucherEntryTemplateAuxTable}`
         WHERE BINARY dim_code=BINARY #{dimCode} LIMIT 1
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "source_id", javaType = Long.class),
        @Arg(column = "dim_code", javaType = String.class), @Arg(column = "value_code", javaType = String.class)})
    List<ValueReferenceRow> queryVoucherTemplateDimensionReferences(
        @Param("access") AuxiliaryManagementAccessService.Access access, @Param("dimCode") String dimCode);

    record AuxiliaryGroupRow(Long groupId, String dimCode, String groupName, Long parentGroupId,
        Integer sortOrder, String originalUpdatedAtIso) { }

    record AuxiliaryValueRow(Long valueId, String dimCode, String valueCode, String valueName,
        Long parentGroupId, Integer enabled, String remark, String usedByJson, String originalUpdatedAtIso) { }

    record AuxiliaryRuleRow(Long ruleId, String versionCode, String ruleName, String subjectScope,
        String dimTypesJson, String requiredCode, Integer allowMulti, String applicableBusinessesJson,
        String status, String sourceType, String sourceTemplateCode, String sourceTemplateVersion,
        java.sql.Timestamp generatedAtUtc, Long generatedByUserId, String originalUpdatedAtIso, String ruleDefinitionJson,
        String ruleNameN1Version) {
        AuxiliaryRuleRow(Long ruleId, String versionCode, String ruleName, String subjectScope,
            String dimTypesJson, String requiredCode, Integer allowMulti, String applicableBusinessesJson,
            String status, String sourceType, String sourceTemplateCode, String sourceTemplateVersion,
            java.sql.Timestamp generatedAtUtc, Long generatedByUserId, String originalUpdatedAtIso) {
            this(ruleId, versionCode, ruleName, subjectScope, dimTypesJson, requiredCode, allowMulti,
                applicableBusinessesJson, status, sourceType, sourceTemplateCode, sourceTemplateVersion,
                generatedAtUtc, generatedByUserId, originalUpdatedAtIso, null, null);
        }
    }

    record AuxiliaryRuleChangeRow(Long changeId, Integer year, String versionCode, Long ruleId,
        String beforeRuleJson, String afterRuleJson, String effectiveAtIso, String operatorIdentifier,
        String changeReason) { }

    record AssetDimensionConfigRow(Long configId, String dimensionCodesJson) { }
    record ValueReferenceRow(Long sourceId, String dimCode, String valueCode) { }

    record RuleBusinessReferenceRow(Integer year, String versionCode, String subjectCode, Long sourceId) { }

    final class GroupInsert {
        private Long groupId;
        private final String dimCode;
        private final String groupName;
        private final Long parentGroupId;
        private final int sortOrder;
        private final String updatedAt;
        public GroupInsert(String dimCode, String groupName, Long parentGroupId, int sortOrder, String updatedAt) {
            this.dimCode = dimCode; this.groupName = groupName; this.parentGroupId = parentGroupId;
            this.sortOrder = sortOrder; this.updatedAt = updatedAt;
        }
        public Long getGroupId() { return groupId; }
        public void setGroupId(Long groupId) { this.groupId = groupId; }
        public String getDimCode() { return dimCode; }
        public String getGroupName() { return groupName; }
        public Long getParentGroupId() { return parentGroupId; }
        public int getSortOrder() { return sortOrder; }
        public String getUpdatedAt() { return updatedAt; }
    }

    final class ValueInsert {
        private Long valueId;
        private final String dimCode;
        private final String valueCode;
        private final String valueName;
        private final Long parentGroupId;
        private final int enabled;
        private final String remark;
        private final String usedByJson;
        private final String updatedAt;
        private final Long projectParentValueId;
        public Long getProjectParentValueId() { return projectParentValueId; }
        public ValueInsert(String dimCode, String valueCode, String valueName, Long parentGroupId,
            int enabled, String remark, String usedByJson, String updatedAt) {
            this(dimCode, valueCode, valueName, parentGroupId, enabled, remark, usedByJson, updatedAt, null);
        }
        public ValueInsert(String dimCode, String valueCode, String valueName, Long parentGroupId,
            int enabled, String remark, String usedByJson, String updatedAt, Long projectParentValueId) {
            this.projectParentValueId = projectParentValueId;
            this.dimCode = dimCode; this.valueCode = valueCode; this.valueName = valueName;
            this.parentGroupId = parentGroupId; this.enabled = enabled; this.remark = remark;
            this.usedByJson = usedByJson; this.updatedAt = updatedAt;
        }
        public Long getValueId() { return valueId; }
        public void setValueId(Long valueId) { this.valueId = valueId; }
        public String getDimCode() { return dimCode; }
        public String getValueCode() { return valueCode; }
        public String getValueName() { return valueName; }
        public Long getParentGroupId() { return parentGroupId; }
        public int getEnabled() { return enabled; }
        public String getRemark() { return remark; }
        public String getUsedByJson() { return usedByJson; }
        public String getUpdatedAt() { return updatedAt; }
    }

    final class CompleteRuleInsert {
        private final String versionCode;
        private final String ruleName;
        private final byte[] nameKey;
        private final String definitionJson;
        private final String businessesJson;
        private final String updatedAt;
        private final String sourceType;
        private final String sourceTemplateCode;
        private final String sourceTemplateVersion;
        private final java.sql.Timestamp generatedAtUtc;
        private final Long generatedByUserId;
        private Long ruleId;

        CompleteRuleInsert(String versionCode, String ruleName, byte[] nameKey, String definitionJson,
            String businessesJson, String updatedAt) {
            this(versionCode, ruleName, nameKey, definitionJson, businessesJson, updatedAt,
                "企业自建", null, null, null, null);
        }

        CompleteRuleInsert(String versionCode, String ruleName, byte[] nameKey, String definitionJson,
            String businessesJson, String updatedAt, String sourceType, String sourceTemplateCode,
            String sourceTemplateVersion, java.sql.Timestamp generatedAtUtc, Long generatedByUserId) {
            this.versionCode = versionCode;
            this.ruleName = ruleName;
            this.nameKey = nameKey.clone();
            this.definitionJson = definitionJson;
            this.businessesJson = businessesJson;
            this.updatedAt = updatedAt;
            this.sourceType = sourceType;
            this.sourceTemplateCode = sourceTemplateCode;
            this.sourceTemplateVersion = sourceTemplateVersion;
            this.generatedAtUtc = generatedAtUtc;
            this.generatedByUserId = generatedByUserId;
        }

        public String getVersionCode() { return versionCode; }
        public String getRuleName() { return ruleName; }
        public byte[] getNameKey() { return nameKey.clone(); }
        public String getDefinitionJson() { return definitionJson; }
        public String getBusinessesJson() { return businessesJson; }
        public String getUpdatedAt() { return updatedAt; }
        public String getSourceType() { return sourceType; }
        public String getSourceTemplateCode() { return sourceTemplateCode; }
        public String getSourceTemplateVersion() { return sourceTemplateVersion; }
        public java.sql.Timestamp getGeneratedAtUtc() { return generatedAtUtc; }
        public Long getGeneratedByUserId() { return generatedByUserId; }
        public Long getRuleId() { return ruleId; }
        public void setRuleId(Long ruleId) { this.ruleId = ruleId; }
    }

    final class RuleInsert {
        private Long ruleId;
        private final String versionCode;
        private final String ruleName;
        private final String subjectScope;
        private final String dimTypesJson;
        private final String requiredCode;
        private final int allowMulti;
        private final String applicableBusinessesJson;
        private final String status;
        private final String sourceType;
        private final String sourceTemplateCode;
        private final String sourceTemplateVersion;
        private final java.sql.Timestamp generatedAtUtc;
        private final Long generatedByUserId;
        private final String updatedAt;
        public RuleInsert(String versionCode, String ruleName, String subjectScope, String dimTypesJson,
            String requiredCode, int allowMulti, String applicableBusinessesJson, String status, String sourceType,
            String sourceTemplateCode, String sourceTemplateVersion, java.sql.Timestamp generatedAtUtc,
            Long generatedByUserId, String updatedAt) {
            this.versionCode = versionCode; this.ruleName = ruleName; this.subjectScope = subjectScope;
            this.dimTypesJson = dimTypesJson; this.requiredCode = requiredCode; this.allowMulti = allowMulti;
            this.applicableBusinessesJson = applicableBusinessesJson; this.status = status; this.sourceType = sourceType;
            this.sourceTemplateCode = sourceTemplateCode; this.sourceTemplateVersion = sourceTemplateVersion;
            this.generatedAtUtc = generatedAtUtc; this.generatedByUserId = generatedByUserId; this.updatedAt = updatedAt;
        }
        public Long getRuleId() { return ruleId; }
        public void setRuleId(Long ruleId) { this.ruleId = ruleId; }
        public String getVersionCode() { return versionCode; }
        public String getRuleName() { return ruleName; }
        public String getSubjectScope() { return subjectScope; }
        public String getDimTypesJson() { return dimTypesJson; }
        public String getRequiredCode() { return requiredCode; }
        public int getAllowMulti() { return allowMulti; }
        public String getApplicableBusinessesJson() { return applicableBusinessesJson; }
        public String getStatus() { return status; }
        public String getSourceType() { return sourceType; }
        public String getSourceTemplateCode() { return sourceTemplateCode; }
        public String getSourceTemplateVersion() { return sourceTemplateVersion; }
        public java.sql.Timestamp getGeneratedAtUtc() { return generatedAtUtc; }
        public Long getGeneratedByUserId() { return generatedByUserId; }
        public String getUpdatedAt() { return updatedAt; }
    }

    final class RuleChangeInsert {
        private Long changeId;
        private final int year;
        private final String versionCode;
        private final long ruleId;
        private final String beforeRuleJson;
        private final String afterRuleJson;
        private final String effectiveAtIso;
        private final String operatorIdentifier;
        private final String changeReason;
        public RuleChangeInsert(int year, String versionCode, long ruleId, String beforeRuleJson,
            String afterRuleJson, String effectiveAtIso, String operatorIdentifier, String changeReason) {
            this.year = year; this.versionCode = versionCode; this.ruleId = ruleId;
            this.beforeRuleJson = beforeRuleJson; this.afterRuleJson = afterRuleJson;
            this.effectiveAtIso = effectiveAtIso; this.operatorIdentifier = operatorIdentifier;
            this.changeReason = changeReason;
        }
        public Long getChangeId() { return changeId; }
        public void setChangeId(Long changeId) { this.changeId = changeId; }
        public int getYear() { return year; }
        public String getVersionCode() { return versionCode; }
        public long getRuleId() { return ruleId; }
        public String getBeforeRuleJson() { return beforeRuleJson; }
        public String getAfterRuleJson() { return afterRuleJson; }
        public String getEffectiveAtIso() { return effectiveAtIso; }
        public String getOperatorIdentifier() { return operatorIdentifier; }
        public String getChangeReason() { return changeReason; }
    }
}
