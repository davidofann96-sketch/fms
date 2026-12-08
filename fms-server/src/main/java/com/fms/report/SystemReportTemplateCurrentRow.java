package com.fms.report;

/** 公共当前父行的存储事实；不补默认值，不将物理更新时间当成业务时间。 */
record SystemReportTemplateCurrentRow(
    String templateCode, String templateName, String accountingStandard, String reportType,
    String source, String sourceTemplateCode, Integer enabled, Long lineCount,
    String publishStatus, String subjectVersionCode, String currentVersion,
    String visibleColumnsJson, String originalUpdatedAtIso
) {}
