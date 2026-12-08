package com.fms.report;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.time.Instant;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Repository;
import org.springframework.context.annotation.Profile;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Repository
@Profile("!test")
public class InMemoryReportTemplateRepository implements ReportTemplateRepository {
    private static final String SMALL_STANDARD = "\u5c0f\u4f01\u4e1a\u4f1a\u8ba1\u51c6\u5219";
    private static final String GENERAL_STANDARD = "\u4e00\u822c\u4f01\u4e1a\u4f1a\u8ba1\u51c6\u5219";
    private static final String BALANCE_SHEET = "\u8d44\u4ea7\u8d1f\u503a\u8868";
    private static final String PROFIT_STATEMENT = "\u5229\u6da6\u8868";
    private static final String CASH_FLOW_STATEMENT = "\u73b0\u91d1\u6d41\u91cf\u8868";
    private static final String SYSTEM_SOURCE = "\u7cfb\u7edf\u6a21\u677f";
    private static final String PUBLISHED = "\u5df2\u53d1\u5e03";

    private final Map<String, ReportTemplateResponse> systemPresets = new LinkedHashMap<>();
    private final Map<String, Map<String, ReportTemplateResponse>> enterpriseTemplates = new LinkedHashMap<>();
    private final Map<String, List<ReportTemplateLineResponse>> systemLines = new LinkedHashMap<>();
    private final Map<String, Map<String, List<ReportTemplateLineResponse>>> enterpriseLines = new LinkedHashMap<>();
    private final Map<String, List<String>> systemVisibleColumns = new LinkedHashMap<>();
    private final Map<String, Map<String, List<String>>> enterpriseVisibleColumns = new LinkedHashMap<>();
    private final Map<String, List<ReportTemplateVersionSnapshot>> systemVersions = new LinkedHashMap<>();
    private final Map<String, Map<String, List<ReportTemplateVersionSnapshot>>> enterpriseVersions = new LinkedHashMap<>();
    private final Map<String, Map<String, ReportGenerationRuleResponse>> generationRules = new LinkedHashMap<>();

    public InMemoryReportTemplateRepository() {
        addSystemPreset("SMALL-BS", "\u5c0f\u4f0101\u8868", SMALL_STANDARD, BALANCE_SHEET, 53);
        addSystemPreset("SMALL-PS", "\u5c0f\u4f0102\u8868", SMALL_STANDARD, PROFIT_STATEMENT, 28);
        addSystemPreset("SMALL-CF", "\u5c0f\u4f0103\u8868", SMALL_STANDARD, CASH_FLOW_STATEMENT, 32);
        addSystemPreset("GENERAL-BS", "\u4f1a\u4f0101\u8868", GENERAL_STANDARD, BALANCE_SHEET, 68);
        addSystemPreset("GENERAL-PS", "\u4f1a\u4f0102\u8868", GENERAL_STANDARD, PROFIT_STATEMENT, 38);
        addSystemPreset("GENERAL-CF", "\u4f1a\u4f0103\u8868", GENERAL_STANDARD, CASH_FLOW_STATEMENT, 36);
    }

    @Override
    public synchronized List<ReportTemplateResponse> systemPresets() {
        return new ArrayList<>(systemPresets.values());
    }

    @Override
    public synchronized List<ReportTemplateResponse> enterpriseTemplates(String tenantCode) {
        return enterpriseTemplates.getOrDefault(tenantCode, Map.of()).values().stream()
            .sorted(Comparator.comparing(ReportTemplateResponse::templateCode))
            .toList();
    }

    @Override
    public synchronized Optional<ReportTemplateResponse> findSystemPreset(String templateCode) {
        return Optional.ofNullable(systemPresets.get(templateCode));
    }

    @Override
    public synchronized Optional<ReportTemplateResponse> findEnterpriseTemplate(String tenantCode, String templateCode) {
        return Optional.ofNullable(enterpriseTemplates.getOrDefault(tenantCode, Map.of()).get(templateCode));
    }

    @Override
    public synchronized ReportTemplateResponse saveSystemPreset(ReportTemplateResponse template) {
        rememberSystemPreset(template.templateCode());
        systemPresets.put(template.templateCode(), template);
        return template;
    }

    @Override
    public synchronized ReportTemplateResponse saveEnterpriseTemplate(String tenantCode, ReportTemplateResponse template) {
        rememberTenantState(tenantCode);
        enterpriseTemplates.computeIfAbsent(tenantCode, ignored -> new LinkedHashMap<>())
            .put(template.templateCode(), template);
        return template;
    }

    @Override
    public synchronized void deleteEnterpriseTemplate(String tenantCode, String templateCode) {
        rememberTenantState(tenantCode);
        Map<String, ReportTemplateResponse> templates = enterpriseTemplates.get(tenantCode);
        if (templates != null) templates.remove(templateCode);
        Map<String, List<ReportTemplateLineResponse>> lines = enterpriseLines.get(tenantCode);
        if (lines != null) lines.remove(templateCode);
        Map<String, List<String>> columns = enterpriseVisibleColumns.get(tenantCode);
        if (columns != null) columns.remove(templateCode);
        Map<String, List<ReportTemplateVersionSnapshot>> versions = enterpriseVersions.get(tenantCode);
        if (versions != null) versions.remove(templateCode);
        deleteGenerationRules(tenantCode, templateCode);
    }

    @Override
    public synchronized List<ReportTemplateLineResponse> templateLines(String tenantCode, String templateCode) {
        if ("system".equals(tenantCode)) {
            return copyLines(systemLines.getOrDefault(templateCode, List.of()));
        }
        List<ReportTemplateLineResponse> enterprise = enterpriseLines.getOrDefault(tenantCode, Map.of()).get(templateCode);
        if (enterprise != null) {
            List<ReportTemplateLineResponse> enriched = enrichLegacyEnterpriseLines(tenantCode, templateCode, enterprise);
            return copyLines(enriched);
        }
        return copyLines(systemLines.getOrDefault(templateCode, List.of()));
    }

    private List<ReportTemplateLineResponse> enrichLegacyEnterpriseLines(
        String tenantCode,
        String templateCode,
        List<ReportTemplateLineResponse> lines
    ) {
        ReportTemplateResponse template = enterpriseTemplates.getOrDefault(tenantCode, Map.of()).get(templateCode);
        if (template == null || template.sourceTemplateCode() == null || template.sourceTemplateCode().isBlank()) {
            return lines;
        }
        Map<String, ReportTemplateLineResponse> presetByKey = systemLines
            .getOrDefault(template.sourceTemplateCode(), List.of())
            .stream()
            .collect(java.util.stream.Collectors.toMap(ReportTemplateLineResponse::itemKey, line -> line, (first, ignored) -> first));
        return lines.stream().map(line -> {
            ReportTemplateLineResponse preset = presetByKey.get(line.itemKey());
            if (preset == null) return line;
            List<ReportTemplateSubjectMappingResponse> mappings = line.sourceSubjectMappings();
            if ((mappings == null || mappings.isEmpty())
                && line.sourceSubjects() != null && !line.sourceSubjects().isEmpty()
                && preset.sourceSubjectMappings() != null && !preset.sourceSubjectMappings().isEmpty()) {
                mappings = preset.sourceSubjectMappings();
            }
            String remark = line.remark();
            if ((remark == null || remark.isBlank()) && preset.remark() != null && !preset.remark().isBlank()) {
                remark = preset.remark();
            }
            return new ReportTemplateLineResponse(
                line.lineNo(), line.itemKey(), line.itemCode(), line.itemName(), line.itemType(), line.displayType(),
                line.displayFormat(), line.indentLevel(), line.bold(), line.visible(), remark, line.sourceSubjects(),
                mappings == null ? List.of() : mappings, line.formula()
            );
        }).toList();
    }

    @Override
    public synchronized void saveTemplateLines(String tenantCode, String templateCode, List<ReportTemplateLineResponse> lines) {
        rememberTenantState(tenantCode);
        enterpriseLines.computeIfAbsent(tenantCode, ignored -> new LinkedHashMap<>())
            .put(templateCode, copyLines(lines));
    }

    @Override
    public synchronized List<String> templateVisibleColumns(String tenantCode, String templateCode) {
        if ("system".equals(tenantCode)) {
            return List.copyOf(systemVisibleColumns.getOrDefault(templateCode, List.of()));
        }
        List<String> enterprise = enterpriseVisibleColumns.getOrDefault(tenantCode, Map.of()).get(templateCode);
        if (enterprise != null) {
            return List.copyOf(enterprise);
        }
        return List.copyOf(systemVisibleColumns.getOrDefault(templateCode, List.of()));
    }

    @Override
    public synchronized void saveTemplateVisibleColumns(String tenantCode, String templateCode, List<String> visibleColumns) {
        if ("system".equals(tenantCode)) {
            rememberSystemColumns(templateCode);
            systemVisibleColumns.put(templateCode, List.copyOf(visibleColumns));
            return;
        }
        rememberTenantState(tenantCode);
        enterpriseVisibleColumns.computeIfAbsent(tenantCode, ignored -> new LinkedHashMap<>())
            .put(templateCode, List.copyOf(visibleColumns));
    }

