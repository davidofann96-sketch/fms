package com.fms.subject;

import java.time.LocalDateTime;

/** 年度启用关系原始读取行；停用关系的生成列activeYear保持NULL。 */
public record AccountingSubjectYearVersionRow(
    int year,
    String versionCode,
    String status,
    String effectiveYears,
    String originalYearCreatedAtIso,
    Integer activeYear,
    LocalDateTime createTime,
    LocalDateTime updateTime
) {
}
