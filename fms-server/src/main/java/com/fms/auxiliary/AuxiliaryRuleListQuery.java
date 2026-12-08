package com.fms.auxiliary;

import java.util.Set;

record AuxiliaryRuleListQuery(
    String year, String versionCode, String subjectScope, String dimCode,
    String required, String business, String status, String keyword
) {
    static final AuxiliaryRuleListQuery DEFAULT =
        new AuxiliaryRuleListQuery(null, null, null, null, null, null, null, null);
    static final Set<String> STATUSES = Set.of("草稿", "待校验", "启用", "停用");

    Integer requestedYear() {
        if (year == null) return null;
        if (!year.matches("[1-9][0-9]{3}")) throw new IllegalArgumentException("会计年度须为四位数字");
        return Integer.valueOf(year);
    }

    void validateFilters() {
        if (versionCode != null && (versionCode.isBlank()
            || versionCode.codePointCount(0, versionCode.length()) > 64)) {
            throw new IllegalArgumentException("科目版本编码无效");
        }
        if (required != null && !Set.of("必填", "选填").contains(required)) {
            throw new IllegalArgumentException("辅助规则填写要求无效");
        }
        if (status != null && !STATUSES.contains(status)) {
            throw new IllegalArgumentException("辅助规则状态无效");
        }
    }

    String keywordKey() {
        return keyword == null ? "" : AuxiliaryNameKey.forLookup(keyword);
    }

    boolean matches(AuxiliaryRuleResponse rule, String keywordKey) {
        return matchesDefinition(rule) && (business == null || rule.applicableBusinesses().contains(business))
            && (status == null || status.equals(rule.status()))
            && (keywordKey.isEmpty() || AuxiliaryNameKey.forLookup(rule.ruleName()).contains(keywordKey));
    }

    private boolean matchesDefinition(AuxiliaryRuleResponse rule) {
        var definition = rule.ruleDefinition();
        if (definition == null) {
            return (subjectScope == null || subjectScope.equals(rule.subjectScope()))
                && (dimCode == null || rule.dimTypes().contains(dimCode))
                && (required == null || required.equals(rule.required()));
        }
        if (subjectScope != null && !definition.scopeRefs().contains(subjectScope)) return false;
        if (dimCode == null && required == null) return true;
        return definition.dimensions().stream().anyMatch(dimension ->
            (dimCode == null || dimCode.equals(dimension.dimTypeId()))
                && (required == null || ("必填".equals(required) == dimension.required())));
    }
}
