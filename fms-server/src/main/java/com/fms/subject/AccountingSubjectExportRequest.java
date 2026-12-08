package com.fms.subject;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import java.util.List;

public record AccountingSubjectExportRequest(
    @NotBlank(message = "企业编码不能为空")
    String tenantCode,
    @Positive(message = "年度必须大于 0")
    int year,
    String versionCode,
    @NotBlank(message = "导出格式不能为空")
    String format,
    List<String> subjectCodes,
    String keyword,
    String category,
    String level,
    String status,
    String source,
    String leaf,
    String auxiliaryRule,
    boolean showParents
) {
    public AccountingSubjectExportRequest(String tenantCode, int year, String versionCode, String format,
        List<String> subjectCodes, String keyword, String category, String level, String status, String source,
        String leaf, String auxiliaryRule) {
        this(tenantCode, year, versionCode, format, subjectCodes, keyword, category, level, status, source, leaf, auxiliaryRule, false);
    }
}
