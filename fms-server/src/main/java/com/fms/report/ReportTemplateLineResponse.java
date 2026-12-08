package com.fms.report;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

public record ReportTemplateLineResponse(
    int lineNo,
    String itemKey,
    String itemCode,
    String itemName,
    String itemType,
    String displayType,
    String displayFormat,
    int indentLevel,
    Boolean bold,
    Boolean visible,
    String remark,
    List<String> sourceSubjects,
    List<ReportTemplateSubjectMappingResponse> sourceSubjectMappings,
    String formula,
    @JsonInclude(JsonInclude.Include.NON_NULL) ReportTemplateLineDefinition definition
) {
    public ReportTemplateLineResponse(int lineNo, String itemKey, String itemCode, String itemName,
        String itemType, String displayType, String displayFormat, int indentLevel, Boolean bold, Boolean visible,
        String remark, List<String> sourceSubjects, List<ReportTemplateSubjectMappingResponse> sourceSubjectMappings,
        String formula) {
        this(lineNo, itemKey, itemCode, itemName, itemType, displayType, displayFormat, indentLevel, bold, visible,
            remark, sourceSubjects, sourceSubjectMappings, formula, null);
    }

    public ReportTemplateLineResponse(
        int lineNo,
        String itemKey,
        String itemName,
        String displayType,
        List<String> sourceSubjects,
        String formula
    ) {
        this(
            lineNo,
            itemKey,
            itemKey,
            itemName,
            displayType,
            displayType,
            "#,##0.00",
            0,
            false,
            true,
            "",
            sourceSubjects,
            List.of(),
            formula
        );
    }
}
