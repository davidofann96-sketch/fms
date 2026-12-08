package com.fms.auxiliary;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.io.IOException;

public record AuxiliaryTypeUpdateRequest(
    @NotBlank String tenantCode,
    String displayName,
    Boolean enabled,
    Boolean groupEnabled,
    @NotNull @Pattern(regexp = "[0-9a-f]{64}")
    @JsonDeserialize(using = ExpectedStateDeserializer.class) String expectedState
) {
    public AuxiliaryTypeUpdateRequest(String tenantCode, String displayName, Boolean enabled, Boolean groupEnabled) {
        this(tenantCode, displayName, enabled, groupEnabled, null);
    }

    public static final class ExpectedStateDeserializer extends JsonDeserializer<String> {
        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.currentToken() != JsonToken.VALUE_STRING) {
                return context.reportInputMismatch(String.class, "辅助维度前序必须使用字符串");
            }
            return parser.getText();
        }
    }
}
