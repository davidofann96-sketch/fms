package com.fms.report;

public record ReportTemplateSubjectMappingResponse(
    String subjectCode,
    String direction,
    String balanceBasis,
    Boolean display,
    String remark
) {
    public ReportTemplateSubjectMappingResponse(String subjectCode, String direction) {
        this(subjectCode, direction, "\u4f59\u989d", true, "");
    }
}
