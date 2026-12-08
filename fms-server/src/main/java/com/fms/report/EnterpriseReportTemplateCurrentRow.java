package com.fms.report;

/** 企业当前模板父行；保留数据库空值、原始 JSON 文本及 unsigned 行数。 */
record EnterpriseReportTemplateCurrentRow(
    String templateCode, String templateName, String accountingStandard, String reportType,
    String source, String sourceTemplateCode, Integer enabled, Long lineCount,
    String publishStatus, String subjectVersionCode, String currentVersion,
    String visibleColumnsJson, String originalUpdatedAtIso
) {}