    @Override
    public synchronized List<ReportTemplateVersionSnapshot> templateVersions(String tenantCode, String templateCode) {
        if ("system".equals(tenantCode)) {
            return List.copyOf(systemVersions.getOrDefault(templateCode, List.of()));
        }
        List<ReportTemplateVersionSnapshot> enterprise = enterpriseVersions.getOrDefault(tenantCode, Map.of()).get(templateCode);
        if (enterprise != null) return List.copyOf(enterprise);
        return List.copyOf(systemVersions.getOrDefault(templateCode, List.of()));
    }

    @Override
    public synchronized void saveTemplateVersion(String tenantCode, String templateCode, ReportTemplateVersionSnapshot version) {
        if ("system".equals(tenantCode)) {
            rememberSystemVersions(templateCode);
            systemVersions.computeIfAbsent(templateCode, ignored -> new ArrayList<>()).add(version);
            return;
        }
        rememberTenantState(tenantCode);
        enterpriseVersions.computeIfAbsent(tenantCode, ignored -> new LinkedHashMap<>())
            .computeIfAbsent(templateCode, ignored -> new ArrayList<>())
            .add(version);
    }

    @Override
    public synchronized void saveSystemTemplateLines(String templateCode, List<ReportTemplateLineResponse> lines) {
        rememberSystemLines(templateCode);
        systemLines.put(templateCode, copyLines(lines));
    }

    @Override
    public synchronized List<ReportGenerationRuleResponse> generationRules(String tenantCode) {
        return generationRules.getOrDefault(tenantCode, Map.of()).values().stream()
            .sorted(Comparator
                .comparing(ReportGenerationRuleResponse::templateCode)
                .thenComparing(rule -> periodOrder(rule.periodType())))
            .toList();
    }

    @Override
    public synchronized Optional<ReportGenerationRuleResponse> findGenerationRule(
        String tenantCode,
        String templateCode,
        String periodType
    ) {
        return Optional.ofNullable(generationRules.getOrDefault(tenantCode, Map.of()).get(ruleKey(templateCode, periodType)));
    }

    @Override
    public synchronized ReportGenerationRuleResponse saveGenerationRule(String tenantCode, ReportGenerationRuleResponse rule) {
        rememberTenantState(tenantCode);
        generationRules.computeIfAbsent(tenantCode, ignored -> new LinkedHashMap<>())
            .put(ruleKey(rule.templateCode(), rule.periodType()), rule);
        return rule;
    }

    @Override
    public synchronized void deleteLegacyGenerationRules(String tenantCode, String templateCode) {
        rememberTenantState(tenantCode);
        Map<String, ReportGenerationRuleResponse> tenantRules = generationRules.get(tenantCode);
        if (tenantRules == null) return;
        tenantRules.entrySet().removeIf(entry -> templateCode.equals(entry.getValue().templateCode())
            && !"MULTI".equals(entry.getValue().periodType()));
    }

    @Override
    public synchronized void deleteGenerationRules(String tenantCode, String templateCode) {
        rememberTenantState(tenantCode);
        Map<String, ReportGenerationRuleResponse> tenantRules = generationRules.get(tenantCode);
        if (tenantRules != null) {
            tenantRules.entrySet().removeIf(entry -> templateCode.equals(entry.getValue().templateCode()));
        }
    }

    private void addSystemPreset(String code, String name, String standard, String reportType, int lineCount) {
        List<ReportTemplateLineResponse> lines = defaultLines(code, reportType);
        systemPresets.put(code, new ReportTemplateResponse(
            code,
            name,
            standard,
            reportType,
            SYSTEM_SOURCE,
            null,
            true,
            true,
            lines.size(),
            PUBLISHED
        ));
        systemLines.put(code, lines);
        saveTemplateVersion("system", code, new ReportTemplateVersionSnapshot("v1", Instant.now(), systemLines.get(code)));
    }

    private List<ReportTemplateLineResponse> defaultLines(String templateCode, String reportType) {
        List<ReportTemplateLineResponse> lines;
        if (BALANCE_SHEET.equals(reportType)) {
            lines = templateCode.startsWith("GENERAL-") ? generalBalanceSheetLines() : smallBalanceSheetLines();
        } else if (PROFIT_STATEMENT.equals(reportType)) {
            lines = templateCode.startsWith("GENERAL-") ? generalProfitStatementLines() : smallProfitStatementLines();
        } else {
            lines = templateCode.startsWith("GENERAL-") ? generalCashFlowLines() : smallCashFlowLines();
        }
        if (CASH_FLOW_STATEMENT.equals(reportType)) {
            lines = describeCashFlowAcquisition(lines);
        }
        return ensureExplicitMappings(lines, reportType);
    }

