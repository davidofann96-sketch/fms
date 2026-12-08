package com.fms.auxiliary;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.role.DataScope;
import com.fms.security.PermissionService;
import com.fms.tenant.PlatformCreationArchivePrefetcher;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTransactionWriteLock;
import java.util.HashSet;
import java.util.Set;
import java.util.function.BiFunction;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AuxiliaryRuleOperationResultService {
    private static final Set<String> RULE_RESULT_FIELDS = Set.of("id", "changed", "status", "expectedState");
    private static final Set<String> RULE_DELETE_RESULT_FIELDS = Set.of("id");
    private static final Set<String> RULE_BATCH_RESULT_FIELDS = Set.of(
        "inputCount", "successCount", "failedCount", "unknownCount", "items");
    private static final Set<String> RULE_COPY_ITEM_FIELDS = Set.of(
        "rowNumber", "sourceRuleId", "id", "changed", "status", "expectedState");
    private static final Set<String> RULE_STATUS_ITEM_FIELDS = Set.of(
        "rowNumber", "id", "changed", "status", "expectedState");

    private final AuxiliaryRuleOperationReceipts receipts;
    private final PlatformCreationArchivePrefetcher archives;
    private final TenantTableRouteService routes;
    private final TenantTransactionWriteLock writeLock;
    private final PermissionService permissions;
    private final SqlSessionTemplate sessions;
    private final TransactionTemplate transaction;

    public AuxiliaryRuleOperationResultService(AuxiliaryRuleOperationReceipts receipts,
        PlatformCreationArchivePrefetcher archives, TenantTableRouteService routes, TenantTransactionWriteLock writeLock,
        PermissionService permissions, SqlSessionTemplate sessions, PlatformTransactionManager transactionManager) {
        this.receipts = receipts;
        this.archives = archives;
        this.routes = routes;
        this.writeLock = writeLock;
        this.permissions = permissions;
        this.sessions = sessions;
        transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    AuxiliaryRuleOperationReceipt.Outcome result(AuxiliaryRuleOperationReceipts.Action action, String operationId) {
        requireOutsideTransaction();
        try {
            var source = transaction.execute(status -> receipts.source(action, operationId));
            if (source == null) return AuxiliaryRuleOperationReceipt.Outcome.unknown(operationId);

            var archive = archives.prefetchAuxiliaryRuleOperation(source);
            return transaction.execute(status -> {
                var route = routes.currentExclusiveWrite();
                writeLock.lock(route.getTenantCode());
                var proof = receipts.locked(source, route, sessions);
                if (action == AuxiliaryRuleOperationReceipts.Action.RULE_TEMPLATE_APPLY && !hasFullRuleScope(source)) {
                    return AuxiliaryRuleOperationReceipt.Outcome.unknown(operationId);
                }
                var receipt = proof.lookup(archive);
                if (receipt == null) return AuxiliaryRuleOperationReceipt.Outcome.unknown(operationId);
                var outcome = projectReceipt(source, receipt, false);
                proof.requireCurrent(sessions, source);
                return outcome;
            });
        } catch (TenantLifecycleFenceException | DataAccessException unavailable) {
            return AuxiliaryRuleOperationReceipt.Outcome.unknown(operationId);
        }
    }

    AuxiliaryRuleOperationReceipt.Outcome executeRuleMutation(AuxiliaryRuleOperationReceipts.Action action,
        String operationId, String requestSha256, AuxiliaryManagementAccessService management,
        BiFunction<AuxiliaryManagementAccessService.Access, AuxiliaryRuleOperationReceipts.Locked,
            AuxiliaryRuleOperationReceipt.Outcome> write) {
        return executeRuleMutation(action, operationId, requestSha256, null, management, write);
    }

    AuxiliaryRuleOperationReceipt.Outcome executeRuleMutation(AuxiliaryRuleOperationReceipts.Action action,
        String operationId, String requestSha256, String requestedTenantCode, AuxiliaryManagementAccessService management,
        BiFunction<AuxiliaryManagementAccessService.Access, AuxiliaryRuleOperationReceipts.Locked,
            AuxiliaryRuleOperationReceipt.Outcome> write) {
        requireOutsideTransaction();
        AuxiliaryRuleOperationReceipts.Source source;
        try {
            source = transaction.execute(status -> receipts.source(action, operationId));
        } catch (TenantLifecycleFenceException | DataAccessException | TransactionException unavailable) {
            return AuxiliaryRuleOperationReceipt.Outcome.unknown(operationId);
        }
        if (source == null) return AuxiliaryRuleOperationReceipt.Outcome.unknown(operationId);
        if (requestedTenantCode != null && !requestedTenantCode.equals(source.tenantCode())) {
            throw new TenantLifecycleFenceException("辅助请求企业与当前可信企业不一致");
        }

        try {
            var archive = archives.prefetchAuxiliaryRuleOperation(source);
            return transaction.execute(status -> {
                try (var access = switch (action) {
                    case GROUP_CREATE -> management.forGroupCreate();
                    case GROUP_RENAME -> management.forGroupRename();
                    case RULE_CREATE -> management.forRuleCreate();
                    case RULE_EDIT -> management.forRuleEdit();
                    case RULE_COPY -> management.forRuleCopy();
                    case RULE_TEMPLATE_APPLY -> management.forRuleApply();
                    case RULE_STATUS -> management.forRuleStatus();
                    case RULE_DELETE -> management.forRuleDelete();
                    default -> throw new IllegalArgumentException("辅助规则写入动作无效");
                }) {
                    var proof = access.lockRuleMutationReceipt(receipts, source, sessions);
                    if (!hasFullRuleScope(source)) return AuxiliaryRuleOperationReceipt.Outcome.unknown(operationId);
                    var receipt = proof.lookup(archive);
                    if (receipt == null) {
                        var outcome = write.apply(access, proof);
                        proof.requireCurrent(sessions, source);
                        if (!hasFullRuleScope(source)) throw new TenantLifecycleFenceException("辅助规则写入范围已变化");
                        return outcome;
                    }
                    receipt.requireSameRequest(requestSha256);
                    var outcome = projectReceipt(source, receipt, true);
                    proof.requireCurrent(sessions, source);
                    return outcome;
                }
            });
        } catch (TenantLifecycleFenceException | DataAccessException | TransactionException unavailable) {
            return AuxiliaryRuleOperationReceipt.Outcome.unknown(operationId);
        }
    }

    private static void requireOutsideTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new TenantLifecycleFenceException("辅助规则收据归档预取须在主事务外执行");
        }
    }

    private AuxiliaryRuleOperationReceipt.Outcome projectReceipt(AuxiliaryRuleOperationReceipts.Source source,
        AuxiliaryRuleOperationReceipt receipt, boolean exactRequestReplay) {
        if (source.action().isGroup()) {
            if (!hasFullRuleScope(source)) throw new TenantLifecycleFenceException("分组操作收据缺少原范围");
            return receipt.project((targets, result) -> projectGroupResult(source, targets, result, exactRequestReplay));
        }
        var outcome = receipt.project((targets, result) -> projectRuleResult(source, targets, result));
        if (source.action() == AuxiliaryRuleOperationReceipts.Action.RULE_COPY && !"COMMITTED".equals(outcome.status())) {
            throw new TenantLifecycleFenceException("辅助规则复制收据的提交状态无法核实");
        }
        if (source.action() == AuxiliaryRuleOperationReceipts.Action.RULE_DELETE && !"COMMITTED".equals(outcome.status())) {
            throw new TenantLifecycleFenceException("辅助规则删除收据的提交状态无法核实");
        }
        if (source.action() == AuxiliaryRuleOperationReceipts.Action.RULE_STATUS) {
            String expected = hasRuleStatusChange(outcome.result()) ? "COMMITTED" : "NO_CHANGE";
            if (!expected.equals(outcome.status())) {
                throw new TenantLifecycleFenceException("辅助规则启停收据的提交状态无法核实");
            }
        }
        return outcome;
    }

    private static ObjectNode projectGroupResult(AuxiliaryRuleOperationReceipts.Source source, ArrayNode targets,
        ObjectNode result, boolean exactRequestReplay) {
        String id = result.path("id").textValue();
        var parent = result.path("parentGroupId");
        var target = targets.path(0);
        if (targets.size() != 1 || target.size() != 2 || !"GROUP".equals(target.path("kind").textValue())
            || !isRuleId(id) || !id.equals(target.path("id").textValue()) || result.size() != 7
            || !source.tenantCode().equals(result.path("tenantCode").textValue())
            || !nonblankText(result.path("dimCode")) || !nonblankText(result.path("groupName"))
            || !parent.isNull() && !isRuleId(parent.textValue()) || !result.path("sortOrder").isInt()
            || !nonblankText(result.path("updatedAt"))) return null;
        if (exactRequestReplay) return result;
        // 独立回查只展示已经提交的原组身份，不代替当前组及字段读取权限。
        return result.objectNode().put("id", id);
    }

    private static boolean nonblankText(JsonNode node) { return node.isTextual() && !node.textValue().isBlank(); }

    private ObjectNode projectRuleResult(AuxiliaryRuleOperationReceipts.Source source, ArrayNode targets,
        ObjectNode result) {
        if (!hasFullRuleScope(source)) return null;

        // 当前规则结果仅核原企业规则主键及操作元数据，其他对象/字段须有各自的授权与投影。
        var ruleIds = new HashSet<String>();
        for (var target : targets) {
            var id = target.path("id").textValue();
            if (target.size() != 2 || !"RULE".equals(target.path("kind").textValue()) || !isRuleId(id)
                || !ruleIds.add(id)) return null;
        }
        if (source.action() == AuxiliaryRuleOperationReceipts.Action.RULE_COPY) {
            return projectRuleCopyResult(ruleIds, result);
        }
        if (source.action() == AuxiliaryRuleOperationReceipts.Action.RULE_TEMPLATE_APPLY) {
            // 收据已校验整组目标与冻结来源。当前动作的全量范围覆盖本企业全部原目标。
            return result;
        }
        if (source.action() == AuxiliaryRuleOperationReceipts.Action.RULE_STATUS) {
            return projectRuleStatusResult(targets, result);
        }
        var id = result.path("id").textValue();
        if (source.action() == AuxiliaryRuleOperationReceipts.Action.RULE_DELETE) {
            return hasExactFields(result, RULE_DELETE_RESULT_FIELDS) && ruleIds.size() == 1 && ruleIds.contains(id)
                ? result : null;
        }
        if (id == null || ruleIds.size() != 1 || !ruleIds.contains(id)
            || !result.path("changed").isBoolean() || !result.path("status").isTextual()
            || !AuxiliaryRuleListQuery.STATUSES.contains(result.path("status").textValue())
            || !result.path("expectedState").asText("").matches("[0-9a-f]{64}")) return null;
        result.retain(RULE_RESULT_FIELDS);
        return result;
    }

    private static ObjectNode projectRuleCopyResult(Set<String> ruleIds, ObjectNode result) {
        if (!hasExactFields(result, RULE_BATCH_RESULT_FIELDS)) return null;
        var input = result.path("inputCount");
        var items = result.path("items");
        if (!input.isIntegralNumber() || !input.canConvertToInt() || input.intValue() <= 0 || !items.isArray()) return null;
        int count = input.intValue();
        if (!isIntValue(result.path("successCount"), count) || !isIntValue(result.path("failedCount"), 0)
            || !isIntValue(result.path("unknownCount"), 0) || items.size() != count) return null;

        var visible = JsonNodeFactory.instance.objectNode().put("inputCount", count).put("successCount", count)
            .put("failedCount", 0).put("unknownCount", 0);
        var visibleItems = visible.putArray("items");
        for (int index = 0; index < count; index++) {
            var item = items.get(index);
            String sourceId = item.path("sourceRuleId").textValue();
            String targetId = item.path("id").textValue();
            String expectedState = item.path("expectedState").textValue();
            int rowNumber = index + 1;
            if (!hasExactFields(item, RULE_COPY_ITEM_FIELDS) || !isIntValue(item.path("rowNumber"), rowNumber)
                || !item.path("changed").booleanValue() || !"草稿".equals(item.path("status").textValue())
                || expectedState == null || !expectedState.matches("[0-9a-f]{64}")
                || !ruleIds.remove(sourceId) || !ruleIds.remove(targetId)) return null;
            visibleItems.addObject().put("rowNumber", rowNumber).put("sourceRuleId", sourceId).put("id", targetId)
                .put("changed", true).put("status", "草稿").put("expectedState", expectedState);
        }
        return ruleIds.isEmpty() ? visible : null;
    }

    private static ObjectNode projectRuleStatusResult(ArrayNode targets, ObjectNode result) {
        int count = targets.size();
        if (hasExactFields(result, RULE_RESULT_FIELDS)) {
            return count == 1 && matchesStatusResult(targets.get(0), result) ? result : null;
        }
        var items = result.path("items");
        if (!hasExactFields(result, RULE_BATCH_RESULT_FIELDS) || count == 0 || !items.isArray() || items.size() != count
            || !isIntValue(result.path("inputCount"), count) || !isIntValue(result.path("successCount"), count)
            || !isIntValue(result.path("failedCount"), 0) || !isIntValue(result.path("unknownCount"), 0)) return null;

        var desired = items.get(0).path("status");
        for (int index = 0; index < count; index++) {
            var item = items.get(index);
            if (!hasExactFields(item, RULE_STATUS_ITEM_FIELDS) || !isIntValue(item.path("rowNumber"), index + 1)
                || !matchesStatusResult(targets.get(index), item) || !desired.equals(item.path("status"))) return null;
        }
        return result;
    }

    private static boolean matchesStatusResult(JsonNode target, JsonNode result) {
        String status = result.path("status").textValue();
        String expectedState = result.path("expectedState").textValue();
        return target.path("id").textValue().equals(result.path("id").textValue())
            && result.path("changed").isBoolean() && ("启用".equals(status) || "停用".equals(status))
            && expectedState != null && expectedState.matches("[0-9a-f]{64}");
    }

    private static boolean hasRuleStatusChange(ObjectNode result) {
        var items = result.get("items");
        if (items == null) return result.path("changed").booleanValue();
        for (var item : items) {
            if (item.path("changed").booleanValue()) return true;
        }
        return false;
    }

    private static boolean hasExactFields(JsonNode node, Set<String> fields) {
        return node.isObject() && node.size() == fields.size() && fields.stream().allMatch(node::has);
    }

    private static boolean isIntValue(JsonNode node, int expected) {
        return node.isIntegralNumber() && node.canConvertToInt() && node.intValue() == expected;
    }

    private boolean hasFullRuleScope(AuxiliaryRuleOperationReceipts.Source source) {
        var action = source.action();
        var grant = permissions.currentHomeFacts(source.tenantCode()).forAction(action.permission());
        boolean fullScope = grant.filter(value -> value.dataScope() == DataScope.ALL).isPresent();
        if (grant.isEmpty() || !fullScope && (action == AuxiliaryRuleOperationReceipts.Action.RULE_STATUS
            || action == AuxiliaryRuleOperationReceipts.Action.RULE_DELETE
            || action == AuxiliaryRuleOperationReceipts.Action.RULE_TEMPLATE_APPLY
            || action.isGroup())) {
            permissions.denyCurrentHomeAction(source.tenantCode(), action.permission());
        }
        return fullScope;
    }

    private static boolean isRuleId(String id) {
        if (id == null || !id.matches("[1-9][0-9]{0,18}")) return false;
        try {
            Long.parseLong(id);
            return true;
        } catch (NumberFormatException invalid) {
            return false;
        }
    }
}
