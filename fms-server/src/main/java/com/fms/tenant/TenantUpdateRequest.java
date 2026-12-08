package com.fms.tenant;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.TextNode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.io.IOException;

public record TenantUpdateRequest(
    @NotBlank String tenantName,
    String shortName,
    @NotBlank @Pattern(regexp = "0|[1-9][0-9]*")
    @JsonDeserialize(using = TenantCreateRequest.CapacityDeserializer.class) String maxUserCount,
    @JsonDeserialize(using = RemarkDeserializer.class) JsonNode remark,
    @NotBlank @Pattern(regexp = "[1-9][0-9]*")
    @JsonDeserialize(using = RevisionDeserializer.class) String expectedConfigRevision
) {
    public TenantUpdateRequest(String tenantName, String shortName, int maxUserCount, String remark) {
        this(tenantName, shortName, Integer.toString(maxUserCount), TextNode.valueOf(remark), null);
    }

    public static final class RemarkDeserializer extends JsonDeserializer<JsonNode> {
        @Override
        public JsonNode deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.currentToken() != JsonToken.VALUE_STRING) {
                return context.reportInputMismatch(JsonNode.class, "企业备注必须使用字符串或显式空值");
            }
            return TextNode.valueOf(parser.getText());
        }

        @Override
        public JsonNode getNullValue(DeserializationContext context) {
            return NullNode.getInstance();
        }

        @Override
        public JsonNode getAbsentValue(DeserializationContext context) {
            return null;
        }
    }

    public static final class RevisionDeserializer extends JsonDeserializer<String> {
        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.currentToken() != JsonToken.VALUE_STRING) {
                return context.reportInputMismatch(String.class, "预期配置修订必须使用十进制字符串");
            }
            return parser.getText();
        }
    }
}