    private List<ReportTemplateLineResponse> smallBalanceSheetLines() {
        List<ReportTemplateLineResponse> lines = new ArrayList<>();
        lines.add(title(1, "BS_CURRENT_ASSETS", "\u6d41\u52a8\u8d44\u4ea7\uff1a"));
        lines.add(data(2, "MONETARY_FUNDS", "\u8d27\u5e01\u8d44\u91d1", "1001", "1002", "1012"));
        lines.add(data(3, "SHORT_TERM_INVESTMENTS", "\u77ed\u671f\u6295\u8d44", "1101"));
        lines.add(data(4, "NOTES_RECEIVABLE", "\u5e94\u6536\u7968\u636e", "1121"));
        lines.add(data(5, "ACCOUNTS_RECEIVABLE", "\u5e94\u6536\u8d26\u6b3e", "1122"));
        lines.add(data(6, "PREPAYMENTS", "\u9884\u4ed8\u8d26\u6b3e", "1123"));
        lines.add(data(7, "DIVIDENDS_RECEIVABLE", "\u5e94\u6536\u80a1\u5229", "1131"));
        lines.add(data(8, "INTEREST_RECEIVABLE", "\u5e94\u6536\u5229\u606f", "1132"));
        lines.add(data(9, "OTHER_RECEIVABLES", "\u5176\u4ed6\u5e94\u6536\u6b3e", "1221"));
        lines.add(mappedData(10, "INVENTORIES", "\u5b58\u8d27",
            mapping("1401", "加项", "余额", "材料采购"), mapping("1402", "加项", "余额", "在途物资"),
            mapping("1403", "加项", "余额", "原材料"), mapping("1404", "加项", "余额", "材料成本差异按净额"),
            mapping("1405", "加项", "余额", "库存商品"), mapping("1407", "加项", "余额", "委托加工物资"),
            mapping("1411", "加项", "余额", "周转材料"), mapping("1421", "加项", "余额", "消耗性生物资产"),
            mapping("4001", "加项", "余额", "生产成本"), mapping("1406", "抵减", "余额", "商品进销差价按净额")));
        lines.add(data(11, "RAW_MATERIALS", "\u5176\u4e2d\uff1a\u539f\u6750\u6599", "1403"));
        lines.add(data(12, "WORK_IN_PROGRESS", "\u5728\u4ea7\u54c1", "4001"));
        lines.add(data(13, "INVENTORY_GOODS", "\u5e93\u5b58\u5546\u54c1", "1405"));
        lines.add(data(14, "TURNOVER_MATERIALS", "\u5468\u8f6c\u6750\u6599", "1411"));
        lines.add(data(15, "CONSUMABLE_BIOLOGICAL_ASSETS", "\u6d88\u8017\u6027\u751f\u7269\u8d44\u4ea7", "1421"));
        lines.add(data(16, "OTHER_CURRENT_ASSETS", "\u5176\u4ed6\u6d41\u52a8\u8d44\u4ea7", "1901"));
        lines.add(formula(17, "CURRENT_ASSETS_TOTAL", "\u6d41\u52a8\u8d44\u4ea7\u5408\u8ba1", "MONETARY_FUNDS+SHORT_TERM_INVESTMENTS+NOTES_RECEIVABLE+ACCOUNTS_RECEIVABLE+PREPAYMENTS+DIVIDENDS_RECEIVABLE+INTEREST_RECEIVABLE+OTHER_RECEIVABLES+INVENTORIES+OTHER_CURRENT_ASSETS"));
        lines.add(title(18, "BS_NON_CURRENT_ASSETS", "\u975e\u6d41\u52a8\u8d44\u4ea7\uff1a"));
        lines.add(data(19, "LONG_TERM_BOND_INVESTMENTS", "\u957f\u671f\u503a\u5238\u6295\u8d44", "1501"));
        lines.add(data(20, "LONG_TERM_EQUITY_INVESTMENTS", "\u957f\u671f\u80a1\u6743\u6295\u8d44", "1511"));
        lines.add(data(21, "FIXED_ASSETS_ORIGINAL_COST", "\u56fa\u5b9a\u8d44\u4ea7\u539f\u4ef7", "1601"));
        lines.add(data(22, "ACCUMULATED_DEPRECIATION", "\u51cf\uff1a\u7d2f\u8ba1\u6298\u65e7", "1602"));
        lines.add(formula(23, "FIXED_ASSETS_NET_VALUE", "\u56fa\u5b9a\u8d44\u4ea7\u8d26\u9762\u4ef7\u503c", "FIXED_ASSETS_ORIGINAL_COST-ACCUMULATED_DEPRECIATION"));
        lines.add(data(24, "CONSTRUCTION_IN_PROGRESS", "\u5728\u5efa\u5de5\u7a0b", "1604"));
        lines.add(data(25, "ENGINEERING_MATERIALS", "\u5de5\u7a0b\u7269\u8d44", "1605"));
        lines.add(data(26, "FIXED_ASSETS_CLEANUP", "\u56fa\u5b9a\u8d44\u4ea7\u6e05\u7406", "1606"));
        lines.add(mappedData(27, "PRODUCTIVE_BIOLOGICAL_ASSETS", "\u751f\u4ea7\u6027\u751f\u7269\u8d44\u4ea7",
            mapping("1621", "加项", "余额", "生产性生物资产"), mapping("1622", "抵减", "余额", "累计折旧")));
        lines.add(mappedData(28, "INTANGIBLE_ASSETS", "\u65e0\u5f62\u8d44\u4ea7",
            mapping("1701", "加项", "余额", "无形资产"), mapping("1702", "抵减", "余额", "累计摊销")));
        lines.add(data(29, "DEVELOPMENT_EXPENDITURE", "\u5f00\u53d1\u652f\u51fa", "4301"));
        lines.add(data(30, "LONG_TERM_PREPAID_EXPENSES", "\u957f\u671f\u5f85\u644a\u8d39\u7528", "1801"));
        lines.add(data(31, "OTHER_NON_CURRENT_ASSETS", "\u5176\u4ed6\u975e\u6d41\u52a8\u8d44\u4ea7", "1901"));
        lines.add(formula(32, "NON_CURRENT_ASSETS_TOTAL", "\u975e\u6d41\u52a8\u8d44\u4ea7\u5408\u8ba1", "LONG_TERM_BOND_INVESTMENTS+LONG_TERM_EQUITY_INVESTMENTS+FIXED_ASSETS_NET_VALUE+CONSTRUCTION_IN_PROGRESS+ENGINEERING_MATERIALS+FIXED_ASSETS_CLEANUP+PRODUCTIVE_BIOLOGICAL_ASSETS+INTANGIBLE_ASSETS+DEVELOPMENT_EXPENDITURE+LONG_TERM_PREPAID_EXPENSES+OTHER_NON_CURRENT_ASSETS"));
        lines.add(formula(33, "ASSET_TOTAL", "\u8d44\u4ea7\u603b\u8ba1", "CURRENT_ASSETS_TOTAL+NON_CURRENT_ASSETS_TOTAL"));
        lines.add(title(34, "BS_CURRENT_LIABILITIES", "\u6d41\u52a8\u8d1f\u503a\uff1a"));
        lines.add(data(35, "SHORT_TERM_BORROWINGS", "\u77ed\u671f\u501f\u6b3e", "2001"));
        lines.add(data(36, "NOTES_PAYABLE", "\u5e94\u4ed8\u7968\u636e", "2201"));
        lines.add(data(37, "ACCOUNTS_PAYABLE", "\u5e94\u4ed8\u8d26\u6b3e", "2202"));
        lines.add(data(38, "ADVANCE_RECEIPTS", "\u9884\u6536\u8d26\u6b3e", "2203"));
        lines.add(data(39, "EMPLOYEE_BENEFITS_PAYABLE", "\u5e94\u4ed8\u804c\u5de5\u85aa\u916c", "2211"));
        lines.add(data(40, "TAXES_PAYABLE", "\u5e94\u4ea4\u7a0e\u8d39", "2221"));
        lines.add(data(41, "INTEREST_PAYABLE", "\u5e94\u4ed8\u5229\u606f", "2231"));
        lines.add(data(42, "PROFIT_PAYABLE", "\u5e94\u4ed8\u5229\u6da6", "2232"));
        lines.add(data(43, "OTHER_PAYABLES", "\u5176\u4ed6\u5e94\u4ed8\u6b3e", "2241"));
        lines.add(data(44, "OTHER_CURRENT_LIABILITIES", "\u5176\u4ed6\u6d41\u52a8\u8d1f\u503a", "2401"));
        lines.add(formula(45, "CURRENT_LIABILITIES_TOTAL", "\u6d41\u52a8\u8d1f\u503a\u5408\u8ba1", "SHORT_TERM_BORROWINGS+NOTES_PAYABLE+ACCOUNTS_PAYABLE+ADVANCE_RECEIPTS+EMPLOYEE_BENEFITS_PAYABLE+TAXES_PAYABLE+INTEREST_PAYABLE+PROFIT_PAYABLE+OTHER_PAYABLES+OTHER_CURRENT_LIABILITIES"));
        lines.add(title(46, "BS_NON_CURRENT_LIABILITIES", "\u975e\u6d41\u52a8\u8d1f\u503a\uff1a"));
        lines.add(data(47, "LONG_TERM_BORROWINGS", "\u957f\u671f\u501f\u6b3e", "2501"));
        lines.add(data(48, "LONG_TERM_PAYABLES", "\u957f\u671f\u5e94\u4ed8\u6b3e", "2701"));
        lines.add(data(49, "DEFERRED_INCOME", "\u9012\u5ef6\u6536\u76ca", "2401"));
        lines.add(dataWithRemark(50, "OTHER_NON_CURRENT_LIABILITIES", "\u5176\u4ed6\u975e\u6d41\u52a8\u8d1f\u503a", "系统无固定一级科目；企业模板需从对应科目版本选择实际使用的其他非流动负债科目。"));
        lines.add(formula(51, "NON_CURRENT_LIABILITIES_TOTAL", "\u975e\u6d41\u52a8\u8d1f\u503a\u5408\u8ba1", "LONG_TERM_BORROWINGS+LONG_TERM_PAYABLES+DEFERRED_INCOME+OTHER_NON_CURRENT_LIABILITIES"));
        lines.add(formula(52, "LIABILITY_TOTAL", "\u8d1f\u503a\u5408\u8ba1", "CURRENT_LIABILITIES_TOTAL+NON_CURRENT_LIABILITIES_TOTAL"));
        lines.add(title(53, "BS_EQUITY", "\u6240\u6709\u8005\u6743\u76ca\uff1a"));
        lines.add(data(54, "PAID_IN_CAPITAL", "\u5b9e\u6536\u8d44\u672c", "3001"));
        lines.add(data(55, "CAPITAL_RESERVE", "\u8d44\u672c\u516c\u79ef", "3002"));
        lines.add(data(56, "SURPLUS_RESERVE", "\u76c8\u4f59\u516c\u79ef", "3101"));
        lines.add(data(57, "RETAINED_EARNINGS", "\u672a\u5206\u914d\u5229\u6da6", "3104"));
        lines.add(formula(58, "EQUITY_TOTAL", "\u6240\u6709\u8005\u6743\u76ca\u5408\u8ba1", "PAID_IN_CAPITAL+CAPITAL_RESERVE+SURPLUS_RESERVE+RETAINED_EARNINGS"));
        lines.add(formula(59, "LIABILITY_AND_EQUITY_TOTAL", "\u8d1f\u503a\u548c\u6240\u6709\u8005\u6743\u76ca\u603b\u8ba1", "LIABILITY_TOTAL+EQUITY_TOTAL"));
        return lines;
    }

