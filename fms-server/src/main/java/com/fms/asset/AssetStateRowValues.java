package com.fms.asset;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 五类资产目标行共用的无损校验；异常只说明字段，不回显业务载荷。 */
final class AssetStateRowValues {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final DateTimeFormatter TIME = DateTimeFormatter
        .ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSSSSS", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);

    private AssetStateRowValues() { }

    static void positiveId(Long value, String field, boolean nullable) {
        if (value == null && nullable) { return; }
        if (value == null || value <= 0) { throw new IllegalArgumentException(field + "必须为正整数"); }
    }

    static void singleId(Integer value) {
        if (value == null || value != 1) { throw new IllegalArgumentException("单行身份必须为1"); }
    }

    static void flag(Integer value) {
        if (value == null || (value != 0 && value != 1)) { throw new IllegalArgumentException("开关必须为0或1"); }
    }

    static void text(String value, String field, boolean nullable) {
        if (value == null && nullable) { return; }
        if (value == null || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
            throw new IllegalArgumentException(field + "必须能无损保存为UTF-8");
        }
    }

    static void nonBlank(String value, String field) {
        text(value, field, false);
        if (value.isBlank()) { throw new IllegalArgumentException(field + "不能为空白"); }
    }

    static LocalDateTime time(String value) {
        if (value == null) { return null; }
        try {
            LocalDateTime parsed = LocalDateTime.parse(value, TIME);
            if (value.length() == 29 && parsed.getYear() >= 1 && parsed.getYear() <= 9999
                && TIME.format(parsed).equals(value)) { return parsed; }
        } catch (DateTimeParseException invalid) {
            // 不调整非法日期，不借当前时区修复历史时间。
        }
        throw new IllegalArgumentException("业务时间必须为29位合法本地纳秒时间");
    }

    static String encodeTime(LocalDateTime value) {
        if (value == null) { return null; }
        if (value.getYear() < 1 || value.getYear() > 9999) { throw new IllegalArgumentException("业务时间年度越界"); }
        return TIME.format(value);
    }

    static List<String> strings(String value) {
        text(value, "有序数组", false);
        try {
            JsonNode node = JSON.readTree(value);
            if (node == null || !node.isArray()) { throw new IllegalArgumentException("有序数组必须为字符串数组"); }
            List<String> result = new ArrayList<>();
            for (JsonNode item : node) {
                if (!item.isTextual()) { throw new IllegalArgumentException("有序数组项必须为字符串"); }
                text(item.textValue(), "有序数组项", false);
                result.add(item.textValue());
            }
            return List.copyOf(result);
        } catch (JsonProcessingException invalid) {
            throw new IllegalArgumentException("有序数组JSON非法");
        }
    }

    static String encodeStrings(List<String> values) {
        if (values == null) { throw new IllegalArgumentException("有序数组不能缺失"); }
        for (String value : values) { text(value, "有序数组项", false); }
        try { return JSON.writeValueAsString(values); }
        catch (JsonProcessingException invalid) { throw new IllegalArgumentException("有序数组无法编码"); }
    }
}
