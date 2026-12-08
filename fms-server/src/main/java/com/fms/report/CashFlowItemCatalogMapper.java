package com.fms.report;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.report.EnterpriseReportGenerationRuleMapper.ReportGenerationRuleRow;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Select;

/** 凭证现金流目录沿原凭证动作读取固定配置，不签发报表操作权限。 */
@Mapper
interface CashFlowItemCatalogMapper {
    final class FixedTableSql {
        private static final ObjectMapper JSON = new ObjectMapper();
        private FixedTableSql() {}

        public static String table(Object scope, String logicalTable) {
            if (scope instanceof AccountingBusinessReadScope accounting) {
                return AccountingBusinessReadScope.requireCashFlowCatalogForSql(accounting, logicalTable)
                    .cashFlowCatalogTable(logicalTable);
            }
            if (scope instanceof VoucherBusinessScope voucher) {
                return VoucherBusinessScope.requireCashFlowCatalogForSql(voucher, logicalTable)
                    .cashFlowCatalogTable(logicalTable);
            }
            throw invalid();
        }

        public static String templateTable(Object scope, String logicalTable) {
            if (!Set.of("report_template", "platform_system_report_template").contains(logicalTable)) throw invalid();
            return table(scope, logicalTable);
        }

        public static String lineTable(Object scope, String logicalTable) {
            if (!Set.of("report_template_line", "platform_system_report_template_line").contains(logicalTable)) throw invalid();
            return table(scope, logicalTable);
        }

