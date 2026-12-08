package com.fms.printtemplate;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.common.exception.BusinessException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.TreeMap;
import org.springframework.http.HttpStatus;

final class PrintTemplateContent {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
            DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, DeserializationFeature.USE_BIG_INTEGER_FOR_INTS);

    private PrintTemplateContent() { }

    static PrintTemplateVersionRow version(String schema, String components, String layout) {
        ObjectNode value = JSON.createObjectNode();
        value.put("schemaVersion", schema);
        value.put("componentsSqlNull", components == null);
        value.put("layoutSqlNull", layout == null);
        try {
            value.set("components", components == null ? JSON.getNodeFactory().nullNode() : canonical(JSON.readTree(components)));
            value.set("layout", layout == null ? JSON.getNodeFactory().nullNode() : canonical(JSON.readTree(layout)));
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(value));
            return new PrintTemplateVersionRow(null, null, null, schema, components, layout,
                digest, null, null, null, null, null, null);
        } catch (JsonProcessingException | NoSuchAlgorithmException ex) {
            throw new IllegalStateException("打印模板内容摘要无法形成");
        }
    }

    static PrintTemplateVersionRow compatibilityVersion(String components, String layout) {
        if (layout != null) {
            try {
                JsonNode value = JSON.readTree(layout);
                if (value == null || !"1".equals(value.path("schemaVersion").asText())
                    || !value.path("nodes").isArray() || hasAsset(value)) throw unavailable();
            } catch (JsonProcessingException invalid) {
                throw unavailable();
            }
        }
        return version("1", components, layout);
    }

    private static JsonNode canonical(JsonNode value) {
        if (value.isObject()) {
            var ordered = new TreeMap<String, JsonNode>();
            value.fields().forEachRemaining(entry -> ordered.put(entry.getKey(), canonical(entry.getValue())));
            ObjectNode result = JSON.createObjectNode();
            ordered.forEach(result::set);
            return result;
        }
        if (value.isArray()) {
            ArrayNode result = JSON.createArrayNode();
            value.forEach(item -> result.add(canonical(item)));
            return result;
        }
        if (value.isNumber()) return JSON.getNodeFactory().numberNode(value.decimalValue().stripTrailingZeros());
        return value;
    }

    static void requireCopyable(PrintTemplateVersionRow source) {
        if (!semanticMatches(source))
            throw new BusinessException(90160008, "来源模板版本内容与保存摘要不一致", HttpStatus.CONFLICT);
        if (source.fontRefsSha256() != null && source.imageRefsSha256() == null) {
            StandardPrintTemplates.requireUsable(source);
            return;
        }
        if (source.imageRefsSha256() != null || source.fontRefsSha256() != null)
            throw unavailable();
        if (source.layoutJson() == null) return;
        try {
            JsonNode layout = JSON.readTree(source.layoutJson());
            if (layout == null || !layout.isObject() || !"1".equals(source.schemaVersion())
                || !layout.path("nodes").isArray() || hasAsset(layout)) throw unavailable();
        } catch (JsonProcessingException ex) {
            throw unavailable();
        }
    }

    static boolean semanticMatches(PrintTemplateVersionRow source) {
        var actual = version(source.schemaVersion(), source.componentsJson(), source.layoutJson());
        return MessageDigest.isEqual(source.semanticSha256(), actual.semanticSha256());
    }

    private static boolean hasAsset(JsonNode node) {
        if (node.hasNonNull("fontResourceId") || node.hasNonNull("imageResourceId") || node.hasNonNull("resourceId")
            || node.hasNonNull("imageRef") || node.hasNonNull("logoRef") || node.hasNonNull("fontRef")
            || "IMAGE".equalsIgnoreCase(node.path("type").asText()) || "LOGO".equalsIgnoreCase(node.path("type").asText())) return true;
        for (var child : node) if (hasAsset(child)) return true;
        return false;
    }

    private static BusinessException unavailable() {
        return new BusinessException(90160003, "来源版本的图片或字体资源尚未核实", HttpStatus.CONFLICT);
    }
}
