package com.fms.auxiliary;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.NotBlank;
import java.io.IOException;

public record AuxiliaryGroupCreateRequest(
    @NotBlank String tenantCode,
    @NotBlank String dimCode,
    @NotBlank String groupName,
    @JsonDeserialize(using = ParentIdDeserializer.class) Long parentGroupId
) {
    public static final class ParentIdDeserializer extends JsonDeserializer<Long> {
        @Override
        public Long deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            JsonNode value = parser.readValueAsTree();
            if (value.isNull()) return null;
            if (value.isTextual() && value.textValue().matches("[1-9][0-9]{0,18}")) {
                try { return Long.valueOf(value.textValue()); }
                catch (NumberFormatException invalid) { return context.reportInputMismatch(Long.class, "上级分组ID超出范围"); }
            }
            if (value.isIntegralNumber() && value.canConvertToLong() && value.longValue() > 0
                && value.longValue() <= 9_007_199_254_740_991L) {
                return value.longValue();
            }
            return context.reportInputMismatch(Long.class, "上级分组ID须为正十进制字符串或安全整数");
        }
    }
}