    private List<ReportTemplateLineResponse> generalBalanceSheetLines() {
        List<ReportTemplateLineResponse> lines = new ArrayList<>();
        lines.add(title(1, "BS_CURRENT_ASSETS", "流动资产："));
        lines.add(data(2, "MONETARY_FUNDS", "货币资金", "1001", "1002", "1012"));
        lines.add(data(3, "TRADING_FINANCIAL_ASSETS", "交易性金融资产", "1101"));
        lines.add(mappedData(4, "NOTES_RECEIVABLE", "应收票据",
            mapping("1121", "加项", "明细借方余额", "应收票据期末借方余额"),
            mapping("1231", "抵减", "明细贷方余额", "坏账准备中归属于应收票据的部分")));
        lines.add(mappedData(5, "ACCOUNTS_RECEIVABLE", "应收账款",
            mapping("1122", "加项", "明细借方余额", "应收账款明细借方余额"),
            mapping("2203", "加项", "明细借方余额", "预收账款明细借方余额重分类"),
            mapping("1231", "抵减", "明细贷方余额", "坏账准备中归属于应收账款的部分")));
        lines.add(data(6, "RECEIVABLE_FINANCING", "应收款项融资", "1124"));
        lines.add(mappedData(7, "PREPAYMENTS", "预付款项",
            mapping("1123", "加项", "明细借方余额", "预付账款明细借方余额"),
            mapping("2202", "加项", "明细借方余额", "应付账款明细借方余额重分类")));
        lines.add(mappedData(8, "OTHER_RECEIVABLES", "其他应收款",
            mapping("1131", "加项", "明细借方余额", "应收股利"),
            mapping("1132", "加项", "明细借方余额", "应收利息"),
            mapping("1221", "加项", "明细借方余额", "其他应收款"),
            mapping("1231", "抵减", "明细贷方余额", "坏账准备中归属于其他应收款的部分")));
        lines.add(mappedData(9, "INVENTORIES", "存货",
            mapping("1401", "加项", "余额", "材料采购"), mapping("1402", "加项", "余额", "在途物资"),
            mapping("1403", "加项", "余额", "原材料"), mapping("1404", "加项", "余额", "材料成本差异按净额"),
            mapping("1405", "加项", "余额", "库存商品"), mapping("1406", "加项", "余额", "发出商品"),
            mapping("1408", "加项", "余额", "委托加工物资"), mapping("1411", "加项", "余额", "周转材料"),
            mapping("1421", "加项", "余额", "消耗性生物资产"), mapping("5001", "加项", "余额", "生产成本"),
            mapping("1471", "抵减", "余额", "存货跌价准备"), mapping("1407", "抵减", "余额", "商品进销差价")));
        lines.add(mappedData(10, "CONTRACT_ASSETS", "合同资产",
            mapping("1321", "加项", "余额", "合同资产"), mapping("1322", "抵减", "余额", "合同资产减值准备")));
        lines.add(mappedData(11, "HELD_FOR_SALE_ASSETS", "持有待售资产",
            mapping("1481", "加项", "余额", "持有待售资产"), mapping("1482", "抵减", "余额", "持有待售资产减值准备")));
        lines.add(data(12, "CURRENT_ASSETS_DUE_WITHIN_ONE_YEAR", "一年内到期的非流动资产", "1501", "1503", "1531"));
        lines.add(dataWithRemark(13, "OTHER_CURRENT_ASSETS", "其他流动资产", "系统无固定一级科目；企业模板需从对应科目版本选择实际使用的其他流动资产科目。"));
        lines.add(formula(14, "CURRENT_ASSETS_TOTAL", "流动资产合计", "MONETARY_FUNDS+TRADING_FINANCIAL_ASSETS+NOTES_RECEIVABLE+ACCOUNTS_RECEIVABLE+RECEIVABLE_FINANCING+PREPAYMENTS+OTHER_RECEIVABLES+INVENTORIES+CONTRACT_ASSETS+HELD_FOR_SALE_ASSETS+CURRENT_ASSETS_DUE_WITHIN_ONE_YEAR+OTHER_CURRENT_ASSETS"));
        lines.add(title(15, "BS_NON_CURRENT_ASSETS", "非流动资产："));
        lines.add(mappedData(16, "DEBT_INVESTMENTS", "债权投资",
            mapping("1501", "加项", "余额", "债权投资"), mapping("1502", "抵减", "余额", "债权投资减值准备")));
        lines.add(data(17, "OTHER_DEBT_INVESTMENTS", "其他债权投资", "1503"));
        lines.add(mappedData(18, "LONG_TERM_EQUITY_INVESTMENTS", "长期股权投资",
            mapping("1511", "加项", "余额", "长期股权投资"), mapping("1512", "抵减", "余额", "长期股权投资减值准备")));
        lines.add(data(19, "OTHER_EQUITY_INVESTMENTS", "其他权益工具投资", "1504"));
        lines.add(dataWithRemark(20, "OTHER_NON_CURRENT_FINANCIAL_ASSETS", "其他非流动金融资产", "系统无固定一级科目；企业模板需从对应科目版本选择实际使用的其他非流动金融资产科目。"));
        lines.add(mappedData(21, "INVESTMENT_PROPERTIES", "投资性房地产",
            mapping("1521", "加项", "余额", "投资性房地产成本或公允价值"),
            mapping("1522", "抵减", "余额", "累计折旧或摊销"), mapping("1523", "抵减", "余额", "减值准备"),
            mapping("1524", "加项", "余额", "公允价值变动")));
        lines.add(mappedData(22, "FIXED_ASSETS", "固定资产",
            mapping("1601", "加项", "余额", "固定资产原价"), mapping("1602", "抵减", "余额", "累计折旧"),
            mapping("1603", "抵减", "余额", "固定资产减值准备"), mapping("1606", "加项", "余额", "固定资产清理净额")));
        lines.add(mappedData(23, "CONSTRUCTION_IN_PROGRESS", "在建工程",
            mapping("1604", "加项", "余额", "在建工程"), mapping("1605", "抵减", "余额", "在建工程减值准备")));
        lines.add(mappedData(24, "PRODUCTIVE_BIOLOGICAL_ASSETS", "生产性生物资产",
            mapping("1621", "加项", "余额", "生产性生物资产"), mapping("1622", "抵减", "余额", "累计折旧")));
        lines.add(mappedData(25, "OIL_AND_GAS_ASSETS", "油气资产",
            mapping("1631", "加项", "余额", "油气资产"), mapping("1632", "抵减", "余额", "累计折耗"),
            mapping("1633", "抵减", "余额", "减值准备")));
        lines.add(mappedData(26, "RIGHT_OF_USE_ASSETS", "使用权资产",
            mapping("1811", "加项", "余额", "使用权资产"), mapping("1812", "抵减", "余额", "累计折旧"),
            mapping("1813", "抵减", "余额", "减值准备")));
        lines.add(mappedData(27, "INTANGIBLE_ASSETS", "无形资产",
            mapping("1701", "加项", "余额", "无形资产"), mapping("1702", "抵减", "余额", "累计摊销"),
            mapping("1703", "抵减", "余额", "减值准备")));
        lines.add(data(28, "DEVELOPMENT_EXPENDITURE", "开发支出", "5301"));
        lines.add(data(29, "GOODWILL", "商誉", "1711"));
        lines.add(data(30, "LONG_TERM_PREPAID_EXPENSES", "长期待摊费用", "1801"));
        lines.add(data(31, "DEFERRED_TAX_ASSETS", "递延所得税资产", "1811"));
        lines.add(dataWithRemark(32, "OTHER_NON_CURRENT_ASSETS", "其他非流动资产", "系统无固定一级科目；企业模板需从对应科目版本选择实际使用的其他非流动资产科目。"));
        lines.add(formula(33, "NON_CURRENT_ASSETS_TOTAL", "非流动资产合计", "DEBT_INVESTMENTS+OTHER_DEBT_INVESTMENTS+LONG_TERM_EQUITY_INVESTMENTS+OTHER_EQUITY_INVESTMENTS+OTHER_NON_CURRENT_FINANCIAL_ASSETS+INVESTMENT_PROPERTIES+FIXED_ASSETS+CONSTRUCTION_IN_PROGRESS+PRODUCTIVE_BIOLOGICAL_ASSETS+OIL_AND_GAS_ASSETS+RIGHT_OF_USE_ASSETS+INTANGIBLE_ASSETS+DEVELOPMENT_EXPENDITURE+GOODWILL+LONG_TERM_PREPAID_EXPENSES+DEFERRED_TAX_ASSETS+OTHER_NON_CURRENT_ASSETS"));
        lines.add(formula(34, "ASSET_TOTAL", "资产总计", "CURRENT_ASSETS_TOTAL+NON_CURRENT_ASSETS_TOTAL"));
        lines.add(title(35, "BS_CURRENT_LIABILITIES", "流动负债："));
        lines.add(data(36, "SHORT_TERM_BORROWINGS", "短期借款", "2001"));
        lines.add(data(37, "TRADING_FINANCIAL_LIABILITIES", "交易性金融负债", "2101"));
        lines.add(data(38, "NOTES_PAYABLE", "应付票据", "2201"));
        lines.add(mappedData(39, "ACCOUNTS_PAYABLE", "应付账款",
            mapping("2202", "加项", "明细贷方余额", "应付账款明细贷方余额"),
            mapping("1123", "加项", "明细贷方余额", "预付账款明细贷方余额重分类")));
        lines.add(mappedData(40, "ADVANCE_RECEIPTS", "预收款项",
            mapping("2203", "加项", "明细贷方余额", "预收账款明细贷方余额"),
            mapping("1122", "加项", "明细贷方余额", "应收账款明细贷方余额重分类")));
        lines.add(data(41, "CONTRACT_LIABILITIES", "合同负债", "2411"));
        lines.add(data(42, "EMPLOYEE_BENEFITS_PAYABLE", "应付职工薪酬", "2211"));
        lines.add(data(43, "TAXES_PAYABLE", "应交税费", "2221"));
        lines.add(data(44, "OTHER_PAYABLES", "其他应付款", "2231", "2232", "2241"));
        lines.add(data(45, "HELD_FOR_SALE_LIABILITIES", "持有待售负债", "2245"));
        lines.add(data(46, "CURRENT_LIABILITIES_DUE_WITHIN_ONE_YEAR", "一年内到期的非流动负债", "2501", "2502", "2701", "2702", "2801"));
        lines.add(dataWithRemark(47, "OTHER_CURRENT_LIABILITIES", "其他流动负债", "系统无固定一级科目；企业模板需从对应科目版本选择实际使用的其他流动负债科目。"));
        lines.add(formula(48, "CURRENT_LIABILITIES_TOTAL", "流动负债合计", "SHORT_TERM_BORROWINGS+TRADING_FINANCIAL_LIABILITIES+NOTES_PAYABLE+ACCOUNTS_PAYABLE+ADVANCE_RECEIPTS+CONTRACT_LIABILITIES+EMPLOYEE_BENEFITS_PAYABLE+TAXES_PAYABLE+OTHER_PAYABLES+HELD_FOR_SALE_LIABILITIES+CURRENT_LIABILITIES_DUE_WITHIN_ONE_YEAR+OTHER_CURRENT_LIABILITIES"));
        lines.add(title(49, "BS_NON_CURRENT_LIABILITIES", "非流动负债："));
        lines.add(data(50, "LONG_TERM_BORROWINGS", "长期借款", "2501"));
        lines.add(data(51, "BONDS_PAYABLE", "应付债券", "2502"));
        lines.add(data(52, "LONG_TERM_PAYABLES", "长期应付款", "2701"));
        lines.add(data(53, "LEASE_LIABILITIES", "租赁负债", "2702"));
        lines.add(data(54, "SPECIAL_PAYABLES", "专项应付款", "2711"));
        lines.add(data(55, "ESTIMATED_LIABILITIES", "预计负债", "2801"));
        lines.add(data(56, "DEFERRED_INCOME", "递延收益", "2401"));
        lines.add(data(57, "DEFERRED_TAX_LIABILITIES", "递延所得税负债", "2901"));
        lines.add(dataWithRemark(58, "OTHER_NON_CURRENT_LIABILITIES", "其他非流动负债", "系统无固定一级科目；企业模板需从对应科目版本选择实际使用的其他非流动负债科目。"));
        lines.add(formula(59, "NON_CURRENT_LIABILITIES_TOTAL", "非流动负债合计", "LONG_TERM_BORROWINGS+BONDS_PAYABLE+LONG_TERM_PAYABLES+LEASE_LIABILITIES+SPECIAL_PAYABLES+ESTIMATED_LIABILITIES+DEFERRED_INCOME+DEFERRED_TAX_LIABILITIES+OTHER_NON_CURRENT_LIABILITIES"));
        lines.add(formula(60, "LIABILITY_TOTAL", "负债合计", "CURRENT_LIABILITIES_TOTAL+NON_CURRENT_LIABILITIES_TOTAL"));
        lines.add(title(61, "BS_EQUITY", "所有者权益（或股东权益）："));
        lines.add(data(62, "PAID_IN_CAPITAL", "实收资本（或股本）", "4001"));
        lines.add(data(63, "OTHER_EQUITY_INSTRUMENTS", "其他权益工具", "4401"));
        lines.add(data(64, "CAPITAL_RESERVE", "资本公积", "4002"));
        lines.add(data(65, "TREASURY_SHARES", "减：库存股", "4201"));
        lines.add(data(66, "OTHER_COMPREHENSIVE_INCOME", "其他综合收益", "4003"));
        lines.add(data(67, "SPECIAL_RESERVE", "专项储备", "4301"));
        lines.add(data(68, "SURPLUS_RESERVE", "盈余公积", "4101"));
        lines.add(data(69, "RETAINED_EARNINGS", "未分配利润", "4104"));
        lines.add(formula(70, "EQUITY_TOTAL", "所有者权益合计", "PAID_IN_CAPITAL+OTHER_EQUITY_INSTRUMENTS+CAPITAL_RESERVE-TREASURY_SHARES+OTHER_COMPREHENSIVE_INCOME+SPECIAL_RESERVE+SURPLUS_RESERVE+RETAINED_EARNINGS"));
        lines.add(formula(71, "LIABILITY_AND_EQUITY_TOTAL", "负债和所有者权益总计", "LIABILITY_TOTAL+EQUITY_TOTAL"));
        return lines;
    }

