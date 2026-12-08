package com.fms.report;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.AccountingStandard;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;

/** 首次发布只从随版固定定义加载。请求正文没有配置字段。 */
public record SystemReportInitialDefinition(int definitionVersion, String templateCode, String templateName,
    AccountingStandard accountingStandard, String reportType, int subjectFiscalYear,
    List<String> visibleColumns, List<ReportTemplateLineResponse> lines) {

    private static final Map<String, Integer> LINE_COUNTS = Map.of(
        "GENERAL-BS", 72, "GENERAL-PS", 45, "GENERAL-CF", 38,
        "SMALL-BS", 59, "SMALL-PS", 35, "SMALL-CF", 38);
    private static final int MAX_DEFINITION_BYTES = 262_144;

    static boolean isRegistered(String code) {
        return code != null && LINE_COUNTS.containsKey(code);
    }

    static SystemReportInitialDefinition load(ObjectMapper mapper, String code, String expectedSha256) {
        if (!isRegistered(code)
            || expectedSha256 == null || !expectedSha256.matches("[0-9a-fA-F]{64}")) {
            throw new BusinessException(4002, "请选择已登记的系统主表并提交定义摘要", HttpStatus.BAD_REQUEST);
        }
        return read(mapper, code, expectedSha256).definition();
    }

    public static Set<String> requiredSubjectCodes(ObjectMapper mapper, AccountingStandard standard, int year) {
        Set<String> codes = new HashSet<>();
        for (String code : ReportInitializationPlan.templateCodes(standard)) {
            var definition = read(mapper, code, null).definition();
            if (definition.subjectFiscalYear() != year) throw unavailable();
            definition.lines().forEach(line -> codes.addAll(line.sourceSubjects()));
        }
        return Set.copyOf(codes);
    }

    static List<Option> registered(ObjectMapper mapper) {
        return java.util.stream.Stream.of(AccountingStandard.enterprise, AccountingStandard.small)
            .flatMap(standard -> ReportInitializationPlan.templateCodes(standard).stream())
            .map(code -> {
                var loaded = read(mapper, code, null);
                var definition = loaded.definition();
                return new Option(definition.templateCode(), definition.templateName(),
                    definition.accountingStandard(), loaded.sha256());
            }).toList();
    }

    public record Option(String templateCode, String templateName, AccountingStandard accountingStandard,
        String initialDefinitionSha256) { }

    private record Loaded(SystemReportInitialDefinition definition, String sha256) { }

    private static Loaded read(ObjectMapper mapper, String code, String expectedSha256) {
        var resource = "/report-templates/standard-v1/" + code + ".json";
        try (var input = SystemReportInitialDefinition.class.getResourceAsStream(resource)) {
            if (input == null) throw unavailable();
            byte[] bytes = input.readNBytes(MAX_DEFINITION_BYTES + 1);
            if (bytes.length > MAX_DEFINITION_BYTES) throw unavailable();
            String digest = HexFormat.of().formatHex(sha256(bytes));
            if (expectedSha256 != null && !expectedSha256.equalsIgnoreCase(digest)) throw unavailable();
            var definition = mapper.readerFor(SystemReportInitialDefinition.class)
                .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .<SystemReportInitialDefinition>readValue(bytes);
            if (definition == null) throw unavailable();
            definition.validate(code);
            return new Loaded(definition, digest);
        } catch (IOException failure) {
            throw unavailable();
        }
    }

    private void validate(String code) {
        var standard = code.startsWith("SMALL-") ? AccountingStandard.small : AccountingStandard.enterprise;
        var type = switch (code.substring(code.lastIndexOf('-') + 1)) {
            case "BS" -> "资产负债表";
            case "PS" -> "利润表";
            case "CF" -> "现金流量表";
            default -> throw unavailable();
        };
        if (definitionVersion != 1 || !code.equals(templateCode) || templateName == null || templateName.isBlank()
            || accountingStandard != standard || !type.equals(reportType)
            || subjectFiscalYear < 1 || subjectFiscalYear > 9999
            || visibleColumns == null || visibleColumns.size() < 3
            || visibleColumns.stream().anyMatch(column -> column == null || column.isBlank())) throw unavailable();
        requireProvisioningLines(code, lines);
    }

    static void requireProvisioningLines(String code, List<ReportTemplateLineResponse> lines) {
        Integer expected = LINE_COUNTS.get(code);
        if (expected == null || lines == null || lines.size() != expected) throw unavailable();
        Set<String> itemKeys = new HashSet<>();
        Set<String> contractKeys = new HashSet<>();
        var linesByContractKey = new java.util.HashMap<String, ReportTemplateLineResponse>();
        for (int index = 0; index < lines.size(); index++) {
            var line = lines.get(index);
            if (line == null || line.lineNo() != index + 1 || line.itemKey() == null
                || !line.itemKey().matches("[A-Za-z][A-Za-z0-9_]*") || !itemKeys.add(line.itemKey())
                || line.sourceSubjects() == null
                || line.sourceSubjectMappings() == null || !line.sourceSubjectMappings().isEmpty()
                || line.definition() == null || line.definition().version() != 1) throw unavailable();
            var definition = line.definition();
            linesByContractKey.put(definition.contractKey(), line);
            if (definition.contractKey() == null || !contractKeys.add(definition.contractKey())
                || definition.section() == null || definition.section().isBlank() || definition.role() == null
                || definition.role().isBlank() || definition.sources() == null) throw unavailable();
            boolean blank = "分组".equals(definition.role()) || "文本行".equals(definition.role());
            boolean hasFormula = line.formula() != null && !line.formula().isBlank();
            if (blank ? hasFormula || !definition.sources().isEmpty()
                : hasFormula == !definition.sources().isEmpty()) throw unavailable();
            for (var source : definition.sources()) {
                if (source == null || source.kind() == null || source.sign() == null) throw unavailable();
                requireSourceShape(line, source);
            }
            if (!line.sourceSubjects().equals(definition.sources().stream()
                .flatMap(ReportTemplateLineDefinition.Source::subjectCodes).distinct().toList())) {
                throw unavailable();
            }
        }
        for (var line : lines) {
            for (var source : line.definition().sources()) {
                if (source.itemKey() != null && (!itemKeys.contains(source.itemKey())
                    || (!isCashFlowSelection(source) && line.itemKey().equals(source.itemKey())))) throw unavailable();
            }
        }
        if ("GENERAL-PS".equals(code)) requireGeneralProfitStatement(linesByContractKey);
    }

    private static boolean isCashFlowSelection(ReportTemplateLineDefinition.Source source) {
        return source.kind() == ReportTemplateLineDefinition.Kind.CASH_FLOW_ITEM
            || source.kind() == ReportTemplateLineDefinition.Kind.CASH_FLOW_NET_ITEM;
    }

    private static void requireGeneralProfitStatement(Map<String, ReportTemplateLineResponse> lines) {
        requireSingleSource(lines.get("GP16"), ReportTemplateLineDefinition.Kind.NORMAL_CREDIT_MOVEMENT, "6702");
        requireSingleSource(lines.get("GP17"), ReportTemplateLineDefinition.Kind.NORMAL_CREDIT_MOVEMENT, "6701");
        requireSingleSource(lines.get("GP42"), ReportTemplateLineDefinition.Kind.BASIC_EPS, null);
        requireSingleSource(lines.get("GP43"), ReportTemplateLineDefinition.Kind.DILUTED_EPS, null);
        var operatingProfit = lines.get("GP19");
        if (operatingProfit == null || operatingProfit.formula() == null) throw unavailable();
        var terms = java.util.regex.Pattern.compile("[+-]?[A-Za-z_][A-Za-z0-9_]*")
            .matcher(operatingProfit.formula()).results().map(java.util.regex.MatchResult::group).toList();
        for (String impairmentKey : List.of(lines.get("GP16").itemKey(), lines.get("GP17").itemKey())) {
            if (terms.stream().filter(term -> term.equals("+" + impairmentKey)).count() != 1
                || terms.contains("-" + impairmentKey)) throw unavailable();
        }
    }

    private static void requireSingleSource(ReportTemplateLineResponse line, ReportTemplateLineDefinition.Kind kind,
        String subjectCode) {
        if (line == null || line.definition().sources().size() != 1) throw unavailable();
        var source = line.definition().sources().getFirst();
        if (source.kind() != kind || !java.util.Objects.equals(subjectCode, source.subjectCode())
            || source.sign() != (subjectCode == null ? ReportTemplateLineDefinition.Sign.SIGNED
                : ReportTemplateLineDefinition.Sign.ADD)) throw unavailable();
    }

    private static void requireSourceShape(ReportTemplateLineResponse line, ReportTemplateLineDefinition.Source source) {
        if (source.subjectCodes().anyMatch(code -> code == null || !code.matches("[0-9]+"))
            || source.subjectCodes().distinct().count() != source.subjectCodes().count()) throw unavailable();
        if (source.relatedSubjectCodes() != null && !source.relatedSubjectCodes().isEmpty()
            && source.kind() != ReportTemplateLineDefinition.Kind.MATURITY_DEBIT_PORTION
            && source.kind() != ReportTemplateLineDefinition.Kind.MATURITY_CREDIT_PORTION
            && source.kind() != ReportTemplateLineDefinition.Kind.STATUTORY_UNDISTRIBUTED_PROFIT) throw unavailable();
        if (source.condition() != null && !"GA20".equals(line.definition().contractKey())) throw unavailable();
        switch (source.kind()) {
            case CASH_FLOW_ITEM, CASH_FLOW_NET_ITEM -> {
                if (!line.itemKey().equals(source.itemKey()) || source.subjectCode() != null
                    || !line.definition().section().equals(source.partition())
                    || !Set.of("经营活动", "投资活动", "筹资活动").contains(source.partition())
                    || source.sign() != ReportTemplateLineDefinition.Sign.INFLOW
                        && source.sign() != ReportTemplateLineDefinition.Sign.OUTFLOW) throw unavailable();
            }
            case CASH_EQUIVALENTS_EXCHANGE_EFFECT, CASH_EQUIVALENTS_OPENING -> {
                if (source.subjectCode() != null || source.itemKey() != null || source.partition() != null
                    || source.sign() != ReportTemplateLineDefinition.Sign.SIGNED) throw unavailable();
            }
            case REPORT_ITEM_SUBSET, REPORT_ITEM_SUBSET_NORMAL_DEBIT, REPORT_ITEM_SUBSET_NORMAL_CREDIT,
                NET_PROFIT_BY_OPERATION -> {
                if (source.itemKey() == null || source.partition() == null || source.partition().isBlank()
                    || source.subjectCode() != null) throw unavailable();
            }
            case BASIC_EPS, DILUTED_EPS -> {
                if (source.itemKey() != null || source.subjectCode() != null || !"适用列".equals(source.partition())
                    || source.sign() != ReportTemplateLineDefinition.Sign.SIGNED) throw unavailable();
            }
            case REPORT_ITEM_SUBJECT_SUBSET -> {
                if (source.itemKey() == null || source.subjectCode() == null
                    || source.sign() != ReportTemplateLineDefinition.Sign.ADD) throw unavailable();
            }
            case CONFIGURED_NORMAL_CREDIT_MOVEMENT, CONFIGURED_DEBIT_BALANCE, CONFIGURED_CREDIT_BALANCE,
                CONFIGURED_MATURITY_DEBIT_PORTION -> {
                if (source.subjectCode() != null || source.itemKey() != null
                    || source.partition() == null || source.partition().isBlank()
                    || source.sign() != ReportTemplateLineDefinition.Sign.ADD) throw unavailable();
            }
            default -> {
                if (source.subjectCode() == null || !source.subjectCode().matches("[0-9]+")
                    || source.itemKey() != null || source.sign() != ReportTemplateLineDefinition.Sign.ADD
                        && source.sign() != ReportTemplateLineDefinition.Sign.SUBTRACT) throw unavailable();
            }
        }
    }

    static BusinessException unavailable() {
        return new BusinessException(409102, "系统报表首版定义已变化或尚不完整，请重新核实同版定义", HttpStatus.CONFLICT);
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("缺少 SHA-256 算法", failure);
        }
    }
}
