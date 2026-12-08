package com.fms.tenant;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.io.IOException;
import java.util.Map;

public record TenantConfigRequest(
    @NotNull @JsonDeserialize(contentUsing = ModuleStateDeserializer.class) Map<String, Boolean> modules,
    @NotNull Map<String, Object> systemParameters,
    @NotBlank @Pattern(regexp = "[1-9][0-9]*")
    @JsonDeserialize(using = TenantUpdateRequest.RevisionDeserializer.class) String expectedConfigRevision
) {
    public TenantConfigRequest(Map<String, Boolean> modules, Map<String, Object> systemParameters) {
        this(modules, systemParameters, null);
    }

    public TenantConfigRequest {
        if (modules != null) modules.keySet().forEach(TenantConfigRequest::rejectThemeField);
        if (systemParameters != null) systemParameters.keySet().forEach(TenantConfigRequest::rejectThemeField);
    }

    @JsonAnySetter
    void checkAdditionalField(String field, JsonNode ignoredValue) {
        rejectThemeField(field);
    }

    private static void rejectThemeField(String field) {
        if (TenantThemeAppearance.CONFIG_KEY.equals(field) || TenantThemeService.OPERATIONS_KEY.equals(field) || "themeId".equals(field)
            || "definitionVersion".equals(field)) {
            throw new IllegalArgumentException("企业界面主题只能通过专用入口修改");
        }
    }

    public static final class ModuleStateDeserializer extends JsonDeserializer<Boolean> {
        @Override
        public Boolean deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.hasToken(JsonToken.VALUE_TRUE)) return Boolean.TRUE;
            if (parser.hasToken(JsonToken.VALUE_FALSE)) return Boolean.FALSE;
            return context.reportInputMismatch(Boolean.class, "模块状态须为 JSON 布尔值");
        }
    }
}