    private List<ReportTemplateLineResponse> smallProfitStatementLines() {
        List<ReportTemplateLineResponse> lines = new ArrayList<>();
        lines.add(data(1, "OPERATING_REVENUE", "一、营业收入", "5001", "5051"));
        lines.add(data(2, "OPERATING_COST", "减：营业成本", "5401", "5402"));
        lines.add(data(3, "TAXES_AND_SURCHARGES", "税金及附加", "5403"));
        lines.add(data(4, "CONSUMPTION_TAX", "其中：消费税", "5403"));
        lines.add(data(5, "URBAN_MAINTENANCE_TAX", "城市维护建设税", "5403"));
        lines.add(data(6, "EDUCATION_SURCHARGE", "教育费附加", "5403"));
        lines.add(data(7, "RESOURCE_TAX", "资源税", "5403"));
        lines.add(data(8, "LAND_VALUE_ADDED_TAX", "土地增值税", "5403"));
        lines.add(data(9, "URBAN_LAND_USE_TAX", "城镇土地使用税", "5403"));
        lines.add(data(10, "PROPERTY_TAX", "房产税", "5403"));
        lines.add(data(11, "VEHICLE_AND_VESSEL_TAX", "车船税", "5403"));
        lines.add(data(12, "STAMP_TAX", "印花税", "5403"));
        lines.add(data(13, "ENVIRONMENTAL_PROTECTION_TAX", "环境保护税", "5403"));
        lines.add(data(14, "SELLING_EXPENSES", "销售费用", "5601"));
        lines.add(data(15, "COMMODITY_REPAIR_EXPENSE", "其中：商品维修费", "5601"));
        lines.add(data(16, "ADVERTISING_EXPENSE", "广告费和业务宣传费", "5601"));
        lines.add(data(17, "ADMIN_EXPENSES", "管理费用", "5602"));
        lines.add(data(18, "STARTUP_EXPENSE", "其中：开办费", "5602"));
        lines.add(data(19, "BUSINESS_ENTERTAINMENT_EXPENSE", "业务招待费", "5602"));
        lines.add(data(20, "RESEARCH_EXPENSE", "研究费用", "5602"));
        lines.add(data(21, "FINANCE_EXPENSES", "财务费用", "5603"));
        lines.add(data(22, "INTEREST_EXPENSE", "其中：利息费用（收入以“-”号填列）", "5603"));
        lines.add(data(23, "INVESTMENT_INCOME", "加：投资收益（损失以“-”号填列）", "5111"));
        lines.add(formula(24, "OPERATING_PROFIT", "二、营业利润（亏损以“-”号填列）", "OPERATING_REVENUE-OPERATING_COST-TAXES_AND_SURCHARGES-SELLING_EXPENSES-ADMIN_EXPENSES-FINANCE_EXPENSES+INVESTMENT_INCOME"));
        lines.add(data(25, "NON_OPERATING_INCOME", "加：营业外收入", "5301"));
        lines.add(data(26, "GOVERNMENT_GRANTS", "其中：政府补助", "5301"));
        lines.add(data(27, "NON_OPERATING_EXPENSES", "减：营业外支出", "5711"));
        lines.add(data(28, "BAD_DEBT_LOSS", "其中：坏账损失", "5711"));
        lines.add(data(29, "UNRECOVERABLE_BOND_INVESTMENT_LOSS", "无法收回的长期债券投资损失", "5711"));
        lines.add(data(30, "UNRECOVERABLE_EQUITY_INVESTMENT_LOSS", "无法收回的长期股权投资损失", "5711"));
        lines.add(data(31, "FORCE_MAJEURE_LOSS", "自然灾害等不可抗力因素造成的损失", "5711"));
        lines.add(data(32, "TAX_LATE_FEE", "税收滞纳金", "5711"));
        lines.add(formula(33, "PROFIT_TOTAL", "三、利润总额（亏损总额以“-”号填列）", "OPERATING_PROFIT+NON_OPERATING_INCOME-NON_OPERATING_EXPENSES"));
        lines.add(data(34, "INCOME_TAX_EXPENSE", "减：所得税费用", "5801"));
        lines.add(formula(35, "NET_PROFIT", "四、净利润（净亏损以“-”号填列）", "PROFIT_TOTAL-INCOME_TAX_EXPENSE"));
        return lines;
    }

