package com.fms.auxiliary;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.io.IOException;
import java.util.List;

public record AuxiliaryValueStatusRequest(
    @NotBlank String tenantCode,
    @NotEmpty @JsonDeserialize(contentUsing = AuxiliaryValueStatusRequest.ValueIdDeserializer.class) List<Long> ids,
    @NotNull Boolean enabled
) {
    public static final class ValueIdDeserializer extends StdDeserializer<Long> {
        private static final long MAX_SAFE_JSON_INTEGER = 9007199254740991L;
        private static final String INVALID_ID = "维度值ID须为正十进制整数，大于 JavaScript 安全整数范围时须用字符串";

        public ValueIdDeserializer() { super(Long.class); }

        @Override
        public Long deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                long id = parser.getLongValue();
                if (id > 0 && id <= MAX_SAFE_JSON_INTEGER) return id;
            } else if (parser.hasToken(JsonToken.VALUE_STRING)) {
                String text = parser.getText();
                if (text.matches("[1-9][0-9]{0,18}")) {
                    try {
                        return Long.parseLong(text);
                    } catch (NumberFormatException overflow) {
                        return context.reportInputMismatch(Long.class, INVALID_ID);
                    }
                }
            }
            return context.reportInputMismatch(Long.class, INVALID_ID);
        }
    }
}
