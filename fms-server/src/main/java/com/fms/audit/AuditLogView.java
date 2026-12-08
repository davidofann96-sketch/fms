package com.fms.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.common.exception.BusinessException;
import java.time.DateTimeException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.util.MultiValueMap;

/** 正式审计查询的输入与展示。筛选和导出共用模块名称和实际字段。 */
final class AuditLogView {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final String[][] MODULES = {
        {"多租户/企业管理", "01", "tenant"}, {"用户权限", "02", "auth", "user", "role"},
        {"企业微信登录", "03", "wecom"}, {"会计科目", "04", "subject"},
        {"辅助核算维度", "05", "auxiliary"}, {"期初余额", "06", "initial_balance"},
        {"凭证管理", "07", "voucher"}, {"会计期间", "08", "period"},
        {"账簿管理", "09", "general_ledger", "ledger"}, {"财务报表", "10", "financial_report", "report"},
        {"固定资产", "11", "fixed_asset", "asset"}, {"出纳资金", "12", "fund", "funds"},
        {"跨企业授权", "13", "cross_tenant_auth", "cross_auth"}, {"通知管理", "14", "notification", "notice"},
        {"审计日志", "15", "audit_log", "auditLog"}, {"打印模板", "16", "print_template"},
        {"外部接入", "17", "external"}
    };
    private static final Map<String,String> ACTIONS = Map.of("QUERY","查询","DETAIL","查看详情","EXPORT","导出",
        "CREATE","新建","UPDATE","修改","DELETE","删除","AUTH_LOGIN_SUCCESS","登录成功",
        "AUTH_LOGIN_FAILURE","登录失败","AUTH_LOGOUT","登出");
    static final Set<String> FILTERS = Set.of("from","to","userId","module","action","ip","keyword","operator");

    private AuditLogView() { }

    static String moduleName(String code) {
        for (var module : MODULES) for (String alias : module) if (alias.equals(code)) return module[0];
        return code;
    }

    static List<String> moduleAliases(String query) {
        var aliases = new ArrayList<String>();
        if (query.isEmpty()) return aliases;
        for (var module : MODULES) {
            if (List.of(module).contains(query) || module[0].contains(query)) aliases.addAll(List.of(module));
        }
        return aliases;
    }

    static List<String> actionAliases(String query) {
        if (query.isEmpty()) return List.of();
        return ACTIONS.entrySet().stream().filter(e -> e.getValue().contains(query)).map(Map.Entry::getKey).toList();
    }

    static String actionName(String action) { return ACTIONS.getOrDefault(action, action); }

    static PageRequest request(MultiValueMap<String,String> parameters) {
        Map<String,String> filters = new LinkedHashMap<>();
        parameters.forEach((name, values) -> {
            if (values.size() != 1 || values.get(0) == null) throw invalid();
            if (FILTERS.contains(name)) filters.put(name, values.get(0));
            else if (!"page".equals(name) && !"pageSize".equals(name)) throw invalid();
        });
        return new PageRequest(integer(parameters.getFirst("page"),1,Integer.MAX_VALUE),
            integer(parameters.getFirst("pageSize"),20,200), filters(filters));
    }

    static AuditLogQuery filters(Map<String,String> values) {
        if (!FILTERS.containsAll(values.keySet()) || values.values().stream()
            .anyMatch(v -> v == null || v.codePoints().anyMatch(Character::isISOControl))) throw invalid();
        try {
            var from = values.containsKey("from") ? OffsetDateTime.parse(values.get("from")).toInstant() : null;
            var to = values.containsKey("to") ? OffsetDateTime.parse(values.get("to")).toInstant() : null;
            if ((from == null) != (to == null) || (from != null && from.isAfter(to))) throw invalid();
            Long user = values.containsKey("userId") ? positive(values.get("userId")) : null;
            return new AuditLogQuery(null, null, values.get("operator"), values.get("module"), values.get("action"),
                values.get("keyword"), user, values.getOrDefault("ip",""), from, to);
        } catch (DateTimeException invalidDate) { throw invalid(); }
    }

