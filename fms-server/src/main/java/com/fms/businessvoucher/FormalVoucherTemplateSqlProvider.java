package com.fms.businessvoucher;

import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantService.ProvisioningContext;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import java.util.Map;

public final class FormalVoucherTemplateSqlProvider {
    static final BusinessTableAccess TEMPLATE_READ = BusinessTableAccess.select("voucher_template");
    static final BusinessTableAccess TEMPLATE_INSERT = BusinessTableAccess.insert("voucher_template");
    static final BusinessTableAccess TEMPLATE_UPDATE = BusinessTableAccess.update("voucher_template");
    static final BusinessTableAccess CHANGE_READ = BusinessTableAccess.select("voucher_template_change_log");
    static final BusinessTableAccess CHANGE_INSERT = BusinessTableAccess.insert("voucher_template_change_log");
    static final BusinessTableAccess TYPE_READ = BusinessTableAccess.select("voucher_type");

    private static final String FORMAL_TEMPLATE = "BINARY template_type = BINARY 'FORMAL_BUSINESS'";
    private static final String VERSION_VALUE = "JSON_EXTRACT(c.after_content, '$.templateVersionNo')";
    private static final String REQUEST_KEY_VALUE = "JSON_EXTRACT(c.after_content, '$.requestKey')";
    private static final String ADOPTION = "CAST(c.operation_type AS BINARY) = BINARY 'FORMAL_ADOPT'";
    private static final String VERSION_CHANGE = " AND (" + ADOPTION
        + " OR CAST(c.operation_type AS BINARY) = BINARY 'FORMAL_UPDATE')";

    private FormalVoucherTemplateSqlProvider() {}

    public static String selectCurrent(Map<String, Object> parameters) {
        return selectTemplates(parameters) + " ORDER BY id";
    }

    public static String selectTemplate(Map<String, Object> parameters) {
        return selectTemplates(parameters) + " AND id = #{templateId}";
    }

    public static String insertTemplate(Map<String, Object> parameters) {
        String table = table(parameters, TEMPLATE_INSERT);
        return "INSERT INTO " + table + " (template_name, template_type, business_module, business_type, "
            + "match_condition, subject_mapping, subject_direction_mapping, dimension_mapping, "
            + "status, is_default, auto_generate_on_save, archived, created_at, updated_at) VALUES "
            + "(#{row.templateName}, 'FORMAL_BUSINESS', #{row.businessModule}, #{row.businessType}, "
            + "NULL, NULL, NULL, NULL, #{row.status}, 0, 0, #{row.archived}, #{row.createdAt}, #{row.updatedAt})";
    }

    public static String updateTemplate(Map<String, Object> parameters) {
        String table = table(parameters, TEMPLATE_UPDATE);
        return "UPDATE " + table + " SET template_name = #{row.templateName}, business_module = #{row.businessModule}, "
            + "business_type = #{row.businessType}, updated_at = #{row.updatedAt} WHERE id = #{row.id} AND "
            + FORMAL_TEMPLATE;
    }

    public static String selectLatest(Map<String, Object> parameters) {
        return selectHistory(parameters) + " AND c.template_id = #{templateId}" + VERSION_CHANGE
            + " ORDER BY c.id DESC LIMIT 1";
    }

    public static String selectVersion(Map<String, Object> parameters) {
        return selectHistory(parameters) + " AND c.template_id = #{templateId}" + VERSION_CHANGE
            + " AND JSON_TYPE(" + VERSION_VALUE + ") = 'STRING'"
            + " AND CAST(JSON_UNQUOTE(" + VERSION_VALUE + ") AS BINARY) = CAST(#{versionNo} AS BINARY)";
    }

    public static String selectAdoptions(Map<String, Object> parameters) {
        return selectHistory(parameters) + " AND " + ADOPTION + " AND c.operator_user_id = #{operatorUserId}"
            + " AND JSON_TYPE(" + REQUEST_KEY_VALUE + ") = 'STRING'"
            + " AND CAST(JSON_UNQUOTE(" + REQUEST_KEY_VALUE + ") AS BINARY) = CAST(#{requestKey} AS BINARY)"
            + " ORDER BY c.id";
    }

    public static String selectEnabledTypeForPeriod(Map<String, Object> parameters) {
        return "SELECT type_code FROM " + table(parameters, TYPE_READ)
            + " WHERE enabled = 1 AND BINARY type_code = BINARY #{typeCode} LIMIT 2";
    }