    private List<ReportTemplateLineResponse> generalProfitStatementLines() {
        List<ReportTemplateLineResponse> lines = new ArrayList<>();
        lines.add(data(1, "OPERATING_REVENUE", "一、营业收入", "6001", "6051"));
        lines.add(data(2, "OPERATING_COST", "减：营业成本", "6401", "6402"));
        lines.add(data(3, "TAXES_AND_SURCHARGES", "税金及附加", "6403"));
        lines.add(data(4, "SELLING_EXPENSES", "销售费用", "6601"));
        lines.add(data(5, "ADMIN_EXPENSES", "管理费用", "6602"));
        lines.add(data(6, "R_AND_D_EXPENSES", "研发费用", "6604"));
        lines.add(data(7, "FINANCE_EXPENSES", "财务费用", "6603"));
        lines.add(data(8, "INTEREST_EXPENSE", "其中：利息费用", "6603"));
        lines.add(data(9, "INTEREST_INCOME", "利息收入", "6603"));
        lines.add(data(10, "OTHER_INCOME", "加：其他收益", "6117"));
        lines.add(data(11, "INVESTMENT_INCOME", "投资收益（损失以“-”号填列）", "6111"));
        lines.add(data(12, "ASSOCIATE_INVESTMENT_INCOME", "其中：对联营企业和合营企业的投资收益", "6111"));
        lines.add(data(13, "AMORTIZED_COST_DERECOGNITION_INCOME", "以摊余成本计量的金融资产终止确认收益", "6111"));
        lines.add(dataWithRemark(14, "NET_HEDGE_INCOME", "净敞口套期收益（损失以“-”号填列）", "系统无固定一级科目；企业模板需按企业套期会计科目设置取数关系。"));
        lines.add(data(15, "FAIR_VALUE_CHANGE_INCOME", "公允价值变动收益（损失以“-”号填列）", "6101"));
        lines.add(data(16, "CREDIT_IMPAIRMENT_LOSS", "信用减值损失（损失以“-”号填列）", "6702"));
        lines.add(data(17, "ASSET_IMPAIRMENT_LOSS", "资产减值损失（损失以“-”号填列）", "6701"));
        lines.add(data(18, "ASSET_DISPOSAL_INCOME", "资产处置收益（损失以“-”号填列）", "6115"));
        lines.add(formula(19, "OPERATING_PROFIT", "二、营业利润（亏损以“-”号填列）", "OPERATING_REVENUE-OPERATING_COST-TAXES_AND_SURCHARGES-SELLING_EXPENSES-ADMIN_EXPENSES-R_AND_D_EXPENSES-FINANCE_EXPENSES+OTHER_INCOME+INVESTMENT_INCOME+NET_HEDGE_INCOME+FAIR_VALUE_CHANGE_INCOME-CREDIT_IMPAIRMENT_LOSS-ASSET_IMPAIRMENT_LOSS+ASSET_DISPOSAL_INCOME"));
        lines.add(data(20, "NON_OPERATING_INCOME", "加：营业外收入", "6301"));
        lines.add(data(21, "NON_OPERATING_EXPENSES", "减：营业外支出", "6711"));
        lines.add(formula(22, "PROFIT_TOTAL", "三、利润总额（亏损总额以“-”号填列）", "OPERATING_PROFIT+NON_OPERATING_INCOME-NON_OPERATING_EXPENSES"));
        lines.add(data(23, "INCOME_TAX_EXPENSE", "减：所得税费用", "6801"));
        lines.add(formula(24, "NET_PROFIT", "四、净利润（净亏损以“-”号填列）", "PROFIT_TOTAL-INCOME_TAX_EXPENSE"));
        lines.add(data(25, "CONTINUING_OPERATIONS_NET_PROFIT", "（一）持续经营净利润", "4103"));
        lines.add(data(26, "DISCONTINUED_OPERATIONS_NET_PROFIT", "（二）终止经营净利润", "4103"));
        lines.add(data(27, "OTHER_COMPREHENSIVE_AFTER_TAX", "五、其他综合收益的税后净额", "4003"));
        lines.add(title(28, "NON_RECLASSIFIABLE_OCI", "（一）不能重分类进损益的其他综合收益"));
        lines.add(data(29, "PENSION_REMEASUREMENT", "1.重新计量设定受益计划变动额", "4003"));
        lines.add(data(30, "EQUITY_METHOD_NON_RECLASSIFIABLE_OCI", "2.权益法下不能转损益的其他综合收益", "4003"));
        lines.add(data(31, "EQUITY_INSTRUMENT_FAIR_VALUE_CHANGE", "3.其他权益工具投资公允价值变动", "4003"));
        lines.add(data(32, "OWN_CREDIT_RISK_CHANGE", "4.企业自身信用风险公允价值变动", "4003"));
        lines.add(data(33, "OTHER_NON_RECLASSIFIABLE_OCI", "……", "4003"));
        lines.add(title(34, "RECLASSIFIABLE_OCI", "（二）将重分类进损益的其他综合收益"));
        lines.add(data(35, "EQUITY_METHOD_RECLASSIFIABLE_OCI", "1.权益法下可转损益的其他综合收益", "4003"));
        lines.add(data(36, "OTHER_DEBT_FAIR_VALUE_CHANGE", "2.其他债权投资公允价值变动", "4003"));
        lines.add(data(37, "FINANCIAL_ASSET_RECLASSIFICATION", "3.金融资产重分类计入其他综合收益的金额", "4003"));
        lines.add(data(38, "OTHER_DEBT_IMPAIRMENT", "4.其他债权投资信用减值准备", "4003"));
        lines.add(data(39, "CASH_FLOW_HEDGE_RESERVE", "5.现金流量套期储备", "4003"));
        lines.add(data(40, "FOREIGN_CURRENCY_TRANSLATION", "6.外币财务报表折算差额", "4003"));
        lines.add(data(41, "OTHER_RECLASSIFIABLE_OCI", "……", "4003"));
        lines.add(formula(42, "TOTAL_COMPREHENSIVE_INCOME", "六、综合收益总额", "NET_PROFIT+OTHER_COMPREHENSIVE_AFTER_TAX"));
        lines.add(title(43, "EARNINGS_PER_SHARE", "七、每股收益"));
        lines.add(dataWithRemark(44, "BASIC_EARNINGS_PER_SHARE", "（一）基本每股收益", "按适用准则，以归属于普通股股东的净利润除以发行在外普通股加权平均数计算并填列。"));
        lines.add(dataWithRemark(45, "DILUTED_EARNINGS_PER_SHARE", "（二）稀释每股收益", "按适用准则，在基本每股收益基础上考虑稀释性潜在普通股后计算并填列。"));
        return lines;
    }

    private List<ReportTemplateLineResponse> smallCashFlowLines() {
        List<ReportTemplateLineResponse> lines = new ArrayList<>();
        lines.add(title(1, "CF_OPERATING", "\u4e00\u3001\u7ecf\u8425\u6d3b\u52a8\u4ea7\u751f\u7684\u73b0\u91d1\u6d41\u91cf\uff1a"));
        lines.add(data(2, "cash_received_from_sales", "\u9500\u552e\u5546\u54c1\u3001\u63d0\u4f9b\u52b3\u52a1\u6536\u5230\u7684\u73b0\u91d1"));
        lines.add(data(3, "tax_refunds_received", "\u6536\u5230\u7684\u7a0e\u8d39\u8fd4\u8fd8"));
        lines.add(data(4, "other_cash_received_operating", "\u6536\u5230\u5176\u4ed6\u4e0e\u7ecf\u8425\u6d3b\u52a8\u6709\u5173\u7684\u73b0\u91d1"));
        lines.add(formula(5, "operating_cash_in_total", "\u7ecf\u8425\u6d3b\u52a8\u73b0\u91d1\u6d41\u5165\u5c0f\u8ba1", "cash_received_from_sales+tax_refunds_received+other_cash_received_operating"));
        lines.add(data(6, "cash_paid_for_goods", "\u8d2d\u4e70\u5546\u54c1\u3001\u63a5\u53d7\u52b3\u52a1\u652f\u4ed8\u7684\u73b0\u91d1"));
        lines.add(data(7, "cash_paid_to_employees", "\u652f\u4ed8\u7ed9\u804c\u5de5\u4ee5\u53ca\u4e3a\u804c\u5de5\u652f\u4ed8\u7684\u73b0\u91d1"));
        lines.add(data(8, "taxes_paid", "\u652f\u4ed8\u7684\u5404\u9879\u7a0e\u8d39"));
        lines.add(data(9, "other_cash_paid_operating", "\u652f\u4ed8\u5176\u4ed6\u4e0e\u7ecf\u8425\u6d3b\u52a8\u6709\u5173\u7684\u73b0\u91d1"));
        lines.add(formula(10, "operating_cash_out_total", "\u7ecf\u8425\u6d3b\u52a8\u73b0\u91d1\u6d41\u51fa\u5c0f\u8ba1", "cash_paid_for_goods+cash_paid_to_employees+taxes_paid+other_cash_paid_operating"));
        lines.add(formula(11, "net_cash_from_operating", "\u7ecf\u8425\u6d3b\u52a8\u4ea7\u751f\u7684\u73b0\u91d1\u6d41\u91cf\u51c0\u989d", "operating_cash_in_total-operating_cash_out_total"));
        lines.add(title(12, "CF_INVESTING", "\u4e8c\u3001\u6295\u8d44\u6d3b\u52a8\u4ea7\u751f\u7684\u73b0\u91d1\u6d41\u91cf\uff1a"));
        lines.add(data(13, "cash_received_from_investment", "\u6536\u56de\u6295\u8d44\u6536\u5230\u7684\u73b0\u91d1"));
        lines.add(data(14, "cash_received_from_investment_income", "\u53d6\u5f97\u6295\u8d44\u6536\u76ca\u6536\u5230\u7684\u73b0\u91d1"));
        lines.add(data(15, "cash_received_from_asset_disposal", "\u5904\u7f6e\u56fa\u5b9a\u8d44\u4ea7\u3001\u65e0\u5f62\u8d44\u4ea7\u548c\u5176\u4ed6\u957f\u671f\u8d44\u4ea7\u6536\u56de\u7684\u73b0\u91d1\u51c0\u989d"));
        lines.add(data(16, "cash_received_from_subsidiaries", "处置子公司及其他营业单位收到的现金净额"));
        lines.add(data(17, "other_cash_received_investing", "\u6536\u5230\u5176\u4ed6\u4e0e\u6295\u8d44\u6d3b\u52a8\u6709\u5173\u7684\u73b0\u91d1"));
        lines.add(formula(18, "investing_cash_in_total", "投资活动现金流入小计", "cash_received_from_investment+cash_received_from_investment_income+cash_received_from_asset_disposal+cash_received_from_subsidiaries+other_cash_received_investing"));
        lines.add(data(19, "cash_paid_for_assets", "\u8d2d\u5efa\u56fa\u5b9a\u8d44\u4ea7\u3001\u65e0\u5f62\u8d44\u4ea7\u548c\u5176\u4ed6\u957f\u671f\u8d44\u4ea7\u652f\u4ed8\u7684\u73b0\u91d1"));
        lines.add(data(20, "cash_paid_for_investments", "\u6295\u8d44\u652f\u4ed8\u7684\u73b0\u91d1"));
        lines.add(data(21, "cash_paid_for_subsidiaries", "取得子公司及其他营业单位支付的现金净额"));
        lines.add(data(22, "other_cash_paid_investing", "\u652f\u4ed8\u5176\u4ed6\u4e0e\u6295\u8d44\u6d3b\u52a8\u6709\u5173\u7684\u73b0\u91d1"));
        lines.add(formula(23, "investing_cash_out_total", "投资活动现金流出小计", "cash_paid_for_assets+cash_paid_for_investments+cash_paid_for_subsidiaries+other_cash_paid_investing"));
        lines.add(formula(24, "net_cash_from_investing", "\u6295\u8d44\u6d3b\u52a8\u4ea7\u751f\u7684\u73b0\u91d1\u6d41\u91cf\u51c0\u989d", "investing_cash_in_total-investing_cash_out_total"));
        lines.add(title(25, "CF_FINANCING", "\u4e09\u3001\u7b79\u8d44\u6d3b\u52a8\u4ea7\u751f\u7684\u73b0\u91d1\u6d41\u91cf\uff1a"));
        lines.add(data(26, "cash_received_from_capital", "\u5438\u6536\u6295\u8d44\u6536\u5230\u7684\u73b0\u91d1"));
        lines.add(data(27, "cash_received_from_borrowings", "\u53d6\u5f97\u501f\u6b3e\u6536\u5230\u7684\u73b0\u91d1"));
        lines.add(data(28, "other_cash_received_financing", "\u6536\u5230\u5176\u4ed6\u4e0e\u7b79\u8d44\u6d3b\u52a8\u6709\u5173\u7684\u73b0\u91d1"));
        lines.add(formula(29, "financing_cash_in_total", "筹资活动现金流入小计", "cash_received_from_capital+cash_received_from_borrowings+other_cash_received_financing"));
        lines.add(data(30, "cash_paid_for_debt", "\u507f\u8fd8\u503a\u52a1\u652f\u4ed8\u7684\u73b0\u91d1"));
        lines.add(data(31, "cash_paid_for_distribution", "\u5206\u914d\u80a1\u5229\u3001\u5229\u6da6\u6216\u507f\u4ed8\u5229\u606f\u652f\u4ed8\u7684\u73b0\u91d1"));
        lines.add(data(32, "other_cash_paid_financing", "\u652f\u4ed8\u5176\u4ed6\u4e0e\u7b79\u8d44\u6d3b\u52a8\u6709\u5173\u7684\u73b0\u91d1"));
        lines.add(formula(33, "financing_cash_out_total", "筹资活动现金流出小计", "cash_paid_for_debt+cash_paid_for_distribution+other_cash_paid_financing"));
        lines.add(formula(34, "net_cash_from_financing", "\u7b79\u8d44\u6d3b\u52a8\u4ea7\u751f\u7684\u73b0\u91d1\u6d41\u91cf\u51c0\u989d", "financing_cash_in_total-financing_cash_out_total"));
        lines.add(data(35, "exchange_rate_effect", "\u56db\u3001\u6c47\u7387\u53d8\u52a8\u5bf9\u73b0\u91d1\u53ca\u73b0\u91d1\u7b49\u4ef7\u7269\u7684\u5f71\u54cd"));
        lines.add(formula(36, "net_cash_flow", "五、现金及现金等价物净增加额", "net_cash_from_operating+net_cash_from_investing+net_cash_from_financing+exchange_rate_effect"));
        lines.add(data(37, "cash_beginning", "加：期初现金及现金等价物余额", "1001", "1002", "1012"));
        lines.add(formula(38, "cash_ending", "六、期末现金及现金等价物余额", "cash_beginning+net_cash_flow"));
        renumber(lines);
        return lines;
    }

