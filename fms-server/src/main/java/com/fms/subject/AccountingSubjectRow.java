package com.fms.subject;

import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;
import com.fms.tenant.TenantLifecycleFenceException;

/** 企业科目目标表行；企业归属由路由确定。 */
@Getter
@Setter
public class AccountingSubjectRow {
    private Long subjectId;
    private Long stableSubjectId;
    private Long inheritedFromSubjectId;
    private Long inheritedFromRevision;
    private Long contentRevision;
    private int year;
    private String versionCode;
    private String subjectCode;
    private String parentCode;
    private String subjectName;
    private String category;
    private String direction;
    private int level;
    private Integer enabled;
    private String source;
    private Integer leaf;
    private String remark;
    private String usedByJson;
    private String sourceTemplateCode;
    private String sourceTemplateVersion;
    private LocalDateTime generatedAtUtc;
    private Long generatedByUserId;

    static boolean decodeBooleanFlag(String field, Integer value) {
        if (Integer.valueOf(0).equals(value)) return false;
        if (Integer.valueOf(1).equals(value)) return true;
        throw new TenantLifecycleFenceException(field + "标志原始整数无效");
    }
}
