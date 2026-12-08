package com.fms.report;

import com.fms.tenant.TenantTableRouteService;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 企业报表生成规则读取；物理表名只来自当前规则读取作用域。 */
@Mapper
interface EnterpriseReportGenerationRuleMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT template_code AS templateCode, rule_name AS ruleName, template_name AS templateName,
          report_type AS reportType, period_types_json AS periodTypesJson, period_label AS periodLabel,
          trial_basis AS trialBasis, generation_mode AS generationMode, enabled
        FROM `${scope.reportGenerationRuleTable}`
        ORDER BY BINARY template_code
        """)
    @Results(id = "reportGenerationRuleColumns")
    @ConstructorArgs({
        @Arg(column = "templateCode", javaType = String.class),
        @Arg(column = "ruleName", javaType = String.class),
        @Arg(column = "templateName", javaType = String.class),
        @Arg(column = "reportType", javaType = String.class),
        @Arg(column = "periodTypesJson", javaType = String.class),
        @Arg(column = "periodLabel", javaType = String.class),
        @Arg(column = "trialBasis", javaType = String.class),
        @Arg(column = "generationMode", javaType = String.class),
        @Arg(column = "enabled", javaType = Integer.class)
    })
    List<ReportGenerationRuleRow> selectRawRules(
        @Param("scope") TenantTableRouteService.ReportReadScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_generation_rule'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_generation_rule'))"/>
        SELECT template_code AS templateCode, rule_name AS ruleName, template_name AS templateName,
          report_type AS reportType, period_types_json AS periodTypesJson, period_label AS periodLabel,
          trial_basis AS trialBasis, generation_mode AS generationMode, enabled
        FROM `${table}` ORDER BY BINARY template_code
        </script>
        """)
    @ResultMap("reportGenerationRuleColumns")
    List<ReportGenerationRuleRow> selectRawRulesForWrite(
        @Param("scope") TenantTableRouteService.ReportWriteScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportInitializationScope@requireForPackageReadSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_generation_rule'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_generation_rule'))"/>
        SELECT template_code AS templateCode, rule_name AS ruleName, template_name AS templateName,
          report_type AS reportType, period_types_json AS periodTypesJson, period_label AS periodLabel,
          trial_basis AS trialBasis, generation_mode AS generationMode, enabled
        FROM `${table}` ORDER BY BINARY template_code
        </script>
        """)
    @ResultMap("reportGenerationRuleColumns")
    List<ReportGenerationRuleRow> selectRawRulesForInitializationRead(
        @Param("scope") TenantTableRouteService.ReportInitializationScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_generation_rule'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_generation_rule'))"/>
        SELECT template_code AS templateCode, rule_name AS ruleName, template_name AS templateName,
          report_type AS reportType, period_types_json AS periodTypesJson, period_label AS periodLabel,
          trial_basis AS trialBasis, generation_mode AS generationMode, enabled
        FROM `${table}` WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        </script>
        """)
    @ResultMap("reportGenerationRuleColumns")
    ReportGenerationRuleRow selectRawRuleForWrite(@Param("scope") TenantTableRouteService.ReportWriteScope scope,
        @Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportInitializationScope@requireForTemplateReadSql(scope, templateCode, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_generation_rule'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_generation_rule'))"/>
        SELECT template_code AS templateCode, rule_name AS ruleName, template_name AS templateName,
          report_type AS reportType, period_types_json AS periodTypesJson, period_label AS periodLabel,
          trial_basis AS trialBasis, generation_mode AS generationMode, enabled
        FROM `${table}` WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        </script>
        """)
    @ResultMap("reportGenerationRuleColumns")
    ReportGenerationRuleRow selectRawRuleForInitialization(
        @Param("scope") TenantTableRouteService.ReportInitializationScope scope,
        @Param("templateCode") String templateCode);

    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('report_generation_rule'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('report_generation_rule'))"/>
        INSERT INTO `${table}` (template_code, rule_name, template_name, report_type, period_types_json,
          period_label, trial_basis, generation_mode, enabled)
        VALUES (#{row.templateCode}, #{row.ruleName}, #{row.templateName}, #{row.reportType},
          #{row.periodTypesJson}, #{row.periodLabel}, #{row.trialBasis}, #{row.generationMode}, #{row.enabled})
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    int insertRawRule(@Param("scope") TenantTableRouteService.ReportWriteScope scope,
        @Param("row") ReportGenerationRuleRow row);

    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportInitializationScope@requireForTargetWriteSql(scope, row.templateCode, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('report_generation_rule'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('report_generation_rule'))"/>
        INSERT INTO `${table}` (template_code, rule_name, template_name, report_type, period_types_json,
          period_label, trial_basis, generation_mode, enabled)
        VALUES (#{row.templateCode}, #{row.ruleName}, #{row.templateName}, #{row.reportType},
          #{row.periodTypesJson}, #{row.periodLabel}, #{row.trialBasis}, #{row.generationMode}, #{row.enabled})
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    int insertRawRuleForInitialization(@Param("scope") TenantTableRouteService.ReportInitializationScope scope,
        @Param("row") ReportGenerationRuleRow row);

    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('report_generation_rule'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('report_generation_rule'))"/>
        UPDATE `${table}` SET rule_name=#{row.ruleName}, template_name=#{row.templateName},
          report_type=#{row.reportType}, period_types_json=#{row.periodTypesJson}, period_label=#{row.periodLabel},
          trial_basis=#{row.trialBasis}, generation_mode=#{row.generationMode}, enabled=#{row.enabled}
        WHERE template_code=#{row.templateCode} AND BINARY template_code=BINARY #{row.templateCode}
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    int updateRawRule(@Param("scope") TenantTableRouteService.ReportWriteScope scope,
        @Param("row") ReportGenerationRuleRow row);

    default List<ReportGenerationRuleRow> findRulesForRead(
        TenantTableRouteService.ReportReadScope scope) {
        if (scope == null) throw invalidRule();
        scope.beforeSql();
        TenantTableRouteService.ReportReadScope.requireForSql(scope);
        List<ReportGenerationRuleRow> rows = selectRawRules(scope);
        scope.afterSql();
        if (rows == null) throw invalidRule();
        Set<String> templateCodes = new HashSet<>();
        return rows.stream().map(row -> {
            if (row == null || row.templateCode() == null || row.templateCode().isBlank()
                || row.templateCode().codePointCount(0, row.templateCode().length()) > 128
                || !templateCodes.add(row.templateCode())
                || row.ruleName() == null || row.templateName() == null || row.reportType() == null
                || row.periodTypesJson() == null || row.trialBasis() == null || row.generationMode() == null
                || row.enabled() == null || (row.enabled() != 0 && row.enabled() != 1)) {
                throw invalidRule();
            }
            return row;
        }).toList();
    }

    default List<ReportGenerationRuleRow> findRulesForWrite(
        TenantTableRouteService.ReportWriteScope scope) {
        if (scope == null) throw invalidRule();
        scope.beforeSql();
        List<ReportGenerationRuleRow> rows = selectRawRulesForWrite(scope);
        scope.afterSql();
        if (rows == null) throw invalidRule();
        Set<String> templateCodes = new HashSet<>();
        return rows.stream().map(row -> {
            if (row == null || row.templateCode() == null || row.templateCode().isBlank()
                || row.templateCode().codePointCount(0, row.templateCode().length()) > 128
                || !templateCodes.add(row.templateCode())) throw invalidRule();
            return checked(row);
        }).toList();
    }

    default List<ReportGenerationRuleRow> findRulesForInitializationRead(
        TenantTableRouteService.ReportInitializationScope scope) {
        if (scope == null) throw invalidRule();
        scope.beforeSql();
        List<ReportGenerationRuleRow> rows;
        try { rows = selectRawRulesForInitializationRead(scope); }
        finally { scope.afterSql(); }
        if (rows == null) throw invalidRule();
        Set<String> templateCodes = new HashSet<>();
        return rows.stream().map(row -> {
            ReportGenerationRuleRow checked = checked(row);
            if (!templateCodes.add(checked.templateCode())) throw invalidRule();
            return checked;
        }).toList();
    }

    default ReportGenerationRuleRow findRuleForWrite(TenantTableRouteService.ReportWriteScope scope,
        String templateCode) {
        if (scope == null || templateCode == null || templateCode.isBlank()
            || templateCode.codePointCount(0, templateCode.length()) > 128) throw invalidRule();
        scope.beforeSql();
        ReportGenerationRuleRow row = selectRawRuleForWrite(scope, templateCode);
        scope.afterSql();
        if (row == null) return null;
        if (!templateCode.equals(row.templateCode())) throw invalidRule();
        return checked(row);
    }

    default ReportGenerationRuleRow findRuleForInitialization(
        TenantTableRouteService.ReportInitializationScope scope, String templateCode) {
        if (scope == null || templateCode == null || templateCode.isBlank()
            || templateCode.codePointCount(0, templateCode.length()) > 128) throw invalidRule();
        scope.beforeSql();
        ReportGenerationRuleRow row;
        try { row = selectRawRuleForInitialization(scope, templateCode); }
        finally { scope.afterSql(); }
        if (row == null) return null;
        if (!templateCode.equals(row.templateCode())) throw invalidRule();
        return checked(row);
    }

    default int insertRule(TenantTableRouteService.ReportWriteScope scope, ReportGenerationRuleRow row) {
        if (scope == null) throw invalidRule();
        checked(row);
        scope.beforeSql();
        int affected = insertRawRule(scope, row);
        scope.afterSql();
        if (affected != 1) throw invalidRule();
        return affected;
    }

    default int insertRuleForInitialization(TenantTableRouteService.ReportInitializationScope scope,
        ReportGenerationRuleRow row) {
        if (scope == null || row == null || !scope.getTargetTemplateCode().equals(row.templateCode())) {
            throw invalidRule();
        }
        checked(row);
        scope.beforeSql();
        int affected;
        try { affected = insertRawRuleForInitialization(scope, row); }
        finally { scope.afterSql(); }
        if (affected != 1) throw invalidRule();
        return affected;
    }

    default int updateRule(TenantTableRouteService.ReportWriteScope scope, ReportGenerationRuleRow row) {
        if (scope == null) throw invalidRule();
        checked(row);
        scope.beforeSql();
        int affected = updateRawRule(scope, row);
        scope.afterSql();
        if (affected == 0 && row.equals(findRuleForWrite(scope, row.templateCode()))) return 1;
        if (affected != 1) throw invalidRule();
        return affected;
    }

    private static ReportGenerationRuleRow checked(ReportGenerationRuleRow row) {
        if (row == null || row.templateCode() == null || row.templateCode().isBlank()
            || row.templateCode().codePointCount(0, row.templateCode().length()) > 128
            || row.ruleName() == null || row.templateName() == null || row.reportType() == null
            || row.periodTypesJson() == null || row.trialBasis() == null || row.generationMode() == null
            || row.enabled() == null || (row.enabled() != 0 && row.enabled() != 1)) throw invalidRule();
        return row;
    }

    private static IllegalArgumentException invalidRule() {
        return new IllegalArgumentException("企业报表生成规则行不符合结构约束");
    }

    record ReportGenerationRuleRow(
        String templateCode,
        String ruleName,
        String templateName,
        String reportType,
        String periodTypesJson,
        String periodLabel,
        String trialBasis,
        String generationMode,
        Integer enabled
    ) { }
}
