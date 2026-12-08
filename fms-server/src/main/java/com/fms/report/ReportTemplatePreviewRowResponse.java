package com.fms.report;

import java.util.List;

public record ReportTemplatePreviewRowResponse(
    int lineNo,
    String itemKey,
    String itemCode,
    String itemName,
    String itemType,
    String displayType,
    String displayFormat,
    int indentLevel,
    boolean bold,
    boolean visible,
    String remark,
    List<String> sourceSubjects,
    List<ReportTemplateSubjectMappingResponse> sourceSubjectMappings,
    String formula,
    String amount
) {
}