    private List<ReportTemplateLineResponse> generalCashFlowLines() {
        return new ArrayList<>(smallCashFlowLines());
    }

    private void replaceFormula(List<ReportTemplateLineResponse> lines, String itemKey, String formula) {
        for (int index = 0; index < lines.size(); index++) {
            ReportTemplateLineResponse line = lines.get(index);
            if (itemKey.equals(line.itemKey())) {
                lines.set(index, new ReportTemplateLineResponse(
                    line.lineNo(), line.itemKey(), line.itemCode(), line.itemName(), "\u5408\u8ba1\u884c",
                    line.displayType(), line.displayFormat(), line.indentLevel(), true, line.visible(), line.remark(),
                    List.of(), List.of(), formula
                ));
                return;
            }
        }
    }

    private ReportTemplateLineResponse title(int lineNo, String key, String name) {
        return line(lineNo, key, name, "\u6807\u9898\u884c", "", List.of());
    }

    private ReportTemplateLineResponse data(int lineNo, String key, String name, String... subjects) {
        return line(lineNo, key, name, "\u6570\u636e\u884c", "", List.of(subjects));
    }

    private ReportTemplateLineResponse dataWithRemark(int lineNo, String key, String name, String remark) {
        ReportTemplateLineResponse value = data(lineNo, key, name);
        return new ReportTemplateLineResponse(
            value.lineNo(), value.itemKey(), value.itemCode(), value.itemName(), value.itemType(), value.displayType(),
            value.displayFormat(), value.indentLevel(), value.bold(), value.visible(), remark,
            value.sourceSubjects(), value.sourceSubjectMappings(), value.formula()
        );
    }

    private ReportTemplateLineResponse mappedData(
        int lineNo,
        String key,
        String name,
        ReportTemplateSubjectMappingResponse... mappings
    ) {
        List<ReportTemplateSubjectMappingResponse> values = List.of(mappings);
        return new ReportTemplateLineResponse(
            lineNo, key, key, name, "数据行", "项目", "#,##0.00", 0, false, true, "",
            values.stream().map(ReportTemplateSubjectMappingResponse::subjectCode).toList(), values, ""
        );
    }

    private ReportTemplateSubjectMappingResponse mapping(
        String subjectCode,
        String direction,
        String balanceBasis,
        String remark
    ) {
        return new ReportTemplateSubjectMappingResponse(subjectCode, direction, balanceBasis, true, remark);
    }

    private List<ReportTemplateLineResponse> ensureExplicitMappings(
        List<ReportTemplateLineResponse> lines,
        String reportType
    ) {
        List<ReportTemplateLineResponse> normalized = new ArrayList<>();
        for (ReportTemplateLineResponse line : lines) {
            if (line.sourceSubjectMappings() != null && !line.sourceSubjectMappings().isEmpty()) {
                normalized.add(line);
                continue;
            }
            List<String> subjects = line.sourceSubjects() == null ? List.of() : line.sourceSubjects();
            List<ReportTemplateSubjectMappingResponse> mappings = new ArrayList<>();
            for (String code : subjects) {
                if (PROFIT_STATEMENT.equals(reportType)) {
                    boolean income = isProfitIncomeSubject(code);
                    mappings.add(mapping(code, "加项", income ? "贷方发生额" : "借方发生额",
                        income ? "贷方发生额" : "借方发生额"));
                    mappings.add(mapping(code, "抵减", income ? "借方发生额" : "贷方发生额",
                        income ? "抵减借方发生额" : "抵减贷方发生额"));
                } else {
                    mappings.add(mapping(code, "加项", "余额", "按标准科目余额取数"));
                }
            }
            normalized.add(new ReportTemplateLineResponse(
                line.lineNo(), line.itemKey(), line.itemCode(), line.itemName(), line.itemType(), line.displayType(),
                line.displayFormat(), line.indentLevel(), line.bold(), line.visible(), line.remark(), line.sourceSubjects(),
                mappings, line.formula()
            ));
        }
        return normalized;
    }

    private boolean isProfitIncomeSubject(String subjectCode) {
        return List.of(
            "5001", "5051", "5111", "5301",
            "6001", "6051", "6101", "6111", "6115", "6117", "6301"
        ).contains(subjectCode);
    }

    private List<ReportTemplateLineResponse> describeCashFlowAcquisition(List<ReportTemplateLineResponse> lines) {
        return lines.stream().map(line -> {
            boolean leaf = "数据行".equals(line.itemType())
                && (line.sourceSubjects() == null || line.sourceSubjects().isEmpty())
                && (line.formula() == null || line.formula().isBlank());
            if (!leaf) return line;
            return new ReportTemplateLineResponse(
                line.lineNo(), line.itemKey(), line.itemCode(), line.itemName(), line.itemType(), line.displayType(),
                line.displayFormat(), line.indentLevel(), line.bold(), line.visible(),
                "凭证现金流项目自动汇总；未关联项可持久化人工补录并记录审计", line.sourceSubjects(),
                line.sourceSubjectMappings(), line.formula()
            );
        }).toList();
    }

    private ReportTemplateLineResponse formula(int lineNo, String key, String name, String formula) {
        return line(lineNo, key, name, "\u5408\u8ba1\u884c", formula, List.of());
    }

    private ReportTemplateLineResponse blank(int lineNo, String key) {
        return line(lineNo, key, "", "\u7a7a\u767d\u884c", "", List.of());
    }

    private ReportTemplateLineResponse line(int lineNo, String key, String name, String itemType, String formula, List<String> subjects) {
        return new ReportTemplateLineResponse(
            lineNo,
            key,
            key,
            name,
            itemType,
            "\u9879\u76ee",
            "#,##0.00",
            0,
            itemType.equals("\u6807\u9898\u884c") || itemType.equals("\u5408\u8ba1\u884c"),
            true,
            "",
            subjects,
            List.of(),
            formula
        );
    }

