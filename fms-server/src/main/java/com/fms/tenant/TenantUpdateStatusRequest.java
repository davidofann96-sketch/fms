package com.fms.tenant;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.NotNull;
import java.io.IOException;

public record TenantUpdateStatusRequest(
    @NotNull @JsonDeserialize(using = StatusDeserializer.class) TenantStatus status
) {
    public static final class StatusDeserializer extends JsonDeserializer<TenantStatus> {
        @Override
        public TenantStatus deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.hasToken(JsonToken.VALUE_STRING)) {
                switch (parser.getText()) {
                    case "enabled": return TenantStatus.enabled;
                    case "disabled": return TenantStatus.disabled;
                }
            }
            return context.reportInputMismatch(TenantStatus.class, "企业状态须为 enabled 或 disabled");
        }
    }
}
