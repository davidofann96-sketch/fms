package com.fms.businessvoucher;

import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import java.util.Map;

/** 本类只生成四张既有模块07表的SQL；调用方不能选择表名或来源种类。 */
public final class BusinessVoucherTemplateSqlProvider {
    private static final String LEGACY_TEMPLATE = "NOT (BINARY template_type <=> BINARY 'FORMAL_BUSINESS')";

    private BusinessVoucherTemplateSqlProvider() {}

    public static String selectTemplates(Map<String, Object> parameters) {
        String table = table(parameters, "voucher_template", Operation.SELECT);
        return "SELECT id, template_name AS templateName, template_type AS templateType, "
            + "business_module AS businessModule, business_type AS businessType, "
            + "match_condition AS matchConditionJson, subject_mapping AS subjectMappingJson, "
            + "subject_direction_mapping AS subjectDirectionMappingJson, "
            + "dimension_mapping AS dimensionMappingJson, status, is_default AS isDefault, "
            + "auto_generate_on_save AS autoGenerateOnSave, archived, created_at AS createdAt, "
            + "updated_at AS updatedAt FROM `" + table + "` WHERE " + LEGACY_TEMPLATE + " ORDER BY id";
    }

    public static String selectTemplate(Map<String, Object> parameters) {
        String table = table(parameters, "voucher_template", Operation.SELECT);
        return "SELECT id, template_name AS templateName, template_type AS templateType, "
            + "business_module AS businessModule, business_type AS businessType, "
            + "match_condition AS matchConditionJson, subject_mapping AS subjectMappingJson, "
            + "subject_direction_mapping AS subjectDirectionMappingJson, "
            + "dimension_mapping AS dimensionMappingJson, status, is_default AS isDefault, "
            + "auto_generate_on_save AS autoGenerateOnSave, archived, created_at AS createdAt, "
            + "updated_at AS updatedAt FROM `" + table + "` WHERE id=#{templateId} AND " + LEGACY_TEMPLATE;
    }

    public static String insertTemplate(Map<String, Object> parameters) {
        String table = table(parameters, "voucher_template", Operation.INSERT);
        return "INSERT INTO `" + table + "` (template_name, template_type, business_module, business_type, "
            + "match_condition, subject_mapping, subject_direction_mapping, dimension_mapping, status, "
            + "is_default, auto_generate_on_save, archived, created_at, updated_at) VALUES "
            + "(#{row.templateName}, #{row.templateType}, #{row.businessModule}, #{row.businessType}, "
            + "CAST(#{row.matchConditionJson} AS JSON), CAST(#{row.subjectMappingJson} AS JSON), "
            + "CAST(#{row.subjectDirectionMappingJson} AS JSON), CAST(#{row.dimensionMappingJson} AS JSON), "
            + "#{row.status}, #{row.isDefault}, #{row.autoGenerateOnSave}, #{row.archived}, "
            + "#{row.createdAt}, #{row.updatedAt})";
    }

    public static String updateTemplate(Map<String, Object> parameters) {
        String table = table(parameters, "voucher_template", Operation.UPDATE);
        return "UPDATE `" + table + "` SET template_name=#{row.templateName}, "
            + "template_type=#{row.templateType}, business_module=#{row.businessModule}, "
            + "business_type=#{row.businessType}, match_condition=CAST(#{row.matchConditionJson} AS JSON), "
            + "subject_mapping=CAST(#{row.subjectMappingJson} AS JSON), "
            + "subject_direction_mapping=CAST(#{row.subjectDirectionMappingJson} AS JSON), "
            + "dimension_mapping=CAST(#{row.dimensionMappingJson} AS JSON), status=#{row.status}, "
            + "is_default=#{row.isDefault}, auto_generate_on_save=#{row.autoGenerateOnSave}, "
            + "archived=#{row.archived}, updated_at=#{row.updatedAt} WHERE id=#{row.id} AND " + LEGACY_TEMPLATE;
    }

