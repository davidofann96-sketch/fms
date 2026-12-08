package com.fms.notice;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import java.io.IOException;

/** 通知编号的严格字符串边界；不接受已在客户端取整的JSON数值。 */
public final class NoticeIdDeserializer extends StdDeserializer<Long> {
    private static final String MESSAGE = "通知编号必须为正long范围的十进制字符串";

    public NoticeIdDeserializer() { super(Long.class); }

    static long parse(String value) {
        if (value == null || value.length() > 19 || !value.matches("[1-9][0-9]*")) {
            throw new IllegalArgumentException(MESSAGE);
        }
        try { return Long.parseLong(value); }
        catch (NumberFormatException invalid) { throw new IllegalArgumentException(MESSAGE); }
    }

    @Override
    public Long deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        if (!parser.hasToken(JsonToken.VALUE_STRING)) { return context.reportInputMismatch(Long.class, MESSAGE); }
        try { return parse(parser.getText()); }
        catch (IllegalArgumentException invalid) { return context.reportInputMismatch(Long.class, MESSAGE); }
    }

    @Override
    public Long getNullValue(DeserializationContext context) throws JsonMappingException {
        return context.reportInputMismatch(Long.class, MESSAGE);
    }
}
