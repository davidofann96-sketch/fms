package com.fms.voucher;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.NotEmpty;
import java.io.IOException;
import java.util.List;
import java.util.Map;

public record VoucherBatchRequest(
    @NotEmpty @JsonDeserialize(contentUsing = VoucherBatchRequest.VoucherIdDeserializer.class) List<Long> voucherIds,
    Map<String, JsonNode> expectedVersions
) {
    public VoucherBatchRequest(List<Long> voucherIds) {
        this(voucherIds, null);
    }

    public static final class VoucherIdDeserializer extends JsonDeserializer<Long> {
        private static final String INVALID_ID = "凭证编号须为正整数或正十进制整数字符串，且在 long 范围内";

        @Override
        public Long deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                long id = parser.getLongValue();
                if (id > 0) return id;
            } else if (parser.hasToken(JsonToken.VALUE_STRING)) {
                String id = parser.getText();
                if (id.matches("[1-9][0-9]{0,18}")) {
                    try {
                        return Long.parseLong(id);
                    } catch (NumberFormatException overflow) {
                        return context.reportInputMismatch(Long.class, INVALID_ID);
                    }
                }
            }
            return context.reportInputMismatch(Long.class, INVALID_ID);
        }

        @Override
        public Long getNullValue(DeserializationContext context) throws JsonMappingException {
            return context.reportInputMismatch(Long.class, INVALID_ID);
        }
    }
}
