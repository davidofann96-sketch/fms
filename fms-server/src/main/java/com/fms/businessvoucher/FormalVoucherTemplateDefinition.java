package com.fms.businessvoucher;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.common.exception.BusinessException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;

/** 正式制证模板只提供凭证头和展示定义。 */
public record FormalVoucherTemplateDefinition(int schemaVersion, String usage, String templateName,
    String voucherTypeCode, String summaryText, Presentation presentation, String businessModule, String businessType) {

    public record Presentation(String layoutCode) { }

    private static final String USAGE = "BUSINESS_GENERATION";
    private static final Set<String> INPUT = Set.of("templateName", "voucherTypeCode", "summaryText", "presentation",
        "businessModule", "businessType");
    private static final Set<String> STORED = Set.of("schemaVersion", "usage", "templateName", "voucherTypeCode",
        "summaryText", "presentation", "businessModule", "businessType");
    private static final Map<String, Set<String>> REGISTERED_BUSINESSES = Map.of(
        "固定资产", Set.of("资产入账", "折旧计提", "资产处置", "盘点差异"),
        "资金管理", Set.of("收款", "付款", "内部转账", "银行对账"),
        "会计期间", Set.of("期末结转"),
        // 17 的首版成员按这两种展示用途区分，会计规则和映射仍由 17 的实际路由与事件决定。
        "外部系统接入", Set.of("标准外部单据", "通用外部单据"));

    public static FormalVoucherTemplateDefinition fromRequest(JsonNode body) {
        requireFields(body, INPUT);
        return readContent(body);
    }

    public static FormalVoucherTemplateDefinition fromStored(JsonNode body) {
        requireFields(body, STORED);
        if (!body.path("schemaVersion").isIntegralNumber() || !"1".equals(body.path("schemaVersion").asText())
            || !USAGE.equals(body.path("usage").textValue())) throw invalid();
        return readContent(body);
    }

    private static FormalVoucherTemplateDefinition readContent(JsonNode body) {
        String name = requiredText(body.get("templateName"), "templateName");
        String voucherTypeCode = requiredText(body.get("voucherTypeCode"), "voucherTypeCode");
        if (voucherTypeCode.codePointCount(0, voucherTypeCode.length()) > 64) throw invalid();
        String summary = optionalText(body.get("summaryText"), "summaryText");
        JsonNode presentation = body.get("presentation");
        requireFields(presentation, Set.of("layoutCode"));
        if (!"STANDARD".equals(presentation.path("layoutCode").textValue())) throw invalid();
        String module = optionalText(body.get("businessModule"), "businessModule");
        String type = optionalText(body.get("businessType"), "businessType");
        if ((module == null) != (type == null)
            || module != null && !REGISTERED_BUSINESSES.getOrDefault(module, Set.of()).contains(type)) throw invalid();
        return new FormalVoucherTemplateDefinition(1, USAGE, name, voucherTypeCode, summary,
            new Presentation("STANDARD"), module, type);
    }

    public ObjectNode toJson(ObjectMapper json) {
        return json.valueToTree(this);
    }

    static JsonNode readRequest(ObjectMapper json, byte[] body) {
        try {
            return json.readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(body);
        } catch (IOException failure) {
            throw invalid();
        }
    }

    static void requireFields(JsonNode body, Set<String> allowed) {
        if (body == null || !body.isObject()) throw invalid();
        var fields = body.fieldNames();
        while (fields.hasNext()) {
            if (!allowed.contains(fields.next())) throw invalid();
        }
    }

    public static long id(JsonNode value, String field) {
        String text = requiredText(value, field);
        if (text.matches("[1-9][0-9]{0,18}")) {
            try { return Long.parseLong(text); }
            catch (NumberFormatException ignored) { /* 超出持久化标识范围。 */ }
        }
        throw new IllegalArgumentException(field + "须为有效的正整数十进制字符串");
    }

    public static String requestKey(JsonNode value) {
        String text = requiredText(value, "requestKey");
        if (!text.matches("[A-Za-z0-9._:-]{1,128}")) throw invalid();
        return text;
    }

    private static String requiredText(JsonNode value, String field) {
        String text = value == null ? null : value.textValue();
        if (text == null || text.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(text)) {
            throw new IllegalArgumentException(field + "必须为非空文本");
        }
        return text;
    }

    private static String optionalText(JsonNode value, String field) {
        return value == null || value.isNull() ? null : requiredText(value, field);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("正式业务凭证模板请求不符合已登记的定义");
    }

    static BusinessException conflict(String message) {
        return new BusinessException(HttpStatus.CONFLICT.value(), message, HttpStatus.CONFLICT);
    }
}
