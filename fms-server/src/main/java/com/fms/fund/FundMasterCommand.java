package com.fms.fund;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantTableRouteService.FundBusinessAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;

record FundMasterCommand(Action action, long resourceId, Long expectedRevision, String requestKey, ObjectNode input,
    List<AccountStatusItem> batchItems) {
    record AccountStatusItem(long accountId, long expectedRevision) { }

    enum Action {
        ACCOUNT_CREATE(FundBusinessAction.ACCOUNT_MANAGE, "fund_account", null),
        ACCOUNT_EDIT(FundBusinessAction.ACCOUNT_MANAGE, "fund_account", "expectedAccountVersion"),
        ACCOUNT_STATUS(FundBusinessAction.ACCOUNT_MANAGE, "fund_account", "expectedAccountVersion"),
        ACCOUNT_BATCH_STATUS(FundBusinessAction.ACCOUNT_MANAGE, "fund_account", null),
        ACCOUNT_DELETE(FundBusinessAction.ACCOUNT_MANAGE, "fund_account", "expectedAccountVersion"),
        SETTLEMENT_CREATE(FundBusinessAction.SETTLEMENT_MANAGE, "settlement_method", null),
        SETTLEMENT_EDIT(FundBusinessAction.SETTLEMENT_MANAGE, "settlement_method", "expectedVersion"),
        SETTLEMENT_STATUS(FundBusinessAction.SETTLEMENT_MANAGE, "settlement_method", "expectedVersion"),
        SETTLEMENT_DELETE(FundBusinessAction.SETTLEMENT_MANAGE, "settlement_method", "expectedVersion");

        final FundBusinessAction scope;
        final String resourceType;
        final String versionField;

        Action(FundBusinessAction scope, String resourceType, String versionField) {
            this.scope = scope;
            this.resourceType = resourceType;
            this.versionField = versionField;
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    static FundMasterCommand parse(Action action, String pathId, JsonNode body) {
        if (body == null || !body.isObject()) throw invalid("资金主档请求必须是对象");
        Set<String> fields = switch (action) {
            case ACCOUNT_CREATE -> Set.of("accountName", "accountType", "bankName", "bankAccountNo", "branchInfo",
                "currencyCode", "subjectId", "enabled");
            case ACCOUNT_EDIT -> Set.of("accountName", "bankName", "branchInfo");
            case ACCOUNT_BATCH_STATUS -> Set.of("action", "items");
            case SETTLEMENT_EDIT -> Set.of("methodCode", "methodName", "reason");
            case ACCOUNT_STATUS, SETTLEMENT_STATUS -> Set.of("action", "reason");
            case ACCOUNT_DELETE, SETTLEMENT_DELETE -> Set.of("reason");
            case SETTLEMENT_CREATE -> Set.of("methodCode", "methodName", "enabled");
        };
        body.fieldNames().forEachRemaining(field -> {
            if (!"requestKey".equals(field) && !field.equals(action.versionField) && !fields.contains(field)) {
                throw invalid("资金主档请求包含未支持的字段");
            }
        });
        String key = string(body, "requestKey", true);
        try {
            FundCodeBytes.encode(key, 256);
        } catch (IllegalArgumentException invalidKey) {
            throw invalid("原请求键无效或超过存储容量");
        }
        if (action == Action.ACCOUNT_BATCH_STATUS) return parseBatchStatus(key, body);
        long id = action.versionField == null ? 0 : positive(pathId, "主档编号");
        Long revision = action.versionField == null ? null
            : positive(string(body, action.versionField, true), "预期修订");

        var input = JSON.createObjectNode();
        if (id > 0) input.put("resourceId", Long.toString(id));
        if (revision != null) input.put("expectedRevision", Long.toString(revision));
        fields.stream().sorted().forEach(field -> {
            if (!body.has(field)) return;
            if ("enabled".equals(field)) {
                if (!body.get(field).isBoolean()) throw invalid("启用状态无效");
                input.put(field, body.get(field).booleanValue());
            } else {
                String value = string(body, field, !"branchInfo".equals(field));
                input.put(field, "action".equals(field) || "bankAccountNo".equals(field) ? value : value.trim());
            }
        });
        switch (action) {
            case ACCOUNT_CREATE -> {
                string(input, "accountName", true);
                string(input, "accountType", true);
                string(input, "currencyCode", true);
                positive(string(input, "subjectId", true), "关联科目编号");
            }
            case ACCOUNT_EDIT -> requireChanges(input, "accountName", "bankName", "branchInfo");
            case SETTLEMENT_EDIT -> requireChanges(input, "methodCode", "methodName");
            case ACCOUNT_STATUS, SETTLEMENT_STATUS -> {
                if (!Set.of("ENABLE", "DISABLE").contains(input.path("action").asText())) throw invalid("启停动作无效");
                if (action == Action.SETTLEMENT_STATUS) string(input, "reason", true);
            }
            case ACCOUNT_DELETE, SETTLEMENT_DELETE -> string(input, "reason", true);
            case SETTLEMENT_CREATE -> {
                string(input, "methodCode", true);
                string(input, "methodName", true);
            }
        }
        return new FundMasterCommand(action, id, revision, key, input, List.of());
    }

    private static FundMasterCommand parseBatchStatus(String key, JsonNode body) {
        String target = string(body, "action", true);
        if (!Set.of("ENABLE", "DISABLE").contains(target)) throw invalid("批量启停动作无效");
        JsonNode submitted = body.path("items");
        if (!submitted.isArray() || submitted.isEmpty()) throw invalid("批量启停需要至少一个资金账户");

        var items = new ArrayList<AccountStatusItem>();
        var seen = new HashSet<Long>();
        var input = JSON.createObjectNode().put("action", target);
        var canonicalItems = input.putArray("items");
        for (JsonNode entry : submitted) {
            if (!entry.isObject() || entry.size() != 2) throw invalid("批量启停项须包含账户编号和预期修订");
            long id = positive(string(entry, "accountId", true), "资金账户编号");
            long revision = positive(string(entry, "expectedAccountVersion", true), "预期修订");
            if (!seen.add(id)) throw invalid("批量启停不能重复指定同一资金账户");
            items.add(new AccountStatusItem(id, revision));
            canonicalItems.addObject().put("accountId", Long.toString(id))
                .put("expectedAccountVersion", Long.toString(revision));
        }
        // 现有收据标量列关联首项，完整有序请求、结果和审计关联仍独立保存在密文中。
        var anchor = items.getFirst();
        return new FundMasterCommand(Action.ACCOUNT_BATCH_STATUS, anchor.accountId(), anchor.expectedRevision(),
            key, input, List.copyOf(items));
    }

    byte[] canonicalInput() { return input.toString().getBytes(StandardCharsets.UTF_8); }

    @Override public String toString() { return "FundMasterCommand[" + action + "]"; }

    String text(String field, String fallback) { return input.has(field) ? input.get(field).textValue() : fallback; }
    boolean enabled() { return "ENABLE".equals(text("action", "")); }

    static long positive(String value, String label) {
        if (value != null && value.matches("[1-9][0-9]{0,18}")) {
            try { return Long.parseLong(value); }
            catch (NumberFormatException overflow) { /* 统一返回参数错误。 */ }
        }
        throw invalid(label + "无效");
    }

    private static String string(JsonNode body, String field, boolean required) {
        JsonNode value = body.path(field);
        if (!value.isTextual() || (required && value.textValue().isBlank())) {
            throw invalid("资金主档字段无效：" + field);
        }
        return value.textValue();
    }

    private static void requireChanges(ObjectNode input, String... fields) {
        for (String field : fields) if (input.has(field)) return;
        throw invalid("请提供需要维护的字段");
    }

    static BusinessException invalid(String message) {
        return new BusinessException(400101, message, HttpStatus.BAD_REQUEST);
    }
}
