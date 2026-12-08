package com.fms.external;

import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.common.exception.BusinessException;
import org.springframework.http.HttpStatus;
import com.fms.external.ExternalSystemOperationReceipts.Action;

final class ExternalIntegrationSystemModels {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> SCOPE_ORDER = List.of("document:write", "document:status:read");

    record Command(Action action, String commandRequestId, Long id, Long expectedRowVersion, String name,
                   String sourceCode, List<String> scopes) {
        static Command parse(Action action, Long id, JsonNode body) {
            Set<String> fields = switch (action) {
                case CREATE -> Set.of("commandRequestId", "name", "sourceCode", "scopes");
                case EDIT -> Set.of("commandRequestId", "expectedRowVersion", "name", "scopes");
                case ENABLE, DISABLE -> Set.of("commandRequestId", "expectedRowVersion");
            };
            if (body == null || !body.isObject() || body.size() != fields.size()
                || !fields.stream().allMatch(body::hasNonNull)) throw bad("请求字段不符合来源操作要求");
            String key = body.path("commandRequestId").textValue();
            try {
                requireSourceCode(key);
            } catch (IllegalArgumentException invalid) {
                throw bad("原命令标识须为1至128个合法码点，且不能全为空白");
            }
            Long expected = action == Action.CREATE ? null : decimal(body.path("expectedRowVersion").textValue(), false);
            String name = body.path("name").textValue();
            String source = body.path("sourceCode").textValue();
            try {
                if (fields.contains("name")) nameBytes(name);
                if (action == Action.CREATE) requireSourceCode(source);
            } catch (IllegalArgumentException invalid) {
                throw bad(invalid.getMessage());
            }
            return new Command(action, key, id, expected, name, source,
                fields.contains("scopes") ? ExternalIntegrationSystemModels.scopes(body.get("scopes")) : null);
        }
    }

    record SystemView(String id, String name, String sourceCode, String status, List<String> scopes, String rowVersion,
                      LocalDateTime createdAt, LocalDateTime updatedAt, List<String> allowedActions,
                      List<String> blockingReasons, String recentAccessSummary) { }
    record Page(List<SystemView> items, long total, int page, int pageSize, LocalDateTime asOf) { }
    record Outcome(String systemId, String rowVersion, boolean changed, List<String> allowedActions,
                   List<String> blockingReasons) { }

    static long decimal(String value, boolean positive) {
        if (value == null || !value.matches("0|[1-9][0-9]{0,18}")) throw bad("身份或行版本应为规范十进制字符串");
        try {
            long number = Long.parseLong(value);
            if (positive && number == 0) throw bad("来源ID须为正数");
            return number;
        } catch (NumberFormatException overflow) {
            throw bad("身份或行版本超出有效范围");
        }
    }

    static String readText(byte[] bytes) {
        if (bytes == null) throw new IllegalStateException("来源字段缺失");
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException invalid) {
            throw new IllegalStateException("来源字段含无效UTF-8", invalid);
        }
    }

    static List<String> scopes(JsonNode input) {
        if (input == null || !input.isArray()) throw bad("来源范围须为数组");
        List<String> found = new ArrayList<>();
        for (var entry : input) {
            if (!entry.isTextual() || !SCOPE_ORDER.contains(entry.textValue()) || found.contains(entry.textValue())) {
                throw bad("来源范围含重复或未登记值");
            }
            found.add(entry.textValue());
        }
        return SCOPE_ORDER.stream().filter(found::contains).toList();
    }

    static List<String> readScopes(String json) {
        try {
            var stored = JSON.readTree(json);
            if (stored == null || !stored.isObject() || stored.size() != 2 || !stored.path("version").isIntegralNumber()
                    || !java.math.BigInteger.ONE.equals(stored.path("version").bigIntegerValue())) {
                throw new IllegalStateException("来源范围结构版本无效");
            }
            return scopes(stored.get("values"));
        } catch (java.io.IOException | BusinessException invalid) {
            throw new IllegalStateException("无法核实来源范围", invalid);
        }
    }

    static String scopesJson(List<String> scopes) {
        var stored = JSON.createObjectNode().put("version", 1);
        var values = stored.putArray("values");
        scopes.forEach(values::add);
        return stored.toString();
    }

    static BusinessException bad(String message) {
        return new BusinessException(400, message, HttpStatus.BAD_REQUEST);
    }
    // 来源标识不得全为空白，合法内容保持原样。
    static String requireSourceCode(String sourceCode) {
        // U+0085 是空白，但不包含在 Java 的两类空白判断中。
        if (sourceCode == null || sourceCode.isEmpty() || sourceCode.codePointCount(0, sourceCode.length()) > 128
                || sourceCode.codePoints().allMatch(cp -> Character.isWhitespace(cp) || Character.isSpaceChar(cp) || cp == 0x85)) {
            throw new IllegalArgumentException("来源标识为空、全为空白或超过 128 个码点");
        }
        if (hasUnpairedSurrogate(sourceCode)) {
            throw new IllegalArgumentException("来源标识含无效 Unicode 字符");
        }
        return sourceCode;
    }

    static byte[] sourceCodeBytes(String sourceCode) {
        return requireSourceCode(sourceCode).getBytes(StandardCharsets.UTF_8);
    }

    // 此处只核名称编码容量，其他输入语义由正式合同确定。
    static byte[] nameBytes(String name) {
        if (name == null || name.isEmpty() || name.codePointCount(0, name.length()) > 200) {
            throw new IllegalArgumentException("名称须为 1 至 200 个码点");
        }
        if (hasUnpairedSurrogate(name)) {
            throw new IllegalArgumentException("名称含无效 Unicode 字符");
        }
        return name.getBytes(StandardCharsets.UTF_8);
    }

    private static boolean hasUnpairedSurrogate(String value) {
        return value.codePoints().anyMatch(cp -> cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE);
    }
}