    public static String selectSameSourceCurrent(Map<String, Object> parameters) {
        // 先限定每个企业主档的有效末版，再匹配来源，避免采用已被编辑替换的旧版。
        String changes = table(parameters, CHANGE_READ);
        return selectHistory(parameters, ", t.template_name AS templateName, t.business_module AS businessModule, "
            + "t.business_type AS businessType")
            + " AND t.status = 1 AND t.archived = 0"
            + " AND c.id = (SELECT h.id FROM " + changes + " h WHERE h.template_id = t.id"
            + " AND h.template_source_kind = 'MAPPING'"
            + " AND CAST(h.operation_type AS BINARY) IN (BINARY 'FORMAL_ADOPT', BINARY 'FORMAL_UPDATE')"
            + " ORDER BY h.id DESC LIMIT 1)"
            + sameSourceField("presetId") + sameSourceField("sourceVersionNo") + sameSourceField("sourceRevision")
            + " ORDER BY t.id";
    }

    private static String sameSourceField(String field) {
        String value = "JSON_EXTRACT(c.after_content, '$.sourcePreset." + field + "')";
        return " AND JSON_TYPE(" + value + ") = 'STRING'"
            + " AND CAST(JSON_UNQUOTE(" + value + ") AS BINARY) = CAST(#{source." + field + "} AS BINARY)";
    }

    public static String insertChange(Map<String, Object> parameters) {
        String changes = table(parameters, CHANGE_INSERT);
        String templates = table(parameters, TEMPLATE_READ);
        String operation = parameters.containsKey("context") || parameters.containsKey("periodScope")
            ? " AND CAST(#{row.operationType} AS BINARY) = BINARY 'FORMAL_ADOPT'"
            : " AND CAST(#{row.operationType} AS BINARY) IN (BINARY 'FORMAL_ADOPT', BINARY 'FORMAL_UPDATE')";
        return "INSERT INTO " + changes + " (template_source_kind, template_id, operation_type, before_content, "
            + "after_content, operator_user_id, operator_username, occurred_at) "
            + "SELECT 'MAPPING', id, #{row.operationType}, CAST(#{row.beforeContentJson} AS JSON), "
            + "CAST(#{row.afterContentJson} AS JSON), #{row.operatorUserId}, #{row.operatorUsername}, #{row.occurredAt} "
            + "FROM " + templates + " WHERE id = #{row.templateId} AND " + FORMAL_TEMPLATE + operation;
    }

    public static String selectChange(Map<String, Object> parameters) {
        return selectHistory(parameters) + " AND c.template_id = #{templateId} AND c.id = #{changeId}";
    }

    private static String selectTemplates(Map<String, Object> parameters) {
        return "SELECT id, template_name AS templateName, business_module AS businessModule, "
            + "business_type AS businessType, status, archived, created_at AS createdAt, updated_at AS updatedAt "
            + "FROM " + table(parameters, TEMPLATE_READ) + " WHERE " + FORMAL_TEMPLATE;
    }

    private static String selectHistory(Map<String, Object> parameters) {
        return selectHistory(parameters, "");
    }

    private static String selectHistory(Map<String, Object> parameters, String templateColumns) {
        String changes = table(parameters, CHANGE_READ);
        String templates = table(parameters, TEMPLATE_READ);
        return "SELECT c.id, c.template_id AS templateId, c.operation_type AS operationType, "
            + "c.before_content AS beforeContentJson, c.after_content AS afterContentJson, "
            + "c.operator_user_id AS operatorUserId, c.operator_username AS operatorUsername, "
            + "c.occurred_at AS occurredAt" + templateColumns + " FROM " + changes + " c JOIN " + templates + " t ON t.id = c.template_id "
            + "WHERE c.template_source_kind = 'MAPPING' AND " + FORMAL_TEMPLATE;
    }

    private static String table(Map<String, Object> parameters, BusinessTableAccess access) {
        if (parameters.containsKey("context")) {
            var context = ProvisioningContext.requireForMapper((ProvisioningContext) parameters.get("context"));
            if (TEMPLATE_READ.equals(access) || TEMPLATE_INSERT.equals(access)) {
                return "`" + context.getFormalVoucherTemplateInitializationTable() + "`";
            }
            if (CHANGE_READ.equals(access) || CHANGE_INSERT.equals(access)) {
                return "`" + context.getFormalVoucherTemplateChangeInitializationTable() + "`";
            }
            throw new TenantLifecycleFenceException("业务凭证模板初始化只允许读取和新增固定表记录");
        }
        if (parameters.containsKey("periodScope")) {
            var scope = (PeriodBusinessScope) parameters.get("periodScope");
            return "`" + scope.getTable(access) + "`";
        }
        VoucherBusinessScope scope = (VoucherBusinessScope) parameters.get("scope");
        return "`" + scope.getTable(access) + "`";
    }
}
