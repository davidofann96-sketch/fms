package com.fms.audit;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.tenant.TenantCodeValidator;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Objects;

/**
 * 企业新审计的不可变事件行。
 *
 * <p>企业编码与名称只是事件快照；此行不授予路由或跨企业访问能力。
 * 操作前后事实由后续固定用途生产者构造，禁止序列化整个认证用户对象。</p>
 */
public record TenantAuditEventRow(
    Long eventId,
    String tenantCode,
    String tenantName,
    String actorKind,
    Long operatorUserId,
    String operatorUsername,
    String operatorRealName,
    String clientIp,
    String moduleCode,
    String actionType,
    String targetType,
    String targetCode,
    String changeSummary,
    String beforeSnapshot,
    String afterSnapshot,
    Integer crossTenant,
    String sourceTenantCode,
    String occurredAtIso
) {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final byte[] EXTERNAL_VOUCHER_CREATION =
        "voucher.external.creation.v1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] EXTERNAL_VOUCHER_REVERSAL =
        "voucher.external.red-reversal.v1".getBytes(StandardCharsets.US_ASCII);

    public TenantAuditEventRow {
        if (("SYSTEM_TASK".equals(actorKind) || "EXTERNAL_API".equals(actorKind))
            && (!Integer.valueOf(0).equals(crossTenant) || sourceTenantCode != null)) {
            throw new IllegalArgumentException("系统或外部主体审计来源字段无效");
        }
        requirePositive(eventId, "事件ID");
        TenantCodeValidator.requireValid(tenantCode);
        requireText(tenantName, 128, "企业名称");
        if (!"USER".equals(actorKind) && !"PLATFORM_USER".equals(actorKind)
            && !"EXTERNAL_API".equals(actorKind)
            && !"SYSTEM_TASK".equals(actorKind)) {
            throw new IllegalArgumentException("审计主体类型未核实");
        }
        if ("SYSTEM_TASK".equals(actorKind)) {
            if (!"system".equals(operatorUsername) || operatorUserId != null
                || operatorRealName != null || clientIp != null) {
                throw new IllegalArgumentException("系统任务审计主体必须使用固定system名称且不伪造用户身份");
            }
        } else if ("EXTERNAL_API".equals(actorKind)) {
            requireText(operatorUsername, 1024, "外部凭证主体标识");
            if (!operatorUsername.matches("external:[1-9][0-9]*")
                || operatorUserId != null || operatorRealName != null) {
                throw new IllegalArgumentException("外部凭证主体必须使用正凭证ID且不得伪造内部用户");
            }
            requireText(clientIp, 128, "可信连接地址");
        } else {
            requirePositive(operatorUserId, "操作者用户ID");
            requireText(operatorUsername, 1024, "操作者用户名");
            if ("USER".equals(actorKind)) {
                requireText(operatorRealName, 1024, "操作者姓名");
            } else if (operatorRealName != null && !StandardCharsets.UTF_8.newEncoder().canEncode(operatorRealName)) {
                throw new IllegalArgumentException("平台操作者姓名不是合法UTF-8");
            }
            requireText(clientIp, 128, "可信连接地址");
        }
        requireText(moduleCode, 64, "模块编码");
        requireText(actionType, 32, "动作编码");
        requireText(targetType, 64, "对象类型");
        requireText(targetCode, 160, "对象编码");
        requireText(changeSummary, 1024, "操作摘要");
        requireJsonObject(beforeSnapshot);
        requireJsonObject(afterSnapshot);
        if (crossTenant == null || (crossTenant != 0 && crossTenant != 1)) {
            throw new IllegalArgumentException("跨企业标志只能为0或1");
        }
        if (crossTenant == 0) {
            if (sourceTenantCode != null) {
                throw new IllegalArgumentException("普通企业事件的来源企业必须为NULL");
            }
        } else {
            TenantCodeValidator.requireValid(sourceTenantCode);
            if (tenantCode.equalsIgnoreCase(sourceTenantCode)) {
                throw new IllegalArgumentException("跨企业事件必须保存不同企业的来源事实");
            }
        }
        requireText(occurredAtIso, 20, "实际事件时刻");
        try {
            if (occurredAtIso.length() != 20 || !Instant.parse(occurredAtIso).toString().equals(occurredAtIso)) {
                throw new IllegalArgumentException("实际事件时刻必须为标准秒UTC文本");
            }
        } catch (DateTimeParseException invalid) {
            throw new IllegalArgumentException("实际事件时刻必须为合法秒UTC文本");
        }
    }

    private static void requirePositive(Long value, String field) {
        if (value == null || value <= 0) {
            throw new IllegalArgumentException(field + "必须为正数");
        }
    }

    private static void requireText(String value, int maximumCharacters, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + "不能为空白");
        }
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(value)
            || value.codePointCount(0, value.length()) > maximumCharacters) {
            throw new IllegalArgumentException(field + "不符合UTF-8或物理字段范围");
        }
    }

    public static void requireJsonObject(String value) {
        parseJsonObject(value);
    }

    private static JsonNode parseJsonObject(String value) {
        if (value == null || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
            throw new IllegalArgumentException("审计快照必须为有效UTF-8对象JSON");
        }
        try {
            JsonNode node = JSON.readTree(value);
            if (node == null || !node.isObject() || !hasValidUnicode(node)) {
                throw new IllegalArgumentException("审计快照必须为严格对象JSON");
            }
            return node;
        } catch (JsonProcessingException invalid) {
            // 不携带解析器原异常，避免错误日志带出人员资料或快照原文。
            throw new IllegalArgumentException("审计快照必须为严格对象JSON");
        }
    }

    /** 按源键找到的在线审计原行，保留NULL及来源组件原字节。 */
    public record StoredEvent(Long eventId, Integer eventSchemaVersion, String tenantCode, String tenantName, String actorKind,
        Long operatorUserId, String operatorUsername, String operatorRealName, String clientIp, String moduleCode,
        String actionType, String targetType, String targetCode, String changeSummary, String beforeSnapshot,
        String afterSnapshot, Integer crossTenant, String sourceTenantCode, String occurredAtIso, byte[] sourceNamespace,
        byte[] sourceEventKey, Integer sourceSubeventPresent, byte[] sourceSubeventKey, byte[] sourceIdentityHash,
        LocalDateTime createTime) {
        boolean sameFacts(TenantAuditEventRow expected) {
            return Integer.valueOf(1).equals(eventSchemaVersion)
                && Objects.equals(tenantCode, expected.tenantCode()) && Objects.equals(tenantName, expected.tenantName())
                && Objects.equals(actorKind, expected.actorKind()) && Objects.equals(operatorUserId, expected.operatorUserId())
                && Objects.equals(operatorUsername, expected.operatorUsername())
                && Objects.equals(operatorRealName, expected.operatorRealName()) && Objects.equals(clientIp, expected.clientIp())
                && Objects.equals(moduleCode, expected.moduleCode()) && Objects.equals(actionType, expected.actionType())
                && Objects.equals(targetType, expected.targetType()) && Objects.equals(targetCode, expected.targetCode())
                && Objects.equals(changeSummary, expected.changeSummary()) && Objects.equals(crossTenant, expected.crossTenant())
                && Objects.equals(sourceTenantCode, expected.sourceTenantCode()) && Objects.equals(occurredAtIso, expected.occurredAtIso())
                && parseJsonObject(beforeSnapshot).equals(parseJsonObject(expected.beforeSnapshot()))
                && sameAfterFacts(expected);
        }

        private boolean sameAfterFacts(TenantAuditEventRow expected) {
            JsonNode stored = parseJsonObject(afterSnapshot);
            JsonNode proposed = parseJsonObject(expected.afterSnapshot());
            if ("07".equals(moduleCode) && "VOUCHER".equals(targetType)
                && (Arrays.equals(sourceNamespace, EXTERNAL_VOUCHER_CREATION)
                    || Arrays.equals(sourceNamespace, EXTERNAL_VOUCHER_REVERSAL))) {
                if (!(stored.get("source") instanceof ObjectNode originalSource)
                    || !(proposed.get("source") instanceof ObjectNode proposedSource)
                    || !validRequestId(originalSource) || !validRequestId(proposedSource)) return false;
                // 请求标识保存在首次审计中，重试时只比较稳定的业务事实。
                originalSource.remove("requestId");
                proposedSource.remove("requestId");
            }
            return stored.equals(proposed);
        }

        private static boolean validRequestId(ObjectNode source) {
            JsonNode value = source.path("requestId");
            return value.isTextual() && !value.textValue().isBlank();
        }

        @Override public String toString() { return "StoredEvent[审计事实不回显]"; }
    }

    private static boolean hasValidUnicode(JsonNode node) {
        if (node.isTextual()) {
            return StandardCharsets.UTF_8.newEncoder().canEncode(node.textValue());
        }
        if (node.isObject()) {
            var fields = node.fields();
            while (fields.hasNext()) {
                var field = fields.next();
                if (!StandardCharsets.UTF_8.newEncoder().canEncode(field.getKey())
                    || !hasValidUnicode(field.getValue())) return false;
            }
        } else if (node.isArray()) {
            for (JsonNode item : node) {
                if (!hasValidUnicode(item)) return false;
            }
        }
        return true;
    }

    @Override
    public String toString() {
        return "TenantAuditEventRow[审计事实不回显]";
    }
}