        private static <T> List<T> array(String value, Class<T> type) {
            if (value == null) return null;
            try {
                var node = JSON.readTree(value);
                if (node == null) throw invalid();
                if (node.isNull()) return null;
                if (!node.isArray()) throw invalid();
                return JSON.readerForListOf(type).readValue(value);
            } catch (JsonProcessingException failure) {
                throw new IllegalArgumentException("现金流目录配置JSON无效", failure);
            }
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="table" value="@com.fms.report.CashFlowItemCatalogMapper$FixedTableSql@table(scope, 'report_generation_rule')"/>
        SELECT template_code AS templateCode, rule_name AS ruleName, template_name AS templateName,
          report_type AS reportType, period_types_json AS periodTypesJson, period_label AS periodLabel,
          trial_basis AS trialBasis, generation_mode AS generationMode, enabled
        FROM `${table}` ORDER BY BINARY template_code
        </script>
        """)
    @ResultMap("com.fms.report.EnterpriseReportGenerationRuleMapper.reportGenerationRuleColumns")
    List<ReportGenerationRuleRow> selectRules(@Param("scope") Object scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="table" value="@com.fms.report.CashFlowItemCatalogMapper$FixedTableSql@templateTable(scope, logicalTable)"/>
        SELECT template_code AS templateCode, template_name AS templateName,
          accounting_standard AS accountingStandard, report_type AS reportType,
          source, source_template_code AS sourceTemplateCode, enabled,
          line_count AS lineCount, publish_status AS publishStatus,
          subject_version_code AS subjectVersionCode, current_version AS currentVersion,
          visible_columns_json AS visibleColumnsJson, original_updated_at_iso AS originalUpdatedAtIso
        FROM `${table}`
        <if test="logicalTable == 'platform_system_report_template'">WHERE BINARY publish_status=BINARY '已发布'</if>
        ORDER BY BINARY template_code
        </script>
        """)
    List<EnterpriseReportTemplateCurrentRow> selectTemplates(@Param("scope") Object scope,
        @Param("logicalTable") String logicalTable);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="table" value="@com.fms.report.CashFlowItemCatalogMapper$FixedTableSql@lineTable(scope, logicalTable)"/>
        SELECT template_code AS templateCode, item_key AS itemKey, line_no AS lineNo,
          item_code AS itemCode, item_name AS itemName, item_type AS itemType,
          display_type AS displayType, display_format AS displayFormat, indent_level AS indentLevel,
          bold, visible, remark, source_subjects_json AS sourceSubjectsJson,
          source_subject_mappings_json AS sourceSubjectMappingsJson, formula
        FROM `${table}` WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        ORDER BY line_no, BINARY item_key
        </script>
        """)
    List<EnterpriseReportTemplateLineRow> selectLines(@Param("scope") Object scope,
        @Param("logicalTable") String logicalTable, @Param("templateCode") String templateCode);

    default List<ReportGenerationRuleResponse> generationRules(Object scope) {
        return query(scope, () -> selectRules(scope)).stream().map(row -> {
            if (row == null || row.templateCode() == null || row.reportType() == null) throw invalid();
            List<String> periods = FixedTableSql.array(row.periodTypesJson(), String.class);
            if (periods == null || periods.isEmpty() || periods.stream().anyMatch(value -> value == null
                || !Set.of("MONTH", "QUARTER", "HALF_YEAR", "YEAR").contains(value))
                || periods.stream().distinct().count() != periods.size()) throw invalid();
            return new ReportGenerationRuleResponse(row.templateCode(), row.templateName(), row.reportType(),
                periods.getFirst(), row.periodLabel(), row.trialBasis(), row.generationMode(), flag(row.enabled()),
                row.ruleName(), periods);
        }).toList();
    }

    default List<ReportTemplateResponse> enterpriseTemplates(Object scope) {
        return templates(scope, "report_template", false);
    }

    default List<ReportTemplateResponse> systemPresets(Object scope) {
        return templates(scope, "platform_system_report_template", true);
    }

    private List<ReportTemplateResponse> templates(Object scope, String table, boolean system) {
        return query(scope, () -> selectTemplates(scope, table)).stream().map(row -> {
            if (row == null || row.templateCode() == null || row.reportType() == null || row.accountingStandard() == null
                || row.lineCount() == null || row.lineCount() < 0 || row.lineCount() > Integer.MAX_VALUE
                || (row.subjectVersionCode() != null && row.subjectVersionCode().contains("{年度}"))) throw invalid();
            return new ReportTemplateResponse(row.templateCode(), row.templateName(), row.accountingStandard(),
                row.reportType(), row.source(), row.sourceTemplateCode(), flag(row.enabled()), system,
                row.lineCount().intValue(), row.publishStatus(), row.subjectVersionCode(), row.currentVersion(),
                row.originalUpdatedAtIso() == null ? null : Instant.parse(row.originalUpdatedAtIso()));
        }).toList();
    }

    default List<ReportTemplateLineResponse> enterpriseLines(Object scope, String templateCode) {
        return lines(scope, "report_template_line", templateCode);
    }

    default List<ReportTemplateLineResponse> systemLines(Object scope, String templateCode) {
        return lines(scope, "platform_system_report_template_line", templateCode);
    }

    private List<ReportTemplateLineResponse> lines(Object scope, String table, String templateCode) {
        if (templateCode == null || templateCode.isBlank()) throw invalid();
        return query(scope, () -> selectLines(scope, table, templateCode)).stream().map(row -> {
            if (row == null || !templateCode.equals(row.templateCode()) || row.lineNo() == null || row.indentLevel() == null) throw invalid();
            return new ReportTemplateLineResponse(row.lineNo(), row.itemKey(), row.itemCode(), row.itemName(),
                row.itemType(), row.displayType(), row.displayFormat(), row.indentLevel(), nullableFlag(row.bold()),
                nullableFlag(row.visible()), row.remark(), FixedTableSql.array(row.sourceSubjectsJson(), String.class),
                FixedTableSql.array(row.sourceSubjectMappingsJson(), ReportTemplateSubjectMappingResponse.class), row.formula());
        }).toList();
    }

    private static <T> List<T> query(Object scope, Supplier<List<T>> query) {
        Runnable before;
        Runnable after;
        if (scope instanceof AccountingBusinessReadScope accounting) {
            before = accounting::beforeSql;
            after = accounting::afterSql;
        } else if (scope instanceof VoucherBusinessScope voucher) {
            before = voucher::beforeSql;
            after = voucher::afterSql;
        } else throw invalid();
        before.run();
        Throwable failure = null;
        try {
            List<T> rows = query.get();
            if (rows == null) throw invalid();
            return rows;
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            try { after.run(); }
            catch (RuntimeException | Error cleanup) {
                if (failure != null) failure.addSuppressed(cleanup);
                else throw cleanup;
            }
        }
    }

    private static boolean flag(Integer value) {
        if (value == null || (value != 0 && value != 1)) throw invalid();
        return value == 1;
    }

    private static Boolean nullableFlag(Integer value) { return value == null ? null : flag(value); }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("现金流目录固定来源无效"); }
}
