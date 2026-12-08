package com.fms.subject;

import com.fms.common.exception.BusinessException;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;

public record AccountingSubjectVersionCreateRequest(
    @NotBlank String versionCode,
    @NotNull Boolean autoReuse,
    @Pattern(regexp = "[0-9a-f]{64}") String expectedSourceRevision
) {
    public AccountingSubjectVersionCreateRequest(String versionCode, Boolean autoReuse) {
        this(versionCode, autoReuse, null);
    }

    String requireSourceRevision() {
        if (expectedSourceRevision == null || !expectedSourceRevision.matches("[0-9a-f]{64}")) {
            throw new BusinessException(400101, "请先读取来源科目版本修订", HttpStatus.BAD_REQUEST);
        }
        return expectedSourceRevision;
    }
}
