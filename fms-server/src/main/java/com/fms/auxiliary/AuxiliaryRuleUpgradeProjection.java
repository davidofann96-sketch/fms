package com.fms.auxiliary;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.subject.AccountingSubjectMapper.AuxiliarySubjectFact;
import com.fms.subject.AuxiliaryRuleSubjectScope;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** 只判定准备计划中的单科目候选，不代表已确认采用、回填或完成切换。 */
public final class AuxiliaryRuleUpgradeProjection {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Set<String> DIMENSION_CODES = AuxiliaryTypeRecord.defaults("").stream()
        .map(AuxiliaryTypeRecord::dimCode).collect(Collectors.toUnmodifiableSet());
    private static final Set<String> BUSINESSES = Set.of("期初", "凭证");

    private AuxiliaryRuleUpgradeProjection() { }

    /** 科目事实必须来自同一可信企业已核全的年度关系和原逻辑版本。 */
    public static Optional<AuxiliaryRuleDefinition> singleSubjectCandidate(String versionCode, String rawScope,
        String dimensionsJson, String requiredCode, Integer allowMulti, String businessesJson, String status,
        Set<Integer> boundYears, List<AuxiliarySubjectFact> subjects) {
        if (!hasText(versionCode) || !hasText(rawScope) || !rawScope.equals(rawScope.trim())
            || !rawScope.equals(rawScope.strip()) || !("必填".equals(requiredCode) || "选填".equals(requiredCode))
            || !(Integer.valueOf(0).equals(allowMulti) || Integer.valueOf(1).equals(allowMulti))
            || !("启用".equals(status) || "停用".equals(status)) || boundYears == null || boundYears.isEmpty()
            || boundYears.stream().anyMatch(year -> year == null || year <= 0) || subjects == null) {
            return Optional.empty();
        }

        var dimensions = readCodes(dimensionsJson, DIMENSION_CODES);
        var businesses = businessCodes(businessesJson);
        if (dimensions.isEmpty() || businesses.isEmpty()) return Optional.empty();

        var byYear = new HashMap<Integer, List<AuxiliarySubjectFact>>();
        for (var fact : subjects) {
            if (fact == null || !boundYears.contains(fact.year()) || !versionCode.equals(fact.versionCode())
                || !hasText(fact.subjectCode())) return Optional.empty();
            byYear.computeIfAbsent(fact.year(), ignored -> new ArrayList<>()).add(fact);
        }
        if (!byYear.keySet().equals(boundYears)) return Optional.empty();

        String stableMember = null;
        for (int year : boundYears) {
            var annual = byYear.get(year);
            var member = directMember(rawScope, annual, businesses.contains("期初"), businesses.contains("凭证"));
            if (member == null || stableMember != null && !stableMember.equals(member)) return Optional.empty();
            if (AuxiliaryRuleSubjectScope.resolve(year, versionCode, annual, "SUBJECT", List.of(member)).isEmpty()) {
                return Optional.empty();
            }
            stableMember = member;
        }
        var requirements = dimensions.stream().map(code -> new AuxiliaryRuleDefinition.Dimension(code,
            "必填".equals(requiredCode), allowMulti == 1)).toList();
        return Optional.of(new AuxiliaryRuleDefinition(1, AuxiliaryRuleDefinition.ScopeKind.SUBJECT,
            List.of(stableMember), requirements, null));
    }

    public static List<String> businessCodes(String original) {
        return readCodes(original, BUSINESSES);
    }

    private static String directMember(String rawScope, List<AuxiliarySubjectFact> subjects,
        boolean initial, boolean voucher) {
        Long member = null;
        for (var subject : subjects) {
            // 原06支持名称及类别，原07还接受编码前缀。任一旧读法有其他解释时保留原事实。
            if (initial && (!hasText(subject.subjectName()) || !hasText(subject.category())
                || rawScope.equals(subject.subjectName()) || rawScope.equals(subject.category()))) return null;
            if (rawScope.equals(subject.subjectCode())) {
                if (member != null || subject.stableSubjectId() == null || subject.stableSubjectId() <= 0) return null;
                member = subject.stableSubjectId();
            } else if (voucher && subject.subjectCode().startsWith(rawScope)) {
                return null;
            }
        }
        return member == null ? null : member.toString();
    }

    private static List<String> readCodes(String original, Set<String> allowed) {
        if (original == null) return List.of();
        try {
            var array = JSON.readTree(original);
            if (array == null || !array.isArray() || array.isEmpty()) return List.of();
            var values = new ArrayList<String>();
            var seen = new HashSet<String>();
            for (var node : array) {
                if (!node.isTextual() || !allowed.contains(node.textValue()) || !seen.add(node.textValue())) return List.of();
                values.add(node.textValue());
            }
            return values;
        } catch (JsonProcessingException malformed) {
            return List.of();
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank() && StandardCharsets.UTF_8.newEncoder().canEncode(value);
    }
}
