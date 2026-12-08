package com.fms.report;

/** 企业当前项目行；可空整数标志及 JSON 文本均按存储事实保留。 */
record EnterpriseReportTemplateLineRow(
    String templateCode, String itemKey, Integer lineNo, String itemCode, String itemName,
    String itemType, String displayType, String displayFormat, Integer indentLevel,
    Integer bold, Integer visible, String remark, String sourceSubjectsJson,
    String sourceSubjectMappingsJson, String formula
) {}
