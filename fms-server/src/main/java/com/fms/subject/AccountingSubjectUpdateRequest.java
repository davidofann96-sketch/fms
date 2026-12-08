package com.fms.subject;

import jakarta.validation.constraints.NotBlank;

public record AccountingSubjectUpdateRequest(
    @NotBlank String subjectName,
    String remark,
    String changeReason,
    @jakarta.validation.constraints.Pattern(regexp = "[1-9][0-9]{0,18}") String expectedContentRevision,
    @jakarta.validation.constraints.Pattern(regexp = "[1-9][0-9]{0,18}") String expectedSubjectId
) {
    public AccountingSubjectUpdateRequest(String subjectName, String remark, String changeReason) {
        this(subjectName, remark, changeReason, null, null);
    }

    @com.fasterxml.jackson.annotation.JsonAnySetter
    public void rejectUnknownField(String name, com.fasterxml.jackson.databind.JsonNode ignored) {
        throw new IllegalArgumentException("科目编辑请求包含不可修改的字段");
    }
}