    private static long positive(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,18}")) throw invalid();
        try { return Long.parseLong(value); } catch (NumberFormatException overflow) { throw invalid(); }
    }

    private static int integer(String raw, int fallback, int maximum) {
        if (raw == null) return fallback;
        long number = positive(raw);
        if (number > maximum) throw invalid();
        return (int)number;
    }

    static BusinessException invalid() {
        return new BusinessException(90150001, "审计查询参数无效", HttpStatus.BAD_REQUEST);
    }

    static Map<String,Object> row(AuditEvent event, boolean detail, boolean showIp, boolean platform) {
        var data = new LinkedHashMap<String,Object>();
        data.put("eventRef",event.eventRef());
        data.put("occurredAt",event.occurredAtIso());
        data.put("moduleCode",event.moduleCode());
        data.put("moduleName",moduleName(event.moduleCode()));
        data.put("actionCode",event.action());
        data.put("actionName",actionName(event.action()));
        data.put("targetSummary",event.changeSummary());
        data.put("targetType",event.targetType());
        data.put("targetCode",event.targetCode());
        data.put("actorDisplay",event.operator());
        data.put("crossTenant",event.crossTenant());
        var facts = event.readFacts();
        if (facts != null && showIp) data.put("ip",facts.ip());
        if (platform && facts != null) data.put("tenantName",facts.tenantName());
        if (event.crossTenant()) data.put("sourceTenantCode",event.sourceTenantCode());
        if (facts != null && facts.archiveBatchId() != null) data.put("archiveBatchId", facts.archiveBatchId());
        if (detail) {
            data.put("eventSchemaVersion",event.eventSchemaVersion());
            if (facts != null) {
                data.put("actorKind",facts.actorKind());
                data.put("actorId",facts.userId() == null ? null : facts.userId().toString());
            }
            var before = snapshot(event.beforeSnapshot());
            var after = snapshot(event.afterSnapshot());
            if (before != null) data.put("before",before);
            if (after != null) data.put("after",after);
            // 只提升原受权投影中明示的历史引用，不以当前账号、对象或读取请求代填。
            for (String name : List.of("initiatorRef","executorRef","requestRef","resultRef","businessNo")) {
                if (after != null && after.has(name)) data.put(name,after.get(name));
                else if (before != null && before.has(name)) data.put(name,before.get(name));
            }
            var labels = new LinkedHashMap<String,String>();
            if (before != null) before.fieldNames().forEachRemaining(name -> labels.put(name,fieldName(name)));
            if (after != null) after.fieldNames().forEachRemaining(name -> labels.put(name,fieldName(name)));
            data.put("fieldLabels",labels);
        }
        return data;
    }

    private static String fieldName(String key) {
        return switch (key) {
            case "tenantCode" -> "企业编码";
            case "tenantName" -> "企业名称";
            case "enabled" -> "是否启用";
            case "deleted" -> "是否删除";
            case "locked" -> "是否锁定";
            case "loginFailCount" -> "登录失败次数";
            case "session_revoked" -> "会话已撤销";
            case "authorizationId" -> "授权编号";
            case "result" -> "操作结果";
            case "rangeType" -> "范围类型";
            case "scope" -> "作用域";
            case "status" -> "状态";
            case "revision" -> "修订";
            case "operationId" -> "原请求编号";
            case "initiatorRef" -> "原发起主体";
            case "executorRef" -> "实际执行主体";
            case "requestRef" -> "请求引用";
            case "resultRef" -> "结果引用";
            case "businessNo" -> "业务编号";
            case "voucherId" -> "凭证标识";
            case "accountId" -> "资金账户编号";
            case "accountType" -> "资金账户类型";
            case "accountNameChanged" -> "账户名称已变更";
            case "bankDetailsChanged" -> "银行资料已变更";
            case "subjectCode" -> "会计科目编码";
            case "currencyCode" -> "币种编码";
            case "methodId" -> "结算方式编号";
            case "methodName" -> "结算方式名称";
            case "systemPreset" -> "是否系统预置";
            case "exists" -> "是否存在";
            case "restricted" -> "字段受限";
            default -> key;
        };
    }

    static void requireSnapshots(AuditEvent event) {
        snapshot(event.beforeSnapshot());
        snapshot(event.afterSnapshot());
    }

    private static JsonNode snapshot(String text) {
        if (text == null) return null;
        try {
            JsonNode node = JSON.readTree(text);
            if (node != null && (node.isObject() || node.isNull())) return node;
        } catch (java.io.IOException invalid) { /* 无法解释的旧格式不伪造为空对象。 */ }
        throw new BusinessException(90150005, "历史快照格式无法完整解释", HttpStatus.SERVICE_UNAVAILABLE);
    }

    record PageRequest(int page, int pageSize, AuditLogQuery filters) { }
    record Page(List<Map<String,Object>> records, String total, int page, int pageSize, boolean complete, boolean ipFilterAllowed) { }
}
