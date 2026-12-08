package com.fms.subject;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.AccountingStandard;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.HttpStatus;

/** 平台随版登记的确切准则、年度、版码及完整科目正文。 */
record SystemSubjectFixedDefinition(int definitionVersion, int fiscalYear, AccountingStandard accountingStandard,
    String versionCode, List<Subject> subjects) {

    static final String GENERAL_2026 = "SYS-GENERAL-2026-v2";
    static final String SMALL_2026 = "SYS-SMALL-2026-v1";
    private static final int MAX_BYTES = 262_144;
    private static final Map<String, AccountingStandard> STANDARDS = Map.of(
        GENERAL_2026, AccountingStandard.enterprise, SMALL_2026, AccountingStandard.small);
    private static final ObjectMapper JSON = new ObjectMapper();

    static boolean isRegistered(int year, String code) {
        return year == 2026 && code != null && STANDARDS.containsKey(code);
    }

    static SystemSubjectFixedDefinition forPublication(int year, String code, String digest) {
        if (digest == null || !digest.matches("[a-fA-F0-9]{64}")) {
            throw new BusinessException(2024, "固定科目树发布摘要格式无效", HttpStatus.BAD_REQUEST);
        }
        return read(year, code, digest);
    }

    static SystemSubjectFixedDefinition read(int year, String code, String expectedDigest) {
        return load(year, code, expectedDigest).definition();
    }

    static List<Loaded> registered(int year) {
        return STANDARDS.keySet().stream().filter(code -> isRegistered(year, code)).sorted()
            .map(code -> load(year, code, null)).toList();
    }

    record Loaded(SystemSubjectFixedDefinition definition, String sha256) { }

    private static Loaded load(int year, String code, String expectedDigest) {
        if (!isRegistered(year, code)) throw conflict();
        try (var input = SystemSubjectFixedDefinition.class.getResourceAsStream(
            "/subject-templates/standard-v1/" + code + ".json")) {
            if (input == null) throw conflict();
            byte[] bytes = input.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) throw conflict();
            String digest = sha256(bytes);
            if (expectedDigest != null && !expectedDigest.equalsIgnoreCase(digest)) throw conflict();
            var definition = JSON.readerFor(SystemSubjectFixedDefinition.class)
                .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
                .<SystemSubjectFixedDefinition>readValue(bytes);
            return new Loaded(checked(definition, year, code), digest);
        } catch (IOException invalid) {
            throw conflict();
        }
    }

    private static SystemSubjectFixedDefinition checked(SystemSubjectFixedDefinition definition, int year, String code) {
        if (definition == null || definition.definitionVersion() != 1 || definition.fiscalYear() != year
            || !code.equals(definition.versionCode()) || definition.accountingStandard() != STANDARDS.get(code)
            || definition.subjects() == null || definition.subjects().isEmpty()
            || definition.subjects().stream().anyMatch(subject -> subject == null || subject.subjectCode() == null
                || subject.parentCode() == null || subject.subjectName() == null || subject.category() == null
                || subject.direction() == null || subject.remark() == null)) throw conflict();
        Map<String, Subject> facts = new java.util.HashMap<>();
        for (Subject subject : definition.subjects()) {
            if (facts.putIfAbsent(subject.subjectCode(), subject) != null) throw conflict();
        }
        if (definition.accountingStandard() == AccountingStandard.enterprise) {
            requireSubject(facts, "2702", "", "未确认融资费用", "负债", "借", true);
            requireSubject(facts, "2641", "", "租赁负债", "负债", "贷", false);
            requireSubject(facts, "264101", "2641", "租赁付款额", "负债", "贷", true);
            requireSubject(facts, "264102", "2641", "未确认融资费用（租赁抵减）", "负债", "借", true);
            requireSubject(facts, "4003", "", "其他综合收益", "权益", "贷", false);
            requireSubject(facts, "400301", "4003", "不能重分类进损益的其他综合收益", "权益", "贷", true);
            requireSubject(facts, "400302", "4003", "将重分类进损益的其他综合收益", "权益", "贷", true);
        }
        return definition;
    }

    private static void requireSubject(Map<String, Subject> facts, String code, String parent, String name,
        String category, String direction, boolean leaf) {
        var fact = facts.get(code);
        if (fact == null || !fact.enabled() || !parent.equals(fact.parentCode()) || !name.equals(fact.subjectName())
            || !category.equals(fact.category()) || !direction.equals(fact.direction()) || fact.leaf() != leaf) {
            throw conflict();
        }
    }

    List<AccountingSubjectRecord> records() {
        return subjects.stream().map(subject -> new AccountingSubjectRecord("SYSTEM", fiscalYear, versionCode,
            subject.subjectCode(), subject.parentCode(), subject.subjectName(), subject.category(), subject.direction(),
            subject.level(), subject.enabled(), "系统预置", subject.leaf(), subject.remark(), Set.of())).toList();
    }

    void requireExactRecords(List<AccountingSubjectRecord> facts) {
        var actual = facts.stream().map(subject -> new Subject(subject.subjectCode(), subject.parentCode(),
            subject.subjectName(), subject.category(), subject.direction(), subject.level(), subject.enabled(),
            subject.leaf(), subject.remark())).toList();
        if (!subjects.equals(actual)) throw conflict();
    }

    void requireProjection(Map<String, AccountingSubjectResponse> facts) {
        if (facts.size() != subjects.size()) throw conflict();
        for (Subject subject : subjects) {
            var fact = facts.get(subject.subjectCode());
            if (fact == null || fact.year() != fiscalYear || !versionCode.equals(fact.versionCode())
                || !subject.parentCode().equals(fact.parentCode()) || !subject.subjectName().equals(fact.subjectName())
                || !subject.category().equals(fact.category()) || !subject.direction().equals(fact.direction())
                || subject.level() != fact.level() || subject.enabled() != fact.enabled() || subject.leaf() != fact.leaf()) {
                throw conflict();
            }
        }
    }

    static BusinessException conflict() {
        return new BusinessException(409104, "固定科目树的目标、发布资格或正文与登记定义不一致", HttpStatus.CONFLICT);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("缺少 SHA-256 算法", missing);
        }
    }

    record Subject(String subjectCode, String parentCode, String subjectName, String category, String direction,
        int level, boolean enabled, boolean leaf, String remark) {}
}
