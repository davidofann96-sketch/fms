package com.fms.report;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.DecimalNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** 版本行完整性约束；不替代业务、归属、权限、来源对账或保存事务。 */
final class ReportTemplateVersionIntegrity {
    enum Scope { ENTERPRISE, SYSTEM }

    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .enable(DeserializationFeature.USE_BIG_INTEGER_FOR_INTS);

    private ReportTemplateVersionIntegrity() {
    }

    static void validate(Scope scope, ReportTemplateVersionRow row) {
        require(scope != null && row != null);
        text(row.templateCode(), 128, false);
        require(row.versionCode() != null && row.versionCode().length() <= 64
            && row.versionCode().matches("v[1-9][0-9]*"));
        Set<String> missing = strings(parse(row.missingFieldsJson()), true);
        Map<String, String> facts = businessFacts(row);
        if ("LEGACY_INCOMPLETE".equals(row.configurationState())) {
            require("LEGACY_IMPORT".equals(row.versionOrigin()) && row.contentSha256() == null);
            Set<String> actualMissing = new HashSet<>();
            facts.forEach((name, value) -> { if (value == null) actualMissing.add(name); });
            require(!actualMissing.isEmpty() && actualMissing.equals(missing));
            validateLegacy(row);
            return;
        }
        require("COMPLETE".equals(row.configurationState()) && missing.isEmpty());
        require("MIGRATION_BASELINE".equals(row.versionOrigin())
            || (scope == Scope.ENTERPRISE && "BUSINESS_SAVE".equals(row.versionOrigin()))
            || (scope == Scope.SYSTEM && "SYSTEM_PUBLISH".equals(row.versionOrigin())));
        require(row.originalPayloadJson() == null && row.originalPayloadSha256() == null);
        facts.values().forEach(value -> require(value != null));
        text(row.subjectVersionCode(), 64, false);
        text(row.operatorName(), 1024, false);
        text(row.reason(), 0, false);
        text(row.changeSummary(), 0, false);
        textColumn(row.reason());
        textColumn(row.changeSummary());
        instant(row.originalPublishedAtIso());
        JsonNode metadata = parse(row.templateMetadataJson());
        JsonNode lines = parse(row.linesJson());
        strings(parse(row.visibleColumnsJson()), true);
        validateMetadata(scope, row, metadata, lines);
        validateLines(lines);
        require(configurationSha256(row.templateMetadataJson(), row.linesJson(),
            row.visibleColumnsJson(), row.subjectVersionCode()).equals(row.contentSha256()));
    }

    static ReportTemplateVersionRow requireComplete(Scope scope, ReportTemplateVersionRow row) {
        validate(scope, row);
        require("COMPLETE".equals(row.configurationState()));
        return row;
    }

    static String configurationSha256(String metadata, String lines, String columns, String subjectVersion) {
        unicode(subjectVersion);
        ObjectNode configuration = JSON.createObjectNode();
        configuration.set("templateMetadata", parse(metadata));
        configuration.set("lines", parse(lines));
        configuration.set("visibleColumns", parse(columns));
        configuration.put("subjectVersionCode", subjectVersion);
        try {
            return sha256Utf8(JSON.writeValueAsString(canonical(configuration)));
        } catch (java.io.IOException exception) {
            throw invalid();
        }
    }

