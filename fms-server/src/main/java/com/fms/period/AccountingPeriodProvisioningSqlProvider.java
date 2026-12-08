package com.fms.period;

import com.fms.tenant.TenantCodeValidator;
import com.fms.tenant.TenantService;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Collectors;

/** 企业创建期间初始化只使用经验证的上下文身份及固定表后缀。 */
public final class AccountingPeriodProvisioningSqlProvider {
    private AccountingPeriodProvisioningSqlProvider() { }

    public static String insertPeriods(Map<String, Object> parameters) {
        List<?> rows = rows(parameters, "periods");
        return insert(parameters, "accounting_period",
            "id, year, month, period_name, start_date, end_date, status, carried_rule_count, enabled_rule_count, draft_voucher_count, close_epoch",
            "periods", rows.size(), "id", "year", "month", "periodName", "startDate", "endDate", "status",
            "carriedRuleCount", "enabledRuleCount", "draftVoucherCount", "closeEpoch");
    }

    public static String findPeriodByMonth(Map<String, Object> parameters) {
        return """
            SELECT id, year, month, period_name, start_date, end_date, status,
                   carried_rule_count, enabled_rule_count, draft_voucher_count
            FROM %s WHERE year=#{year} AND month=#{month}
            """.formatted(table(parameters, "accounting_period"));
    }

    public static String insertRules(Map<String, Object> parameters) {
        List<?> rows = rows(parameters, "rules");
        return insert(parameters, "accounting_period_rule",
            "rule_code, rule_name, source_scope, target_subject_code, direction, frequency, carry_forward_voucher_mode, enabled, system_preset",
            "rules", rows.size(), "ruleCode", "ruleName", "sourceScope", "targetSubjectCode", "direction",
            "frequency", "carryForwardVoucherMode", "enabled", "systemPreset");
    }

    public static String findRules(Map<String, Object> parameters) {
        return "SELECT rule_code, rule_name, source_scope, target_subject_code, direction, frequency,"
            + " carry_forward_voucher_mode, enabled, system_preset FROM "
            + table(parameters, "accounting_period_rule") + " ORDER BY rule_code";
    }

    private static String insert(Map<String, Object> parameters, String suffix, String columns,
        String collection, int size, String... fields) {
        String tuples = IntStream.range(0, size)
            .mapToObj(index -> "(" + bindings(collection, index, fields) + ")")
            .collect(Collectors.joining(", "));
        return "INSERT INTO " + table(parameters, suffix) + " (" + columns + ") VALUES " + tuples;
    }

    private static String bindings(String collection, int index, String... fields) {
        return java.util.Arrays.stream(fields)
            .map(field -> "#{" + collection + "[" + index + "]." + field + jdbcType(field) + "}")
            .collect(Collectors.joining(", "));
    }

    private static String jdbcType(String field) {
        return switch (field) {
            case "id", "ruleCode", "targetSubjectCode", "periodId" ->
                ",jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler";
            case "year", "month", "carriedRuleCount", "enabledRuleCount", "draftVoucherCount" -> ",jdbcType=INTEGER";
            case "closeEpoch" -> ",jdbcType=BIGINT";
            case "startDate", "endDate" -> ",jdbcType=DATE";
            case "enabled", "systemPreset" -> ",jdbcType=BOOLEAN";
            default -> ",jdbcType=VARCHAR";
        };
    }

    private static List<?> rows(Map<String, Object> parameters, String name) {
        if (parameters == null || !(parameters.get(name) instanceof List<?> rows) || rows.isEmpty()) {
            throw invalid();
        }
        return rows;
    }

    private static String table(Map<String, Object> parameters, String suffix) {
        if (parameters == null || !(parameters.get("context") instanceof TenantService.ProvisioningContext context)) {
            throw invalid();
        }
        String tenantCode = context.tenantCode();
        context.requireTenantCode(tenantCode);
        TenantCodeValidator.requireValid(tenantCode);
        return "`" + tenantCode.toLowerCase(Locale.ROOT) + "_" + suffix + "`";
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("企业期间初始化 SQL 参数不符合约束");
    }
}
