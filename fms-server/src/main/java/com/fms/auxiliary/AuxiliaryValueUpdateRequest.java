package com.fms.auxiliary;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.io.IOException;

public record AuxiliaryValueUpdateRequest(
    @NotBlank String tenantCode,
    @NotBlank @JsonDeserialize(using = NameDeserializer.class) String valueName,
    @NotNull @JsonDeserialize(using = NameDeserializer.class) String expectedValueName,
    String groupName,
    @JsonDeserialize(using = AuxiliaryValueParentGroup.Deserializer.class) AuxiliaryValueParentGroup parentGroupId,
    @JsonDeserialize(using = AuxiliaryProjectParent.Deserializer.class) AuxiliaryProjectParent projectParentValueId,
    String remark
) {
    public AuxiliaryValueUpdateRequest(String tenantCode, String valueName, String expectedValueName,
        String groupName, AuxiliaryValueParentGroup parentGroupId, String remark) {
        this(tenantCode, valueName, expectedValueName, groupName, parentGroupId, null, remark);
    }

    public AuxiliaryValueUpdateRequest(String tenantCode, String valueName, String expectedValueName,
        String groupName, String remark) {
        this(tenantCode, valueName, expectedValueName, groupName, null, null, remark);
    }

    public static final class NameDeserializer extends JsonDeserializer<String> {
        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_STRING)) {
                return context.reportInputMismatch(String.class, "维度值名称及原名称须使用字符串");
            }
            return parser.getText();
        }
    }
}
