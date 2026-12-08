package com.fms.report;

/** 公共当前项目的存储事实；可空整数标志和数据库 JSON 文本原样保留。 */
record SystemReportTemplateLineRow(
    String templateCode, String itemKey, Integer lineNo, String itemCode, String itemName,
    String itemType, String displayType, String displayFormat, Integer indentLevel,
    Integer bold, Integer visible, String remark, String sourceSubjectsJson,
    String sourceSubjectMappingsJson, String formula
) {}
