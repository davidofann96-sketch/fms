package com.fms.report;

import java.util.List;
import java.util.Optional;

public interface ReportTemplateRepository {
    List<ReportTemplateResponse> systemPresets();

    List<ReportTemplateResponse> enterpriseTemplates(String tenantCode);

    Optional<ReportTemplateResponse> findSystemPreset(String templateCode);

    Optional<ReportTemplateResponse> findEnterpriseTemplate(String tenantCode, String templateCode);

    ReportTemplateResponse saveSystemPreset(ReportTemplateResponse template);

    ReportTemplateResponse saveEnterpriseTemplate(String tenantCode, ReportTemplateResponse template);

    void deleteEnterpriseTemplate(String tenantCode, String templateCode);

    List<ReportTemplateLineResponse> templateLines(String tenantCode, String templateCode);

    void saveSystemTemplateLines(String templateCode, List<ReportTemplateLineResponse> lines);

    void saveTemplateLines(String tenantCode, String templateCode, List<ReportTemplateLineResponse> lines);

    List<String> templateVisibleColumns(String tenantCode, String templateCode);

    void saveTemplateVisibleColumns(String tenantCode, String templateCode, List<String> visibleColumns);

    List<ReportTemplateVersionSnapshot> templateVersions(String tenantCode, String templateCode);

    void saveTemplateVersion(String tenantCode, String templateCode, ReportTemplateVersionSnapshot version);

    List<ReportGenerationRuleResponse> generationRules(String tenantCode);

    Optional<ReportGenerationRuleResponse> findGenerationRule(String tenantCode, String templateCode, String periodType);

    ReportGenerationRuleResponse saveGenerationRule(String tenantCode, ReportGenerationRuleResponse rule);

    void deleteLegacyGenerationRules(String tenantCode, String templateCode);

    void deleteGenerationRules(String tenantCode, String templateCode);
}
