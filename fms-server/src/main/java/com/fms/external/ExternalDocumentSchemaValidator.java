package com.fms.external;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

class ExternalDocumentSchemaValidator {
    private static final Pattern DECIMAL_TEXT = Pattern.compile("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)");
    private static final Pattern INTEGER_TEXT = Pattern.compile("[+-]?[0-9]+");
    private static final Pattern DATE_TEXT = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");

    void validate(ExternalDocumentTypeDefinition definition, Map<String, Object> payload) {
        validateHeader(definition, payload);
    }

    void validateHeader(ExternalDocumentTypeDefinition definition, Map<String, Object> payload) {
        if (definition == null || payload == null) {
            throw new IllegalArgumentException("单据类型和正文不能为空");
        }
        validateFields(fieldsInScope(definition, ExternalDocumentFieldScope.HEADER), payload, "/custom_fields");
    }

    void validateDetails(ExternalDocumentTypeDefinition definition, List<ExternalDocumentDetail> details) {
        if (definition == null) throw new IllegalArgumentException("单据类型和正文不能为空");
        if (details == null) return;
        Map<String, ExternalDocumentFieldDefinition> lineFields = fieldsInScope(definition, ExternalDocumentFieldScope.LINE);
        for (int index = 0; index < details.size(); index++) {
            ExternalDocumentDetail detail = details.get(index);
            String path = "/details/" + index;
            if (detail == null) {
                throw invalid(path, "不能为空");
            }
            validateFields(lineFields, detail.customFields(), path + "/custom_fields");
        }
    }

    private Map<String, ExternalDocumentFieldDefinition> fieldsInScope(
        ExternalDocumentTypeDefinition definition, ExternalDocumentFieldScope scope
    ) {
        Map<String, ExternalDocumentFieldDefinition> fields = new LinkedHashMap<>();
        for (ExternalDocumentFieldDefinition field : definition.fields()) {
            if (field.scope() == scope && fields.putIfAbsent(field.name(), field) != null) {
                throw new IllegalArgumentException("单据模型含重复字段 " + field.name());
            }
        }
        return fields;
    }

    private void validateFields(
        Map<String, ExternalDocumentFieldDefinition> fields, Map<String, Object> payload, String path
    ) {
        for (ExternalDocumentFieldDefinition field : fields.values()) {
            String fieldPath = fieldPath(path, field.name());
            if (!payload.containsKey(field.name())) {
                if (field.required()) throw invalid(fieldPath, "缺少必填值");
                continue;
            }
            Object value = payload.get(field.name());
            if (value == null) {
                // 旧字段定义没有 nullable 声明，显式 null 无从获得该版模型的允许。
                throw invalid(fieldPath, "不允许显式 null");
            }
            if (field.required() && value instanceof String text && text.isBlank()) {
                throw invalid(fieldPath, "必填值不能为空串或空白");
            }
            validateValue(field, value, fieldPath);
        }
        for (String name : payload.keySet()) {
            if (!fields.containsKey(name)) {
                throw invalid(fieldPath(path, name), "未登记字段");
            }
        }
    }

    private void validateValue(ExternalDocumentFieldDefinition field, Object value, String path) {
        try {
            if (field.type() == null) throw invalid(path, "类型不能为空");
            switch (field.type()) {
                case STRING -> {
                    if (!(value instanceof String text)) {
                        throw invalid(path, "必须是字符串");
                    }
                    if (!StandardCharsets.UTF_8.newEncoder().canEncode(text)) {
                        throw invalid(path, "含无效 Unicode 字符");
                    }
                    if (field.maxLength() != null && text.codePointCount(0, text.length()) > field.maxLength()) {
                        throw invalid(path, "超过最大长度");
                    }
                }
                case DECIMAL -> {
                    BigDecimal decimal;
                    if (value instanceof BigDecimal exact) {
                        decimal = exact;
                    } else if (isExactInteger(value)) {
                        decimal = new BigDecimal(value.toString());
                    } else if (value instanceof String text && DECIMAL_TEXT.matcher(text).matches()) {
                        decimal = new BigDecimal(text);
                    } else {
                        throw invalid(path, "必须是十进制数值文本");
                    }
                    if (field.scale() != null && decimal.scale() > field.scale()) {
                        throw invalid(path, "小数位超限");
                    }
                    long precision = decimal.precision() - Math.min(0L, decimal.scale());
                    if (field.precision() != null && precision > field.precision()) {
                        throw invalid(path, "精度超限");
                    }
                }
                case INTEGER -> {
                    if (!isExactInteger(value) && !(value instanceof String text && INTEGER_TEXT.matcher(text).matches())) {
                        throw invalid(path, "必须是整数");
                    }
                }
                case DATE -> {
                    if (!(value instanceof LocalDate)) {
                        if (!(value instanceof String text) || !DATE_TEXT.matcher(text).matches()) {
                            throw invalid(path, "日期须为 yyyy-MM-dd");
                        }
                        LocalDate.parse(text);
                    }
                }
                case BOOLEAN -> {
                    if (!(value instanceof Boolean)) {
                        throw invalid(path, "必须是布尔值");
                    }
                }
            }
        } catch (NumberFormatException | DateTimeParseException exception) {
            throw invalid(path, "类型不匹配");
        }
    }

    private boolean isExactInteger(Object value) {
        return value instanceof BigInteger || value instanceof Long || value instanceof Integer
            || value instanceof Short || value instanceof Byte;
    }

    private String fieldPath(String path, String name) {
        return path + "/" + (name == null ? "" : name.replace("~", "~0").replace("/", "~1"));
    }

    private IllegalArgumentException invalid(String field, String reason) {
        return new IllegalArgumentException("字段 " + field + " " + reason);
    }
}
