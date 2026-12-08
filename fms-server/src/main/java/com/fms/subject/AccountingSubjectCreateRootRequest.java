package com.fms.subject;

import jakarta.validation.constraints.NotBlank;

public record AccountingSubjectCreateRootRequest(
    @NotBlank String subjectName,
    @NotBlank String category,
    @NotBlank String direction,
    String remark,
    Boolean enabled
) {
    public AccountingSubjectCreateRootRequest(String subjectName, String category, String direction, String remark) {
        this(subjectName, category, direction, remark, null);
    }
}
