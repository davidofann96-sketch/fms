package com.fms.notice;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoField;
import java.util.Locale;

/** 通知目标字段的无损校验；错误只说明字段，不回显通知内容。 */
final class NoticeRowValues {
    private static final DateTimeFormatter TIME = new DateTimeFormatterBuilder()
        .appendPattern("uuuu-MM-dd'T'HH:mm:ss")
        .appendFraction(ChronoField.NANO_OF_SECOND, 9, 9, true)
        .toFormatter(Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);

    private NoticeRowValues() { }

    static void required(Object value, String field) {
        if (value == null) {
            throw new IllegalArgumentException(field + "不能为空");
        }
    }

    static void positiveId(Long value, String field) {
        required(value, field);
        if (value <= 0) {
            throw new IllegalArgumentException(field + "必须为正整数");
        }
    }

    static void text(String value, String field, boolean nullable) {
        if (value == null && nullable) {
            return;
        }
        required(value, field);
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
            throw new IllegalArgumentException(field + "无法无损保存为UTF-8");
        }
    }

    static void type(String value) {
        required(value, "通知类型");
        try {
            NoticeType.valueOf(value);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("通知类型未知");
        }
    }

    static void flag(Integer value, String field) {
        if (value == null || (value != 0 && value != 1)) {
            throw new IllegalArgumentException(field + "必须为0或1");
        }
    }

    static LocalDateTime time(String value, String field, boolean nullable) {
        if (value == null && nullable) {
            return null;
        }
        required(value, field);
        if (value.length() == 29) {
            try {
                LocalDateTime parsed = LocalDateTime.parse(value, TIME);
                if (TIME.format(parsed).equals(value)) {
                    return parsed;
                }
            } catch (DateTimeParseException exception) {
                // 不以日期调整、默认值或时区推断修复来源。
            }
        }
        throw new IllegalArgumentException(field + "必须为29位合法本地纳秒时间");
    }

    static String encodeTime(LocalDateTime value, String field) {
        if (value == null) {
            return null;
        }
        String encoded = TIME.format(value);
        time(encoded, field, false);
        return encoded;
    }
}