    static String sha256Utf8(String text) {
        unicode(text);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA256 不可用");
        }
    }

    private static Map<String, String> businessFacts(ReportTemplateVersionRow row) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("template_metadata_json", row.templateMetadataJson());
        fields.put("lines_json", row.linesJson());
        fields.put("visible_columns_json", row.visibleColumnsJson());
        fields.put("subject_version_code", row.subjectVersionCode());
        fields.put("original_published_at_iso", row.originalPublishedAtIso());
        fields.put("reason", row.reason());
        fields.put("operator_name", row.operatorName());
        fields.put("change_summary", row.changeSummary());
        return fields;
    }

    private static void validateMetadata(Scope scope, ReportTemplateVersionRow row, JsonNode metadata, JsonNode lines) {
        require(metadata.isObject() && lines.isArray());
        require(row.templateCode().equals(string(metadata, "templateCode", 128, false, false)));
        string(metadata, "templateName", 256, false, false);
        string(metadata, "accountingStandard", 64, false, false);
        string(metadata, "reportType", 64, false, false);
        string(metadata, "source", 32, false, false);
        string(metadata, "sourceTemplateCode", 128, true, true);
        bool(metadata, "enabled", false);
        bool(metadata, "systemPreset", false);
        require(metadata.get("systemPreset").booleanValue() == (scope == Scope.SYSTEM));
        require(integer(metadata, "lineCount", 0) == lines.size());
        string(metadata, "publishStatus", 32, false, false);
        require(row.subjectVersionCode().equals(string(metadata, "subjectVersionCode", 64, false, false)));
        require(row.versionCode().equals(string(metadata, "currentVersion", 64, false, false)));
        String updatedAt = string(metadata, "updatedAt", 64, false, false);
        require(row.originalPublishedAtIso().equals(updatedAt));
        instant(updatedAt);
    }

    private static void validateLines(JsonNode lines) {
        require(lines.isArray());
        Set<Integer> numbers = new HashSet<>();
        Set<String> keys = new HashSet<>();
        for (JsonNode line : lines) {
            require(line.isObject());
            require(numbers.add(integer(line, "lineNo", 1)));
            require(keys.add(string(line, "itemKey", 128, false, false)));
            string(line, "itemCode", 128, true, true);
            String itemType = string(line, "itemType", 32, true, true);
            string(line, "itemName", 256, false, "空白行".equals(itemType));
            string(line, "displayType", 32, true, true);
            string(line, "displayFormat", 128, true, true);
            integer(line, "indentLevel", 0);
            bool(line, "bold", true);
            bool(line, "visible", true);
            textColumn(string(line, "remark", 0, true, true));
            textColumn(string(line, "formula", 0, true, true));
            strings(field(line, "sourceSubjects"), false);
            JsonNode mappings = field(line, "sourceSubjectMappings");
            require(mappings.isArray());
            for (JsonNode mapping : mappings) {
                require(mapping.isObject());
                string(mapping, "subjectCode", 64, false, false);
                string(mapping, "direction", 32, false, false);
                string(mapping, "balanceBasis", 32, false, false);
                bool(mapping, "display", true);
                string(mapping, "remark", 0, true, true);
            }
        }
    }

    private static void validateLegacy(ReportTemplateVersionRow row) {
        require(sha256Utf8(row.originalPayloadJson()).equals(row.originalPayloadSha256()));
        JsonNode raw = parse(row.originalPayloadJson());
        require(raw.isObject() && row.versionCode().equals(string(raw, "versionCode", 64, false, false)));
        // 原来源只有这六项；部分新增配置仍仅保存在原文，不补成完整业务列。
        require(row.templateMetadataJson() == null && row.visibleColumnsJson() == null && row.subjectVersionCode() == null);
        JsonNode rawLines = raw.get("lines");
        if (rawLines == null || rawLines.isNull()) {
            require(row.linesJson() == null);
        } else {
            require(rawLines.isArray() && row.linesJson() != null);
            require(canonical(rawLines).equals(canonical(parse(row.linesJson()))));
        }
        legacyString(raw, "publishedAt", row.originalPublishedAtIso(), 64);
        if (row.originalPublishedAtIso() != null) instant(row.originalPublishedAtIso());
        legacyString(raw, "reason", row.reason(), 0);
        legacyString(raw, "operator", row.operatorName(), 1024);
        legacyString(raw, "changeSummary", row.changeSummary(), 0);
    }

    private static void legacyString(JsonNode raw, String key, String value, int limit) {
        JsonNode known = raw.get(key);
        if (known == null || known.isNull()) {
            require(value == null);
        } else {
            require(known.isTextual() && known.textValue().equals(value));
            text(value, limit, true);
            if (limit == 0) textColumn(value);
        }
    }

    static JsonNode parse(String payload) {
        unicode(payload);
        try {
            JsonNode tree = JSON.readTree(payload);
            require(tree != null && !tree.isMissingNode());
            validateUnicode(tree);
            return tree;
        } catch (java.io.IOException exception) {
            // 解析器异常可能带原始载荷，禁止将其作为公开异常原因传播。
            throw invalid();
        }
    }

    static JsonNode canonical(JsonNode value) {
        if (value.isObject()) {
            ObjectNode result = JSON.createObjectNode();
            Set<String> keys = new TreeSet<>();
            value.fieldNames().forEachRemaining(keys::add);
            keys.forEach(key -> result.set(key, canonical(value.get(key))));
            return result;
        }
        if (value.isArray()) {
            ArrayNode result = JSON.createArrayNode();
            value.forEach(element -> result.add(canonical(element)));
            return result;
        }
        if (value.isNumber()) {
            BigDecimal number = value.decimalValue();
            return DecimalNode.valueOf(number.signum() == 0 ? BigDecimal.ZERO : number.stripTrailingZeros());
        }
        return value;
    }

    private static Set<String> strings(JsonNode array, boolean unique) {
        require(array.isArray());
        Set<String> result = new HashSet<>();
        for (JsonNode item : array) {
            require(item.isTextual());
            text(item.textValue(), 0, false);
            boolean added = result.add(item.textValue());
            require(!unique || added);
        }
        return result;
    }

    private static JsonNode field(JsonNode object, String name) {
        JsonNode value = object.get(name);
        require(value != null);
        return value;
    }

    private static String string(JsonNode object, String name, int limit, boolean nullable, boolean empty) {
        JsonNode value = field(object, name);
        if (value.isNull() && nullable) return null;
        require(value.isTextual());
        text(value.textValue(), limit, empty);
        return value.textValue();
    }

    private static void bool(JsonNode object, String name, boolean nullable) {
        JsonNode value = field(object, name);
        require(value.isBoolean() || (nullable && value.isNull()));
    }

    private static int integer(JsonNode object, String name, int minimum) {
        JsonNode value = field(object, name);
        require(value.isIntegralNumber() && value.canConvertToInt() && value.intValue() >= minimum);
        return value.intValue();
    }

    private static void text(String value, int limit, boolean empty) {
        unicode(value);
        require(empty || !value.isBlank());
        require(limit == 0 || value.codePointCount(0, value.length()) <= limit);
    }

    // 仅约束实际 TEXT 列；JSON 中的字符串不继承该物理容量限制。
    private static void textColumn(String value) {
        if (value != null) require(value.getBytes(StandardCharsets.UTF_8).length <= 65535);
    }

    private static void instant(String value) {
        text(value, 64, false);
        try {
            Instant.parse(value);
        } catch (DateTimeParseException exception) {
            throw invalid();
        }
    }

    private static void validateUnicode(JsonNode value) {
        if (value.isTextual()) unicode(value.textValue());
        if (value.isObject()) value.fieldNames().forEachRemaining(ReportTemplateVersionIntegrity::unicode);
        if (value.isContainerNode()) value.forEach(ReportTemplateVersionIntegrity::validateUnicode);
    }

    private static void unicode(String value) {
        require(value != null);
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (Character.isHighSurrogate(character)) {
                require(index + 1 < value.length() && Character.isLowSurrogate(value.charAt(index + 1)));
                index++;
            } else {
                require(!Character.isLowSurrogate(character));
            }
        }
    }

    private static void require(boolean condition) {
        if (!condition) throw invalid();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("报表版本数据不符合完整性约束");
    }
}