    private void renumber(List<ReportTemplateLineResponse> lines) {
        for (int i = 0; i < lines.size(); i++) {
            ReportTemplateLineResponse line = lines.get(i);
            lines.set(i, new ReportTemplateLineResponse(
                i + 1,
                line.itemKey(),
                line.itemCode(),
                line.itemName(),
                line.itemType(),
                line.displayType(),
                line.displayFormat(),
                line.indentLevel(),
                line.bold(),
                line.visible(),
                line.remark(),
                line.sourceSubjects(),
                line.sourceSubjectMappings(),
                line.formula()
            ));
        }
    }

    private List<ReportTemplateLineResponse> copyLines(List<ReportTemplateLineResponse> lines) {
        return lines.stream()
            .map(line -> new ReportTemplateLineResponse(
                line.lineNo(),
                line.itemKey(),
                line.itemCode(),
                line.itemName(),
                line.itemType(),
                line.displayType(),
                line.displayFormat(),
                line.indentLevel(),
                line.bold(),
                line.visible(),
                line.remark() == null ? "" : line.remark(),
                List.copyOf(line.sourceSubjects() == null ? List.of() : line.sourceSubjects()),
                List.copyOf(line.sourceSubjectMappings() == null ? List.of() : line.sourceSubjectMappings()),
                line.formula() == null ? "" : line.formula()
            ))
            .toList();
    }

    /**
     * 内存实现也必须遵守企业创建事务的回滚边界。JDBC 子类会以数据库查询为权威，
     * 这里按企业记录事务前镜像，避免回滚清空并发事务写入的其它企业数据。
     */
    private void rememberTenantState(String tenantCode) {
        RollbackContext context = rollbackContext();
        if (context != null && !context.tenants.containsKey(tenantCode)) {
            context.tenants.put(tenantCode, snapshotTenant(tenantCode));
        }
    }

    private void rememberSystemPreset(String templateCode) {
        RollbackContext context = rollbackContext();
        if (context != null) context.systemPresets.putIfAbsent(templateCode, Optional.ofNullable(systemPresets.get(templateCode)));
    }

    private void rememberSystemLines(String templateCode) {
        RollbackContext context = rollbackContext();
        if (context != null) context.systemLines.putIfAbsent(templateCode,
            Optional.ofNullable(systemLines.get(templateCode)).map(this::copyLines));
    }

    private void rememberSystemColumns(String templateCode) {
        RollbackContext context = rollbackContext();
        if (context != null) context.systemColumns.putIfAbsent(templateCode,
            Optional.ofNullable(systemVisibleColumns.get(templateCode)).map(List::copyOf));
    }

    private void rememberSystemVersions(String templateCode) {
        RollbackContext context = rollbackContext();
        if (context != null) context.systemVersions.putIfAbsent(templateCode,
            Optional.ofNullable(systemVersions.get(templateCode)).map(this::copyVersionList));
    }

    private RollbackContext rollbackContext() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()) {
            return null;
        }
        Object existing = TransactionSynchronizationManager.getResource(this);
        if (existing instanceof RollbackContext context) return context;
        RollbackContext context = new RollbackContext();
        TransactionSynchronizationManager.bindResource(this, context);
        TransactionSynchronizationManager.registerSynchronization(new RollbackSynchronization(this, context));
        return context;
    }

    private TenantSnapshot snapshotTenant(String tenantCode) {
        Map<String, ReportTemplateResponse> templates = enterpriseTemplates.get(tenantCode);
        Map<String, List<ReportTemplateLineResponse>> lines = enterpriseLines.get(tenantCode);
        Map<String, List<String>> columns = enterpriseVisibleColumns.get(tenantCode);
        Map<String, List<ReportTemplateVersionSnapshot>> versions = enterpriseVersions.get(tenantCode);
        Map<String, ReportGenerationRuleResponse> rules = generationRules.get(tenantCode);
        return new TenantSnapshot(
            templates == null ? null : new LinkedHashMap<>(templates),
            lines == null ? null : copyLinesByTemplate(lines),
            columns == null ? null : copyColumns(columns),
            versions == null ? null : copyVersionsByTemplate(versions),
            rules == null ? null : new LinkedHashMap<>(rules)
        );
    }

    private void restore(RollbackContext context) {
        context.systemPresets.forEach((code, original) -> restoreOptional(systemPresets, code, original));
        context.systemLines.forEach((code, original) -> restoreOptional(systemLines, code, original.map(this::copyLines)));
        context.systemColumns.forEach((code, original) -> restoreOptional(systemVisibleColumns, code, original.map(List::copyOf)));
        context.systemVersions.forEach((code, original) -> restoreOptional(systemVersions, code, original.map(this::copyVersionList)));
        context.tenants.forEach(this::restoreTenant);
    }

    private void restoreTenant(String tenantCode, TenantSnapshot snapshot) {
        restoreNested(enterpriseTemplates, tenantCode, snapshot.templates(), templates -> new LinkedHashMap<>(templates));
        restoreNested(enterpriseLines, tenantCode, snapshot.lines(), this::copyLinesByTemplate);
        restoreNested(enterpriseVisibleColumns, tenantCode, snapshot.columns(), this::copyColumns);
        restoreNested(enterpriseVersions, tenantCode, snapshot.versions(), this::copyVersionsByTemplate);
        restoreNested(generationRules, tenantCode, snapshot.rules(), rules -> new LinkedHashMap<>(rules));
    }

    private <T> void restoreOptional(Map<String, T> target, String key, Optional<T> original) {
        original.ifPresentOrElse(value -> target.put(key, value), () -> target.remove(key));
    }

    private <T> void restoreNested(
        Map<String, Map<String, T>> target,
        String tenantCode,
        Map<String, T> original,
        java.util.function.Function<Map<String, T>, Map<String, T>> copier
    ) {
        if (original == null) {
            target.remove(tenantCode);
        } else {
            target.put(tenantCode, copier.apply(original));
        }
    }

    private Map<String, List<ReportTemplateLineResponse>> copyLinesByTemplate(
        Map<String, List<ReportTemplateLineResponse>> source
    ) {
        Map<String, List<ReportTemplateLineResponse>> copy = new LinkedHashMap<>();
        source.forEach((template, lines) -> copy.put(template, copyLines(lines)));
        return copy;
    }

    private Map<String, List<String>> copyColumns(Map<String, List<String>> source) {
        Map<String, List<String>> copy = new LinkedHashMap<>();
        source.forEach((template, columns) -> copy.put(template, List.copyOf(columns)));
        return copy;
    }

    private Map<String, List<ReportTemplateVersionSnapshot>> copyVersionsByTemplate(
        Map<String, List<ReportTemplateVersionSnapshot>> source
    ) {
        Map<String, List<ReportTemplateVersionSnapshot>> copy = new LinkedHashMap<>();
        source.forEach((template, versions) -> copy.put(template, copyVersionList(versions)));
        return copy;
    }

    private List<ReportTemplateVersionSnapshot> copyVersionList(List<ReportTemplateVersionSnapshot> versions) {
        return new ArrayList<>(versions.stream()
            .map(version -> new ReportTemplateVersionSnapshot(
                version.versionCode(), version.publishedAt(), copyLines(version.lines()),
                version.reason(), version.operator(), version.changeSummary()
            ))
            .toList());
    }

    private static final class RollbackContext {
        private final Map<String, Optional<ReportTemplateResponse>> systemPresets = new LinkedHashMap<>();
        private final Map<String, Optional<List<ReportTemplateLineResponse>>> systemLines = new LinkedHashMap<>();
        private final Map<String, Optional<List<String>>> systemColumns = new LinkedHashMap<>();
        private final Map<String, Optional<List<ReportTemplateVersionSnapshot>>> systemVersions = new LinkedHashMap<>();
        private final Map<String, TenantSnapshot> tenants = new LinkedHashMap<>();
    }

    private static final class RollbackSynchronization implements TransactionSynchronization {
        private final InMemoryReportTemplateRepository owner;
        private final RollbackContext context;

        private RollbackSynchronization(InMemoryReportTemplateRepository owner, RollbackContext context) {
            this.owner = owner;
            this.context = context;
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE;
        }

        @Override
        public void afterCompletion(int status) {
            Object resource = TransactionSynchronizationManager.unbindResourceIfPossible(owner);
            if (!(resource instanceof RollbackContext rollbackContext)) return;
            if (status == STATUS_ROLLED_BACK || status == STATUS_UNKNOWN) {
                synchronized (owner) {
                    owner.restore(rollbackContext);
                }
            }
        }
    }

    private record TenantSnapshot(
        Map<String, ReportTemplateResponse> templates,
        Map<String, List<ReportTemplateLineResponse>> lines,
        Map<String, List<String>> columns,
        Map<String, List<ReportTemplateVersionSnapshot>> versions,
        Map<String, ReportGenerationRuleResponse> rules
    ) {}

    private String ruleKey(String templateCode, String periodType) {
        return templateCode + "::" + periodType;
    }

    private int periodOrder(String periodType) {
        return switch (periodType) {
            case "MONTH" -> 1;
            case "QUARTER" -> 2;
            case "HALF_YEAR" -> 3;
            case "YEAR" -> 4;
            default -> 99;
        };
    }
}
