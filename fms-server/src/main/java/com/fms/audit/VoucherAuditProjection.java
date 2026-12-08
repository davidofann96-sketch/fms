package com.fms.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.auth.CurrentTenantEffectivePermissionsReader;
import com.fms.auth.CurrentTenantFieldPermissionReader;
import com.fms.auth.FieldAccessLevel;
import com.fms.auth.RoleFieldPermissionPolicy;
import com.fms.role.DataScope;
import com.fms.security.JwtUserPrincipal;
import com.fms.voucher.VoucherAuditFieldCatalog;
import com.fms.voucher.VoucherSelectedExportReceipts;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

/** 凭证审计的字段投影只消费当前动作、对象范围及字段规则的交集。 */
@Service
final class VoucherAuditProjection {
    private static final ObjectMapper JSON = new ObjectMapper(
        new JsonFactory().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION))
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final String RESTRICTED_SNAPSHOT = "{\"restricted\":true}";
    private final CurrentTenantEffectivePermissionsReader permissions;
    private final CurrentTenantFieldPermissionReader fields;
    private final SqlSessionTemplate sessions;

    VoucherAuditProjection(CurrentTenantEffectivePermissionsReader permissions,
        CurrentTenantFieldPermissionReader fields, SqlSessionTemplate sessions) {
        this.permissions = Objects.requireNonNull(permissions);
        this.fields = Objects.requireNonNull(fields);
        this.sessions = Objects.requireNonNull(sessions);
    }

    List<AuditEvent> project(List<AuditEvent> events, boolean crossTenant) {
        if (events.stream().noneMatch(VoucherAuditProjection::isVoucher)) return events;
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal)
            || principal.isCrossTenant() != crossTenant) throw new IllegalStateException("凭证审计投影主体无效");
        var roles = crossTenant ? null : permissions.readCurrentPrintHomePermissions(sessions);
        if (!crossTenant && (!Objects.equals(roles.userId(), principal.userId())
            || !Objects.equals(roles.homeTenantCode(), principal.homeTenantCode()))) {
            throw new IllegalStateException("凭证审计投影主体与角色不一致");
        }
        Map<FieldKey, FieldAccessLevel> levels = new HashMap<>();
        List<AuditEvent> result = new ArrayList<>(events.size());
        for (AuditEvent event : events) {
            if (!isVoucher(event)) {
                result.add(event);
                continue;
            }
            if (!Integer.valueOf(1).equals(event.eventSchemaVersion())) {
                result.add(event.withSnapshots(RESTRICTED_SNAPSHOT, RESTRICTED_SNAPSHOT));
                continue;
            }
            String before = projectSnapshot(event, event.beforeSnapshot(), false, roles, principal, levels);
            String after = projectSnapshot(event, event.afterSnapshot(), true, roles, principal, levels);
            result.add(event.withSnapshots(before, after));
        }
        if (!crossTenant && !roles.equals(permissions.readCurrentPrintHomePermissions(sessions))) {
            throw new IllegalStateException("凭证审计投影期间角色权限已变化");
        }
        return List.copyOf(result);
    }

    private String projectSnapshot(AuditEvent event, String original, boolean after,
        CurrentTenantEffectivePermissionsReader.CurrentHomePermissions roles, JwtUserPrincipal principal,
        Map<FieldKey, FieldAccessLevel> levels) {
        JsonNode parsed;
        try {
            parsed = JSON.readTree(original);
        } catch (JsonProcessingException | IllegalArgumentException invalid) {
            if (original != null && original.stripLeading().startsWith("{")) {
                throw new IllegalStateException("凭证审计快照无法解析");
            }
            return RESTRICTED_SNAPSHOT;
        }
        if (!(parsed instanceof ObjectNode source)) return RESTRICTED_SNAPSHOT;
        if (VoucherSelectedExportReceipts.AUDIT_ACTION.equals(event.action())) {
            return selectedExportAudit(event, source, after, roles);
        }
        if (!"voucher_audit_v1".equals(source.path("format").asText())) {
            source = normalizeLegacyExternal(event, source);
            if (source == null) return RESTRICTED_SNAPSHOT;
        }
        if (!source.path("exists").isBoolean() || !source.path("fields").isObject()) {
            throw new IllegalStateException("凭证审计快照字段无效");
        }
        String ownerResource = source.path("resource").asText();
        boolean voucher = VoucherAuditFieldCatalog.VOUCHER.equals(ownerResource);
        boolean template = VoucherAuditFieldCatalog.TEMPLATE.equals(ownerResource);
        if (!voucher && !template || voucher && !Set.of("VOUCHER", "凭证").contains(event.targetType())
            || template && !"VOUCHER_TEMPLATE".equals(event.targetType())) {
            throw new IllegalStateException("凭证审计资源与目标类型不一致");
        }
        ObjectNode result = JSON.createObjectNode();
        result.put("exists", source.path("exists").booleanValue());
        if (!source.path("exists").booleanValue()) return result.toString();
        String idField = voucher ? "voucherId" : "templateId";
        String target = source.path(idField).asText();
        positiveId(target);
        boolean eventTarget = target.equals(event.targetCode());
        boolean originalReversal = voucher && "CREATE".equals(event.action())
            && "红字冲销".equals(event.changeSummary());
        if (after && (originalReversal ? eventTarget : !eventTarget)
            || !after && originalReversal && !eventTarget) {
            throw new IllegalStateException("凭证审计快照与目标对象不一致");
        }
        if (eventTarget) result.put(idField, target);
        if (after && source.path("source").isObject()) {
            JsonNode metadata = source.path("source");
            String kind = metadata.path("kind").asText();
            if (!Set.of("EXTERNAL_API", "INTERNAL_EXTERNAL_RECOVERY").contains(kind)) {
                throw new IllegalStateException("外部凭证审计来源类型无效");
            }
            ObjectNode visible = result.putObject("source");
            visible.put("kind", kind);
            if (metadata.path("requestId").isTextual()) visible.put("requestId", metadata.path("requestId").asText());
        }
        if (!source.has("creatorUserId")) throw new IllegalStateException("凭证审计归属事实缺失");
        String creator = source.path("creatorUserId").isNull() ? null : source.path("creatorUserId").asText();
        if (creator != null) positiveId(creator);
        if (!hasRecordedFields(source, voucher)) return result.toString();
        String action = VoucherAuditFieldCatalog.readAction(ownerResource);
        if (principal.isCrossTenant()) return result.toString();
        var grant = roles.forAction(action).orElse(null);
        if (grant == null) return result.toString();
        boolean own = creator != null && creator.equals(Long.toString(principal.userId()));
        Set<Long> allowedRoleIds = new TreeSet<>();
        for (var role : grant.grantingRoles()) {
            if (role.roleId() == null || role.roleId() <= 0 || !role.enabled()
                || !role.permissions().contains(action) || role.dataScope() == null) {
                throw new IllegalStateException("凭证审计动作角色事实无效");
            }
            if (role.dataScope() == DataScope.ALL) allowedRoleIds.add(role.roleId());
            else if (role.dataScope() == DataScope.SELF) {
                if (creator == null) throw new IllegalStateException("凭证审计目标创建人未知，无法确认本人范围");
                if (own) allowedRoleIds.add(role.roleId());
            } else throw new IllegalStateException("凭证审计目标数据范围无效");
        }
        if (allowedRoleIds.isEmpty()) return result.toString();
        if (!eventTarget) result.put(idField, target);
        ObjectNode projected = result.putObject("fields");
        ObjectNode labels = JSON.createObjectNode();
        var groups = source.path("fields").fields();
        while (groups.hasNext()) {
            var group = groups.next();
            String resource = group.getKey();
            if (!(group.getValue() instanceof ObjectNode values)
                || voucher && !Set.of(VoucherAuditFieldCatalog.VOUCHER, VoucherAuditFieldCatalog.ENTRY).contains(resource)
                || template && !Set.of(VoucherAuditFieldCatalog.TEMPLATE, VoucherAuditFieldCatalog.TEMPLATE_LINE).contains(resource)) {
                throw new IllegalStateException("凭证审计字段资源不匹配");
            }
            ensureLevels(grant, resource, values.fieldNames(), allowedRoleIds, levels);
            FieldAccessLevel totals = FieldAccessLevel.EDIT;
            if (VoucherAuditFieldCatalog.VOUCHER.equals(resource) && (values.has("totalDebit") || values.has("totalCredit"))) {
                // 审计快照可能只记录一侧变化，合计仍会暴露另一侧或分录金额。
                totals = totalAccess(grant, allowedRoleIds, levels);
            }
            ObjectNode filtered = JSON.createObjectNode();
            ObjectNode fieldLabels = JSON.createObjectNode();
            var entries = values.fields();
            while (entries.hasNext()) {
                var field = entries.next();
                if (!VoucherAuditFieldCatalog.configurableSensitiveFields(resource).contains(field.getKey())) {
                    filtered.set(field.getKey(), field.getValue());
                    fieldLabels.put(field.getKey(), VoucherAuditFieldCatalog.label(resource, field.getKey()));
                    continue;
                }
                FieldAccessLevel level = levels.get(new FieldKey(grant.permission(), resource, field.getKey(), allowedRoleIds));
                if (level == null) throw new IllegalStateException("凭证审计敏感字段规则未取得");
                if (VoucherAuditFieldCatalog.VOUCHER.equals(resource)
                    && ("totalDebit".equals(field.getKey()) || "totalCredit".equals(field.getKey()))) level = totals;
                if (level.canReadPlain() || level == FieldAccessLevel.MASKED && field.getValue().isNull()) {
                    filtered.set(field.getKey(), field.getValue());
                } else if (level == FieldAccessLevel.MASKED) filtered.put(field.getKey(), "***");
                if (level.canReadPlain() || level == FieldAccessLevel.MASKED) {
                    fieldLabels.put(field.getKey(), VoucherAuditFieldCatalog.label(resource, field.getKey()));
                }
            }
            if (filtered.size() != 0) {
                projected.set(resource, filtered);
                labels.set(resource, fieldLabels);
            }
        }
        if (labels.size() != 0) result.set("fieldLabels", labels);
        return result.toString();
    }

    private void ensureLevels(CurrentTenantEffectivePermissionsReader.ActionGrant grant,
        String resource, Iterator<String> names, Set<Long> roleIds, Map<FieldKey, FieldAccessLevel> levels) {
        Set<String> requested = new TreeSet<>();
        while (names.hasNext()) {
            String field = names.next();
            if (!VoucherAuditFieldCatalog.fields(resource).contains(field)) {
                throw new IllegalStateException("凭证审计字段未登记");
            }
            if (VoucherAuditFieldCatalog.configurableSensitiveFields(resource).contains(field)
                && !levels.containsKey(new FieldKey(grant.permission(), resource, field, roleIds))) requested.add(field);
        }
        if (requested.isEmpty()) return;
        var facts = fields.readCurrentHomeFieldFacts(grant.permission(), resource, requested, sessions);
        if (!grant.equals(facts.grant())) throw new IllegalStateException("凭证审计动作角色期间发生变化");
        var policy = RoleFieldPermissionPolicy.resolve(resource, roleIds, requested, facts.rules());
        for (String field : requested) {
            levels.put(new FieldKey(grant.permission(), resource, field, roleIds), policy.access(field));
        }
    }

    private FieldAccessLevel totalAccess(CurrentTenantEffectivePermissionsReader.ActionGrant grant,
        Set<Long> roleIds, Map<FieldKey, FieldAccessLevel> levels) {
        FieldAccessLevel result = FieldAccessLevel.EDIT;
        for (String resource : List.of(VoucherAuditFieldCatalog.VOUCHER, VoucherAuditFieldCatalog.ENTRY)) {
            Set<String> amounts = VoucherAuditFieldCatalog.configurableSensitiveFields(resource);
            ensureLevels(grant, resource, amounts.iterator(), roleIds, levels);
            for (String amount : amounts) {
                result = result.minimum(levels.get(new FieldKey(grant.permission(), resource, amount, roleIds)));
            }
        }
        return result;
    }

    private record FieldKey(String action, String resource, String field, Set<Long> roleIds) {
        private FieldKey { roleIds = Set.copyOf(roleIds); }
    }

    private static boolean hasRecordedFields(ObjectNode source, boolean voucher) {
        boolean present = false;
        var groups = source.path("fields").fields();
        while (groups.hasNext()) {
            var group = groups.next();
            if (!(group.getValue() instanceof ObjectNode values)
                || voucher && !Set.of(VoucherAuditFieldCatalog.VOUCHER, VoucherAuditFieldCatalog.ENTRY).contains(group.getKey())
                || !voucher && !Set.of(VoucherAuditFieldCatalog.TEMPLATE, VoucherAuditFieldCatalog.TEMPLATE_LINE).contains(group.getKey())) {
                throw new IllegalStateException("凭证审计字段资源不匹配");
            }
            present |= values.size() != 0;
        }
        return present;
    }

    /** 旧外部写者的固定主档快照仍按原值投影；历史创建人未知，不从用户名猜测。 */
    private static ObjectNode normalizeLegacyExternal(AuditEvent event, ObjectNode legacy) {
        if (!"VOUCHER".equals(event.targetType())) return null;
        if (legacy.size() == 1 && legacy.path("exists").isBoolean() && !legacy.path("exists").booleanValue()) {
            ObjectNode absent = JSON.createObjectNode();
            absent.put("format", "voucher_audit_v1");
            absent.put("resource", VoucherAuditFieldCatalog.VOUCHER);
            absent.put("exists", false);
            absent.putObject("fields");
            return absent;
        }
        if (!(legacy.path("voucher") instanceof ObjectNode voucher)) return null;
        Set<String> names = Set.of("voucherId", "year", "month", "voucherType", "internalNo", "formalNo", "status");
        if (voucher.size() != names.size()) throw new IllegalStateException("旧外部凭证审计字段不完整");
        var fieldNames = voucher.fieldNames();
        while (fieldNames.hasNext()) {
            if (!names.contains(fieldNames.next())) throw new IllegalStateException("旧外部凭证审计字段不匹配");
        }
        if (!voucher.hasNonNull("voucherId")) throw new IllegalStateException("旧外部凭证审计目标缺失");
        String id = voucher.path("voucherId").asText();
        positiveId(id);
        ObjectNode normalized = JSON.createObjectNode();
        normalized.put("format", "voucher_audit_v1");
        normalized.put("resource", VoucherAuditFieldCatalog.VOUCHER);
        normalized.put("exists", true);
        normalized.put("voucherId", id);
        normalized.putNull("creatorUserId");
        ObjectNode fields = normalized.putObject("fields").putObject(VoucherAuditFieldCatalog.VOUCHER);
        for (String name : names) {
            if (!"voucherId".equals(name) && voucher.has(name)) fields.set(name, voucher.get(name));
        }
        if (legacy.path("source").isObject()) normalized.set("source", legacy.path("source"));
        return normalized;
    }

    private static String selectedExportAudit(AuditEvent event, ObjectNode source, boolean after,
        CurrentTenantEffectivePermissionsReader.CurrentHomePermissions roles) {
        if (!after || roles == null || event.crossTenant() || !roles.homeTenantCode().equals(event.tenantCode())
            || !VoucherSelectedExportReceipts.TARGET_TYPE.equals(event.targetType())
            || !VoucherSelectedExportReceipts.TARGET_CODE.equals(event.targetCode())
            || !VoucherSelectedExportReceipts.AUDIT_ACTION.equals(event.changeSummary())
            || !roles.forAction("voucher:view").map(grant -> grant.dataScope() == DataScope.ALL).orElse(false)) {
            return RESTRICTED_SNAPSHOT;
        }
        var targets = source.path("targets");
        if (!source.path("formatVersion").isIntegralNumber() || source.path("formatVersion").intValue() != 1
            || !targets.isArray() || targets.isEmpty()) return RESTRICTED_SNAPSHOT;
        var projected = JSON.createObjectNode();
        var ids = projected.putArray("voucherIds");
        var seen = new TreeSet<Long>();
        for (var target : targets) {
            String text = target.path("voucherId").textValue();
            try {
                if (!seen.add(positiveId(text))) return RESTRICTED_SNAPSHOT;
            } catch (IllegalStateException malformed) {
                return RESTRICTED_SNAPSHOT;
            }
            ids.add(text);
        }
        return projected.put("voucherCount", seen.size()).toString();
    }

    private static boolean isVoucher(AuditEvent event) {
        return event != null && "07".equals(event.moduleCode());
    }

    private static long positiveId(String value) {
        try {
            long id = Long.parseLong(value);
            if (id > 0 && Long.toString(id).equals(value)) return id;
        } catch (NumberFormatException ignored) { }
        throw new IllegalStateException("凭证审计对象身份无效");
    }
}
