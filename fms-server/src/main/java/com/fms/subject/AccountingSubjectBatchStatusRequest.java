package com.fms.subject;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Positive;
import java.util.List;

public record AccountingSubjectBatchStatusRequest(
    @NotBlank(message = "企业编码不能为空")
    String tenantCode,
    @Positive(message = "年度必须大于 0")
    int year,
    String versionCode,
    @NotEmpty(message = "请选择科目")
    List<@NotBlank(message = "科目编码不能为空") String> subjectCodes,
    @jakarta.validation.constraints.NotNull Boolean enabled,
    boolean confirmedImpact,
    String changeReason
) {
    public AccountingSubjectBatchStatusRequest(String tenantCode, int year, String versionCode,
        List<String> subjectCodes, boolean enabled, boolean confirmedImpact) {
        this(tenantCode, year, versionCode, subjectCodes, enabled, confirmedImpact, null);
    }
}
