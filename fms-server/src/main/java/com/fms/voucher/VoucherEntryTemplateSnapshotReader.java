package com.fms.voucher;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.auth.CurrentTenantEffectivePermissionsReader.ActionGrant;
import com.fms.auth.CurrentTenantFieldPermissionReader;
import com.fms.common.exception.BusinessException;
import com.fms.role.DataScope;
import com.fms.security.PermissionService;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessAction;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import java.util.HashSet;
import java.util.Set;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** 正式快照中的冻结模板正文只由本企实际凭证及当前模板权限共同放行。 */
@Service
public class VoucherEntryTemplateSnapshotReader {
    private final VoucherEntryTemplateSnapshotMapper snapshots;
    private final VoucherService vouchers;
    private final PermissionService permissions;
    private final TenantTableRouteService routes;
    private final CurrentTenantFieldPermissionReader fields;
    private final SqlSessionTemplate sessions;

    public VoucherEntryTemplateSnapshotReader(VoucherEntryTemplateSnapshotMapper snapshots, VoucherService vouchers,
        PermissionService permissions, TenantTableRouteService routes, CurrentTenantFieldPermissionReader fields,
        SqlSessionTemplate sessions) {
        this.snapshots = snapshots;
        this.vouchers = vouchers;
        this.permissions = permissions;
        this.routes = routes;
        this.fields = fields;
        this.sessions = sessions;
    }

    public String sourceKind(VoucherBusinessScope scope, long voucherId) {
        return snapshots.sourceKind(scope, voucherId);
    }

    public ObjectNode read(String tenantCode, long voucherId) {
        permissions.require("voucher:view");
        permissions.require("voucher_template:view");
        VoucherEntryTemplateSnapshotMapper.SnapshotRow row;
        try (var scope = routes.currentVoucherBusiness(tenantCode, VoucherBusinessAction.VOUCHER_VIEW)) {
            vouchers.requireSnapshotVoucherVisible(scope, voucherId);
            row = snapshots.entrySnapshot(scope, voucherId);
            scope.requireViewFieldSession(sessions);
        }
        if (row == null || !"ENTRY".equals(row.sourceKind) || !Integer.valueOf(1).equals(row.withoutBusinessSource)) {
            throw missing();
        }
        try (var scope = routes.currentVoucherBusiness(tenantCode, VoucherBusinessAction.ENTRY_TEMPLATE_READ)) {
            var facts = fields.readCurrentEntryTemplateFieldFacts(scope, sessions);
            long viewer = permissions.currentPrincipal().userId();
            var result = VoucherEntryTemplateSnapshotMapper.JSON.createObjectNode();
            result.put("templateSourceKind", "ENTRY");
            result.put("voucherId", Long.toString(voucherId));
            result.put("templateId", row.templateId != null && row.templateId > 0 ? row.templateId.toString() : null);
            result.put("templateName", row.templateName);
            result.putNull("templateVersionNo");
            var projected = result.putArray("applications");
            var history = VoucherEntryTemplateSnapshotMapper.knownHistoryForRead(row);
            if (history != null) {
                for (var application : history.required("applications")) {
                    var roles = applicableRoles(facts.grant(), viewer, application.path("templateCreatorUserId").textValue());
                    ObjectNode item = ((ObjectNode) application).deepCopy();
                    item.retain("templateId", "templateVersionNo", "historyId", "templateName", "appliedAt", "versionBody");
                    ObjectNode version = (ObjectNode) item.required("versionBody");
                    version.retain("templateVersionNo", "template", "sourcePreset");
                    ObjectNode definition = (ObjectNode) version.required("template");
                    retainDefinition(definition);
                    if (version.get("sourcePreset") instanceof ObjectNode source) {
                        retainScalars(source, "owner", "recordType", "templateId", "versionNo");
                    }
                    VoucherService.projectEntryTemplateAmounts(definition, roles, facts.rules());
                    projected.add(item);
                }
                result.set("templateVersionNo", projected.get(projected.size() - 1).required("templateVersionNo"));
            } else {
                applicableRoles(facts.grant(), viewer, null);
            }
            scope.requireFieldReadSession(sessions, VoucherBusinessAction.ENTRY_TEMPLATE_READ);
            return result;
        }
    }

    private static Set<Long> applicableRoles(ActionGrant grant, long viewer, String owner) {
        Set<Long> roles = new HashSet<>();
        for (var role : grant.grantingRoles()) {
            if (role.roleId() == null || role.roleId() <= 0 || !role.enabled()
                || !role.permissions().contains(grant.permission())) throw missing();
            if (role.dataScope() == DataScope.ALL
                || (role.dataScope() == DataScope.SELF && Long.toString(viewer).equals(owner))) {
                roles.add(role.roleId());
            } else if (role.dataScope() != DataScope.SELF) throw missing();
        }
        if (roles.isEmpty()) throw missing();
        return roles;
    }

    private static void retainDefinition(ObjectNode template) {
        template.retain("templateId", "year", "versionCode", "templateName", "entries");
        requireScalars(template, "templateId", "year", "versionCode", "templateName");
        for (JsonNode node : template.required("entries")) {
            ObjectNode line = object(node);
            line.retain("lineNo", "subjectCode", "subjectName", "summary", "direction", "amount", "auxiliaries", "combinations");
            requireScalars(line, "lineNo", "subjectCode", "subjectName", "summary", "direction", "amount");
            for (var auxiliary : elements(line, "auxiliaries")) {
                retainScalars(object(auxiliary), "dimCode", "dimName", "valueCode", "valueName");
            }
            for (var group : elements(line, "combinations")) {
                object(group).retain("debit", "credit", "items");
                requireScalars(group, "debit", "credit");
                for (var item : elements(group, "items")) retainScalars(object(item), "dimTypeId", "valueId");
            }
        }
    }

    private static Iterable<JsonNode> elements(JsonNode parent, String field) {
        var value = parent.path(field);
        if (value.isMissingNode() || value.isNull()) return java.util.List.of();
        if (!value.isArray()) throw missing();
        return value;
    }

    private static ObjectNode object(JsonNode source) {
        if (source instanceof ObjectNode object) return object;
        throw missing();
    }

    private static void retainScalars(ObjectNode node, String... names) {
        node.retain(names);
        requireScalars(node, names);
    }

    private static void requireScalars(JsonNode node, String... names) {
        for (String name : names) if (node.path(name).isContainerNode()) throw missing();
    }

    private static BusinessException missing() {
        return new BusinessException(4403, "未找到凭证生成快照", HttpStatus.NOT_FOUND);
    }
}
