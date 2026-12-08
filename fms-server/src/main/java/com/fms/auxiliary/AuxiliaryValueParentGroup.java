package com.fms.auxiliary;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import java.io.IOException;

/** 请求没有该字段时不改归属，明确传 null 时移到根。 */
public record AuxiliaryValueParentGroup(Long id) {
    public AuxiliaryValueParentGroup {
        if (id != null && id <= 0) throw new IllegalArgumentException("上级分组ID须为正整数");
    }

    static long parseId(String text) {
        if (!text.matches("[1-9][0-9]{0,18}")) throw new NumberFormatException("上级分组ID无效");
        return Long.parseLong(text);
    }

    public static final class Deserializer extends JsonDeserializer<AuxiliaryValueParentGroup> {
        private static final long MAX_SAFE_JSON_INTEGER = 9007199254740991L;
        private static final String INVALID_ID = "上级分组ID须为正十进制整数，大于 JavaScript 安全整数范围时须用字符串";

        @Override
        public AuxiliaryValueParentGroup getNullValue(DeserializationContext context) {
            return new AuxiliaryValueParentGroup(null);
        }

        @Override
        public AuxiliaryValueParentGroup getAbsentValue(DeserializationContext context) {
            return null;
        }

        @Override
        public AuxiliaryValueParentGroup deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                long id = parser.getLongValue();
                if (id > 0 && id <= MAX_SAFE_JSON_INTEGER) return new AuxiliaryValueParentGroup(id);
            } else if (parser.hasToken(JsonToken.VALUE_STRING)) {
                try {
                    return new AuxiliaryValueParentGroup(parseId(parser.getText()));
                } catch (NumberFormatException invalid) {
                    return context.reportInputMismatch(AuxiliaryValueParentGroup.class, INVALID_ID);
                }
            }
            return context.reportInputMismatch(AuxiliaryValueParentGroup.class, INVALID_ID);
        }
    }
}
