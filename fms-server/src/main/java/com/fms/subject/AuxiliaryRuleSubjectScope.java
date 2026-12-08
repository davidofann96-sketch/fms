package com.fms.subject;

import com.fms.subject.AccountingSubjectMapper.AuxiliarySubjectFact;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 展开当前企业原动作已读得的科目事实。空 Optional 表示范围成员无法全部核实。 */
public final class AuxiliaryRuleSubjectScope {
    private static final Set<String> KINDS_WITH_MEMBERS = Set.of("SUBJECT", "CATEGORY", "LEVEL", "GROUP");
    private static final Set<String> CATEGORIES = Set.of("资产", "负债", "共同", "权益", "成本", "损益");

    private AuxiliaryRuleSubjectScope() { }

    public static Optional<Set<Long>> resolve(int year, String versionCode, List<AuxiliarySubjectFact> facts,
        String scopeKind, List<String> scopeRefs) {
        if (year <= 0 || versionCode == null || versionCode.isBlank() || facts == null
            || scopeRefs == null || scopeRefs.isEmpty() || scopeKind == null
            || !KINDS_WITH_MEMBERS.contains(scopeKind)) {
            return Optional.empty();
        }
        Set<String> requested = new HashSet<>();
        for (String ref : scopeRefs) {
            if (ref == null || ref.isBlank() || !requested.add(ref)) return Optional.empty();
        }
        boolean stableMembers = "SUBJECT".equals(scopeKind) || "GROUP".equals(scopeKind);
        if ("SUBJECT".equals(scopeKind) && requested.size() != 1
            || "GROUP".equals(scopeKind) && requested.size() < 2
            || stableMembers && !requested.stream().allMatch(AuxiliaryRuleSubjectScope::isStableSubjectId)) {
            return Optional.empty();
        }

        Map<String, AuxiliarySubjectFact> subjects = new HashMap<>();
        Set<String> parentCodes = new HashSet<>();
        Set<Long> identities = new HashSet<>();
        Set<Long> duplicateIds = new HashSet<>();
        for (AuxiliarySubjectFact fact : facts) {
            if (fact == null || !versionCode.equals(fact.versionCode())) return Optional.empty();
            if (fact.year() != year) continue;
            if (fact.subjectCode() == null || fact.subjectCode().isBlank() || fact.parentCode() == null
                || subjects.putIfAbsent(fact.subjectCode(), fact) != null) return Optional.empty();
            if (!fact.parentCode().isEmpty()) parentCodes.add(fact.parentCode());
            if (fact.stableSubjectId() != null && !identities.add(fact.stableSubjectId())) {
                duplicateIds.add(fact.stableSubjectId());
            }
        }

        Set<String> matched = new HashSet<>();
        Set<Long> members = new HashSet<>();
        for (AuxiliarySubjectFact subject : subjects.values()) {
            String reference = switch (scopeKind) {
                case "SUBJECT", "GROUP" -> subject.stableSubjectId() == null ? null : subject.stableSubjectId().toString();
                case "CATEGORY" -> subject.category();
                case "LEVEL" -> subject.level() == null ? null : subject.level().toString();
                default -> throw new IllegalStateException();
            };
            if (stableMembers && !requested.contains(reference)) continue;
            if (Integer.valueOf(0).equals(subject.enabled())) continue;
            boolean hasChildren = parentCodes.contains(subject.subjectCode());
            if (!Integer.valueOf(1).equals(subject.enabled())
                || !Integer.valueOf(hasChildren ? 0 : 1).equals(subject.leaf())) return Optional.empty();
            if (hasChildren) continue;
            // 类别或层级缺失、与实际父链矛盾的末级不能被静默排除。
            if (!validLineage(subject, subjects)) return Optional.empty();
            if (!requested.contains(reference)) continue;
            Long id = subject.stableSubjectId();
            if (id == null || id <= 0 || duplicateIds.contains(id)) {
                return Optional.empty();
            }
            members.add(id);
            matched.add(reference);
        }
        return matched.equals(requested) ? Optional.of(Set.copyOf(members)) : Optional.empty();
    }

    public static boolean isStableSubjectId(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,18}")) return false;
        try {
            return Long.parseLong(value) > 0;
        } catch (NumberFormatException outOfRange) {
            return false;
        }
    }

    /** 实际父行、级次和类别须相符，父行即使停用也参与判定末级。 */
    private static boolean validLineage(AuxiliarySubjectFact leaf, Map<String, AuxiliarySubjectFact> subjects) {
        if (leaf.level() == null || leaf.level() < 1 || leaf.level() > 4
            || leaf.category() == null || !CATEGORIES.contains(leaf.category())) {
            return false;
        }
        AuxiliarySubjectFact current = leaf;
        for (int level = leaf.level(); level >= 1; level--) {
            if (!Integer.valueOf(level).equals(current.level()) || !leaf.category().equals(current.category())) {
                return false;
            }
            if (level == 1) return current.parentCode().isEmpty();
            current = subjects.get(current.parentCode());
            if (current == null || !Integer.valueOf(0).equals(current.leaf())) return false;
        }
        return false;
    }
}