    public static String insertChange(Map<String, Object> parameters) {
        String table = table(parameters, "voucher_template_change_log", Operation.INSERT);
        return "INSERT INTO `" + table + "` (template_source_kind, template_id, operation_type, "
            + "before_content, after_content, operator_user_id, operator_username, occurred_at) "
            + "VALUES ('MAPPING', #{row.templateId}, #{row.operationType}, "
            + "CAST(#{row.beforeContentJson} AS JSON), CAST(#{row.afterContentJson} AS JSON), "
            + "#{row.operatorUserId}, #{row.operatorUsername}, #{row.occurredAt})";
    }

    public static String selectChange(Map<String, Object> parameters) {
        return selectMappingChanges(parameters) + " AND id=#{changeId}";
    }

    public static String selectChanges(Map<String, Object> parameters) {
        return selectMappingChanges(parameters) + " ORDER BY id";
    }

    public static String selectLatestDefinition(Map<String, Object> parameters) {
        return selectMappingChanges(parameters)
            + " AND JSON_CONTAINS_PATH(after_content, 'one', '$.templateVersionNo') = 1 ORDER BY id DESC LIMIT 1";
    }

    private static String selectMappingChanges(Map<String, Object> parameters) {
        String table = table(parameters, "voucher_template_change_log", Operation.SELECT);
        return "SELECT id, template_id AS templateId, operation_type AS operationType, "
            + "before_content AS beforeContentJson, after_content AS afterContentJson, "
            + "operator_user_id AS operatorUserId, operator_username AS operatorUsername, "
            + "occurred_at AS occurredAt FROM `" + table + "` "
            + "WHERE template_source_kind='MAPPING' AND template_id=#{templateId}";
    }

    public static String insertSnapshot(Map<String, Object> parameters) {
        String table = table(parameters, "voucher_generation_snapshot", Operation.INSERT);
        return "INSERT INTO `" + table + "` (voucher_id, template_source_kind, template_id, template_name, "
            + "business_type, business_id, template_snapshot, business_snapshot, generation_result_json, "
            + "generated_at) VALUES (#{row.voucherId}, 'MAPPING', #{row.templateId}, #{row.templateName}, "
            + "#{row.businessType}, #{row.businessId}, CAST(#{row.templateSnapshotJson} AS JSON), "
            + "CAST(#{row.businessSnapshotJson} AS JSON), CAST(#{row.generationResultJson} AS JSON), "
            + "#{row.generatedAt})";
    }

    public static String selectSnapshotByVoucherId(Map<String, Object> parameters) {
        String table = table(parameters, "voucher_generation_snapshot", Operation.SELECT);
        return "SELECT id, voucher_id AS voucherId, template_id AS templateId, "
            + "template_name AS templateName, business_type AS businessType, business_id AS businessId, "
            + "template_snapshot AS templateSnapshotJson, business_snapshot AS businessSnapshotJson, "
            + "generation_result_json AS generationResultJson, generated_at AS generatedAt "
            + "FROM `" + table + "` WHERE template_source_kind='MAPPING' AND voucher_id=#{voucherId}";
    }

    public static String selectSnapshotsByTemplateId(Map<String, Object> parameters) {
        String table = table(parameters, "voucher_generation_snapshot", Operation.SELECT);
        return "SELECT id, voucher_id AS voucherId, template_id AS templateId, "
            + "template_name AS templateName, business_type AS businessType, business_id AS businessId, "
            + "template_snapshot AS templateSnapshotJson, business_snapshot AS businessSnapshotJson, "
            + "generation_result_json AS generationResultJson, generated_at AS generatedAt "
            + "FROM `" + table + "` WHERE template_source_kind='MAPPING' AND template_id=#{templateId} ORDER BY id";
    }

    private static String table(Map<String, Object> parameters, String logicalTable, Operation operation) {
        Object scope = parameters.get("scope");
        BusinessTableAccess access = switch (operation) {
            case SELECT -> BusinessTableAccess.select(logicalTable);
            case INSERT -> BusinessTableAccess.insert(logicalTable);
            case UPDATE -> BusinessTableAccess.update(logicalTable);
        };
        if (scope instanceof AssetBusinessScope asset) return asset.getTable(access);
        if (scope instanceof FundBusinessScope fund) return fund.getTable(access);
        if (scope instanceof VoucherBusinessScope voucher) return voucher.getTable(access);
        throw new IllegalArgumentException("业务凭证固定表作用域无效");
    }

    private enum Operation { SELECT, INSERT, UPDATE }
}
