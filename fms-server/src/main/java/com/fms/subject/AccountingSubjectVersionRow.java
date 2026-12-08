package com.fms.subject;

import java.time.LocalDateTime;

/** 逻辑版本原始读取行；业务ISO时刻保留原文，物理时间不替代业务创建时间。 */
record AccountingSubjectVersionRow(
    String versionCode,
    int originYear,
    Integer autoReuse,
    String originalCreatedAtIso,
    LocalDateTime createTime,
    LocalDateTime updateTime
) {
}
