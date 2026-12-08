package com.fms.auxiliary;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import java.io.IOException;

/** 缺少字段沿用原父值；显式 null 表示根项目。 */
public record AuxiliaryProjectParent(Long id) {
    public AuxiliaryProjectParent {
        if (id != null && id <= 0) throw new IllegalArgumentException("上级项目ID无效");
    }

    public static final class Deserializer extends JsonDeserializer<AuxiliaryProjectParent> {
        @Override public AuxiliaryProjectParent getAbsentValue(DeserializationContext context) { return null; }
        @Override public AuxiliaryProjectParent getNullValue(DeserializationContext context) {
            return new AuxiliaryProjectParent(null);
        }

        @Override public AuxiliaryProjectParent deserialize(JsonParser parser, DeserializationContext context)
            throws IOException {
            if (parser.hasToken(JsonToken.VALUE_STRING)) {
                try {
                    return new AuxiliaryProjectParent(AuxiliaryValueParentGroup.parseId(parser.getText()));
                } catch (NumberFormatException invalid) {
                    // 超出 BIGINT 或格式非法，返回同一请求错误。
                }
            }
            return context.reportInputMismatch(AuxiliaryProjectParent.class, "上级项目ID须使用正整数十进制字符串");
        }
    }
}
