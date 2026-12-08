package com.fms.subject;

import com.fms.common.exception.BusinessException;
import org.springframework.http.HttpStatus;

/** 04统一缺年版原因。下游保持原年度，交有权成员维护科目启用版本后重试。 */
public final class SubjectYearVersionMissingException extends BusinessException {
    public static final String REASON = "SUBJECT_YEAR_VERSION_MISSING";
    private final int year;

    public SubjectYearVersionMissingException(int year) {
        super(2026, "目标年度尚未启用科目版本，请由有权成员维护后重试", HttpStatus.CONFLICT);
        this.year = year;
    }

    public int year() {
        return year;
    }
}
