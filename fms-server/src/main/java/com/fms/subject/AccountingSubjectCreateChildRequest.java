package com.fms.subject;

import jakarta.validation.constraints.NotBlank;

public record AccountingSubjectCreateChildRequest(
    @NotBlank String subjectName,
    String remark,
    Boolean enabled
) {
    public AccountingSubjectCreateChildRequest(String subjectName) {
        this(subjectName, null, null);
    }
}
