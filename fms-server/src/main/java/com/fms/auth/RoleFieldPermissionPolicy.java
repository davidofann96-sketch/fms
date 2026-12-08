package com.fms.auth;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 当前具体动作适用角色的字段级别计算；结果不是可信授权或SQL范围。
 * 身份、资源、对象、数据范围及状态仍由原权威和业务所有者独立核验。
 */
public final class RoleFieldPermissionPolicy {
    private final Map<String, FieldAccessLevel> levels;

    /** 所需字段无可核规则；仍须由调用者按原合同拒绝受影响投影。 */
    public static final class MissingFieldRuleException extends IllegalStateException {
        private MissingFieldRuleException() { super("所需字段当前规则缺失"); }
    }

    private RoleFieldPermissionPolicy(Map<String, FieldAccessLevel> levels) {
        this.levels = Collections.unmodifiableMap(new LinkedHashMap<>(levels));
    }

    /** 只合并本动作的角色；规则缺失或冲突时不能制造可用字段策略。 */
    public static RoleFieldPermissionPolicy resolve(String resourceCode, Set<Long> actionRoleIds,
            Set<String> requiredFields, Collection<FieldRule> currentRules) {
        requireCode(resourceCode);
        if (actionRoleIds == null || actionRoleIds.isEmpty() || requiredFields == null || requiredFields.isEmpty()) {
            throw new IllegalArgumentException("字段策略缺少具体动作角色或所需字段");
        }
        Set<Long> roles = new HashSet<>(actionRoleIds);
        if (roles.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new IllegalArgumentException("动作角色身份无效");
        }
        Set<String> fields = new LinkedHashSet<>(requiredFields);
        fields.forEach(RoleFieldPermissionPolicy::requireFieldCode);
        if (currentRules == null) throw new IllegalStateException("当前字段规则不可核");
        Set<RuleKey> seen = new HashSet<>();
        Map<String, FieldAccessLevel> merged = new HashMap<>();
        for (FieldRule rule : currentRules) {
            if (rule == null) throw new IllegalStateException("当前字段规则不可核");
            if (!roles.contains(rule.roleId())) continue;
            if (!resourceCode.equals(rule.resourceCode())
                || !seen.add(new RuleKey(rule.roleId(), rule.resourceCode(), rule.fieldCode()))) {
                throw new IllegalStateException("当前字段规则资源不符或不唯一");
            }
            if (fields.contains(rule.fieldCode())) {
                merged.merge(rule.fieldCode(), rule.accessLevel(), FieldAccessLevel::maximum);
            }
        }
        // 最高级别必须有全部适用角色的事实；任一角色缺规则都是未知，不能忽略或当作HIDDEN。
        for (Long roleId : roles) {
            for (String field : fields) {
                if (!seen.contains(new RuleKey(roleId, resourceCode, field))) throw new MissingFieldRuleException();
            }
        }
        Map<String, FieldAccessLevel> result = new LinkedHashMap<>();
        for (String field : fields) {
            FieldAccessLevel level = merged.get(field);
            if (level == null) throw new MissingFieldRuleException();
            result.put(field, level);
        }
        return new RoleFieldPermissionPolicy(result);
    }

    public Map<String, FieldAccessLevel> levels() {
        return levels;
    }

    public FieldAccessLevel access(String fieldCode) {
        FieldAccessLevel level = levels.get(fieldCode);
        if (level == null) throw new IllegalArgumentException("字段不属于本次字段策略");
        return level;
    }

    public void assertEditable(Collection<String> changedFields) {
        if (changedFields == null) throw new IllegalArgumentException("待修改字段缺失");
        for (String field : changedFields) {
            if (!access(field).canEdit()) throw new IllegalStateException("字段当前不可编辑");
        }
    }

    static void requireCode(String code) {
        if (code == null || code.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(code)) {
            throw new IllegalArgumentException("资源或字段码无效");
        }
    }

    static void requireFieldCode(String code) {
        requireCode(code);
        if (code.codePointCount(0, code.length()) > 64) {
            throw new IllegalArgumentException("字段码超出容量");
        }
    }

    private record RuleKey(long roleId, String resourceCode, String fieldCode) {}

    /** 数据投影，不由该记录的存在推定可信角色、企业或授权。 */
    public record FieldRule(long roleId, String resourceCode, String fieldCode,
            FieldAccessLevel accessLevel, long revision) {
        public FieldRule {
            requireCode(resourceCode);
            requireFieldCode(fieldCode);
            if (roleId <= 0 || revision <= 0 || accessLevel == null) {
                throw new IllegalArgumentException("当前字段规则身份、修订或级别无效");
            }
        }
    }
}
