package com.fms.period;

import com.fms.common.exception.BusinessException;
import com.fms.subject.AccountingSubjectMapper;
import com.fms.subject.AccountingSubjectMapper.CarryForwardAdoptionSubject;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;
import java.util.List;
import org.springframework.http.HttpStatus;

/**
 * 08 已发布模板的企业科目绑定。07 分组、分录和真实展示模板版本须由其正式定义提供。
 */
record CarryForwardAdoptionDefinition(int year, String subjectVersionCode, CarryForwardPresetService.Definition preset,
    SubjectIdentity target, SubjectIdentity source) {

    record SubjectIdentity(long subjectId, long stableSubjectId, String subjectCode) { }

    static CarryForwardAdoptionDefinition verify(PeriodBusinessScope scope, AccountingSubjectMapper subjects,
        int targetYear, CarryForwardPresetService.Definition preset) {
        if (targetYear < 1 || targetYear > 9999 || preset == null) {
            throw new IllegalArgumentException("结转模板与采用年度无效");
        }
        // 损益类按实际期间的来源范围求值。利润分配则引用同年度的确切来源科目。
        String sourceCode = "profit".equals(preset.ruleType()) ? preset.sourceAccount() : null;
        var facts = subjects.findCarryForwardAdoptionSubjects(scope, targetYear, preset.targetAccount(), sourceCode);
        int expectedSubjects = sourceCode == null ? 1 : 2;
        if (facts.isEmpty() || facts.size() > expectedSubjects) {
            throw conflict("目标年度未能确认唯一启用的科目版本");
        }
        String versionCode = facts.getFirst().versionCode();
        if (versionCode == null || versionCode.isBlank()
            || facts.stream().anyMatch(fact -> !versionCode.equals(fact.versionCode()))) {
            throw conflict("目标年度未能确认唯一启用的科目版本");
        }
        SubjectIdentity target = requireSubject(facts, preset.targetAccount(), "目标");
        SubjectIdentity source = sourceCode == null ? null : requireSubject(facts, sourceCode, "来源");
        return new CarryForwardAdoptionDefinition(targetYear, versionCode, preset, target, source);
    }

    private static SubjectIdentity requireSubject(List<CarryForwardAdoptionSubject> facts, String code, String role) {
        var matches = facts.stream().filter(fact -> code.equals(fact.subjectCode())).toList();
        if (matches.size() != 1) throw conflict("结转模板" + role + "科目在目标年度缺失或不唯一");
        var subject = matches.getFirst();
        // 停用的下级仍参与科目结构。不能只靠末级标记将父级用于新规则。
        if (!Integer.valueOf(1).equals(subject.enabled()) || !Integer.valueOf(1).equals(subject.leaf())
            || subject.hasChildren() != 0) {
            throw conflict("结转模板" + role + "科目须为启用的末级科目");
        }
        if (subject.subjectId() == null || subject.subjectId() <= 0
            || subject.stableSubjectId() == null || subject.stableSubjectId() <= 0) {
            throw conflict("结转模板" + role + "科目缺少可核对的稳定身份");
        }
        return new SubjectIdentity(subject.subjectId(), subject.stableSubjectId(), subject.subjectCode());
    }

    private static BusinessException conflict(String message) {
        return new BusinessException(HttpStatus.CONFLICT.value(), message, HttpStatus.CONFLICT);
    }
}
