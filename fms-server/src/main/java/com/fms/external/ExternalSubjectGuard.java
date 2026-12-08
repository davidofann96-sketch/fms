package com.fms.external;

import com.fms.common.exception.BusinessException;
import com.fms.subject.AccountingSubjectResponse;
import com.fms.subject.AccountingSubjectService;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 外部映射及单据推送共用的科目引用保护。
 */
@Component
public class ExternalSubjectGuard {
    private final AccountingSubjectService subjectService;

    public ExternalSubjectGuard(AccountingSubjectService subjectService) {
        this.subjectService = subjectService;
    }

    public AccountingSubjectResponse validate(String tenantCode, int year, String subjectCode) {
        return validate(tenantCode, year, subjectCode, null);
    }

    public AccountingSubjectResponse validate(String tenantCode, int year, String subjectCode, String expectedVersionCode) {
        String normalizedCode = subjectCode == null ? "" : subjectCode.trim();
        if (normalizedCode.isEmpty()) {
            throw unavailable("科目不能为空");
        }
        String currentVersion = subjectService.tree(tenantCode, year).versionCode();
        if (expectedVersionCode != null && !expectedVersionCode.isBlank() && !currentVersion.equals(expectedVersionCode)) {
            throw unavailable("科目" + normalizedCode + "不在当前科目版本中");
        }
        AccountingSubjectResponse subject;
        try {
            subject = subjectService.find(tenantCode, year, normalizedCode);
        } catch (BusinessException exception) {
            throw unavailable("科目" + normalizedCode + "不存在");
        }
        if (!currentVersion.equals(subject.versionCode())) {
            throw unavailable("科目" + normalizedCode + "不在当前科目版本中");
        }
        if (!subject.enabled()) {
            throw unavailable("科目" + normalizedCode + "已停用");
        }
        if (!subject.leaf()) {
            throw unavailable("科目" + normalizedCode + "不是末级科目");
        }
        return subject;
    }

    public AccountingSubjectResponse validate(AccountingBusinessReadScope scope, String subjectCode,
        String expectedVersionCode) {
        if (scope == null) throw new IllegalArgumentException("外部科目校验缺少当前凭证业务读取范围");
        String normalizedCode = subjectCode == null ? "" : subjectCode.trim();
        if (normalizedCode.isEmpty()) throw unavailable("科目不能为空");
        String currentVersion = scope.getVersionCode();
        if (expectedVersionCode != null && !expectedVersionCode.isBlank()
            && !currentVersion.equals(expectedVersionCode)) {
            throw unavailable("科目" + normalizedCode + "不在当前科目版本中");
        }
        AccountingSubjectResponse subject;
        try {
            subject = subjectService.findBusinessSubject(scope, normalizedCode);
        } catch (BusinessException exception) {
            throw unavailable("科目" + normalizedCode + "不存在");
        }
        if (!currentVersion.equals(subject.versionCode())) {
            throw unavailable("科目" + normalizedCode + "不在当前科目版本中");
        }
        if (!subject.enabled()) throw unavailable("科目" + normalizedCode + "已停用");
        if (!subject.leaf()) throw unavailable("科目" + normalizedCode + "不是末级科目");
        return subject;
    }

    private BusinessException unavailable(String message) {
        return new BusinessException(4810, message, HttpStatus.BAD_REQUEST);
    }
}
