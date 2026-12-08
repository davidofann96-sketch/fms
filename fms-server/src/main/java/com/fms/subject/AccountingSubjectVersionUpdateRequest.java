package com.fms.subject;

import jakarta.validation.constraints.NotNull;

public record AccountingSubjectVersionUpdateRequest(
    String effectiveYears,
    @NotNull Boolean autoReuse
) {
}
