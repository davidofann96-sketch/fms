package com.fms.printtemplate;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** 企业打印模板十项原始存储事实；完整性校验不替代业务动作、来源及迁移核验。 */
record PrintTemplatePersistenceRow(
    Long id,
    byte[] templateCodeBytes,
    String templateName,
    byte[] voucherTypeBytes,
    String source,
    Integer defaultTemplate,
    Integer enabled,
    byte[] sourceTemplateCodeBytes,
    String componentsJson,
    String layoutJson,
    Long revision, Long currentVersionId, Long currentVersionNo,
    String sourceDomain, Long sourceTemplateId, Long sourceVersionId
) {
    PrintTemplatePersistenceRow(Long id, byte[] templateCodeBytes, String templateName, byte[] voucherTypeBytes,
        String source, Integer defaultTemplate, Integer enabled, byte[] sourceTemplateCodeBytes,
        String componentsJson, String layoutJson) {
        this(id, templateCodeBytes, templateName, voucherTypeBytes, source, defaultTemplate, enabled,
            sourceTemplateCodeBytes, componentsJson, layoutJson, 1L, null, null, null, null, null);
    }

    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .enable(DeserializationFeature.USE_BIG_INTEGER_FOR_INTS);

    PrintTemplatePersistenceRow {
        templateCodeBytes = copy(templateCodeBytes);
        voucherTypeBytes = copy(voucherTypeBytes);
        sourceTemplateCodeBytes = copy(sourceTemplateCodeBytes);
    }

    @Override public byte[] templateCodeBytes() { return copy(templateCodeBytes); }
    @Override public byte[] voucherTypeBytes() { return copy(voucherTypeBytes); }
    @Override public byte[] sourceTemplateCodeBytes() { return copy(sourceTemplateCodeBytes); }
    @Override public String toString() { return "企业打印模板存储事实"; }

    String templateCode() { return decode(templateCodeBytes); }
    String voucherType() { return decode(voucherTypeBytes); }
    String sourceTemplateCode() { return decode(sourceTemplateCodeBytes); }

    List<String> components() {
        if (componentsJson == null) return null;
        try {
            return JSON.readValue(componentsJson, new TypeReference<>() { });
        } catch (IOException exception) {
            throw invalid();
        }
    }

    PrintTemplatePersistenceRow checked() {
        if (id == null || id <= 0 || !flag(defaultTemplate) || !flag(enabled)) throw invalid();
        if (revision == null || revision <= 0 || (currentVersionId == null) != (currentVersionNo == null)
            || currentVersionId != null && (currentVersionId <= 0 || currentVersionNo <= 0)) throw invalid();
        if (sourceDomain == null) {
            if (sourceTemplateId != null || sourceVersionId != null) throw invalid();
        } else if (!List.of("PLATFORM", "ENTERPRISE").contains(sourceDomain) || sourceTemplateId == null
            || sourceTemplateId <= 0 || sourceVersionId == null || sourceVersionId <= 0) throw invalid();
        identifier(templateCodeBytes, 256, true);
        identifier(voucherTypeBytes, 64, true);
        identifier(sourceTemplateCodeBytes, 256, false);
        if (templateName != null) utf8(templateName);
        if (source != null) utf8(source);
        json(componentsJson, true);
        json(layoutJson, false);
        return this;
    }

    static byte[] encodeTemplateCode(String templateCode) {
        if (templateCode == null || templateCode.isBlank()) throw invalid();
        ByteBuffer encoded = utf8(templateCode);
        if (encoded.remaining() > 256) throw invalid();
        byte[] result = new byte[encoded.remaining()];
        encoded.get(result);
        return result;
    }

    private static byte[] copy(byte[] value) {
        return value == null ? null : value.clone();
    }

    private static boolean flag(Integer value) {
        return value != null && (value == 0 || value == 1);
    }

    private static void identifier(byte[] value, int capacity, boolean required) {
        if (value == null) {
            if (required) throw invalid();
            return;
        }
        if (value.length > capacity) throw invalid();
        String decoded = decode(value);
        if (required && decoded.isBlank()) throw invalid();
    }

    private static String decode(byte[] value) {
        if (value == null) return null;
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(value)).toString();
        } catch (CharacterCodingException exception) {
            throw invalid();
        }
    }

    private static ByteBuffer utf8(String value) {
        try {
            return StandardCharsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .encode(CharBuffer.wrap(value));
        } catch (CharacterCodingException exception) {
            throw invalid();
        }
    }

    private static void json(String value, boolean components) {
        if (value == null) return;
        utf8(value);
        try {
            JsonNode tree = JSON.readTree(value);
            if (tree == null || tree.isMissingNode() || (components && !tree.isArray())) throw invalid();
            if (components) {
                for (JsonNode item : tree) if (!item.isTextual()) throw invalid();
            }
            jsonUnicode(tree);
        } catch (IOException exception) {
            // 解析异常可能包含原始载荷，不向调用方传播。
            throw invalid();
        }
    }

    private static void jsonUnicode(JsonNode node) {
        if (node.isTextual()) utf8(node.textValue());
        if (node.isObject()) node.fieldNames().forEachRemaining(PrintTemplatePersistenceRow::utf8);
        if (node.isContainerNode()) node.forEach(PrintTemplatePersistenceRow::jsonUnicode);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("打印模板存储事实不符合身份、字节容量或完整性约束");
    }
}
