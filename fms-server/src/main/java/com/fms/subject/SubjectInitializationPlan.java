package com.fms.subject;

/** 企业创建或补初始化受理时冻结的已发布系统科目年度、版本及实际复制内容摘要。 */
public record SubjectInitializationPlan(int year, String versionCode, String sourceRevision) {
    public SubjectInitializationPlan {
        if (year < 1 || year > 9999 || versionCode == null || versionCode.length() > 64
            || !versionCode.equals(AccountingSubjectService.validateSystemPresetVersionCode(versionCode))
            || sourceRevision == null || !sourceRevision.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("冻结科目预置来源无效");
        }
    }
}
