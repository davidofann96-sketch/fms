package com.fms.tenant;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.audit.TenantBusinessAuditWriter.ActionFacts;
import com.fms.common.exception.BusinessException;
import com.fms.role.RoleActionCatalog;
import com.fms.security.JwtUserPrincipal;
import com.fms.tenant.TenantTableRouteService.BusinessWriteRoute;
import com.fms.tenant.TenantTableRouteService.ThemeSettingsScope;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TenantThemeService {
    public static final String EDIT_ACTION = RoleActionCatalog.TENANT_THEME_EDIT;
    static final String OPERATIONS_KEY = "interfaceThemeOperations";
    public record Operation(String operationId, String result, String revision, String themeId, String definitionVersion) {}

    private static final ObjectMapper JSON = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final TenantTableRouteService routes;
    private final TenantTransactionWriteLock writeLock;
    private final TenantThemeSettingsMapper settings;
    private final TenantBusinessAuditWriter audits;

    public TenantThemeService(TenantTableRouteService routes, TenantTransactionWriteLock writeLock,
        TenantThemeSettingsMapper settings, TenantBusinessAuditWriter audits) {
        this.routes = routes;
        this.writeLock = writeLock;
        this.settings = settings;
        this.audits = audits;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Operation save(String tenantCode, String requestBody) {
        requireTenant(tenantCode);
        JsonNode request;
        try { request = JSON.readTree(requestBody); }
        catch (JsonProcessingException | IllegalArgumentException invalid) { throw invalidInput(); }
        if (request == null || !request.isObject() || request.size() != 3) throw invalidInput();
        String theme = request.path("themeId").textValue();
        String expected = request.path("expectedRevision").textValue();
        if (!TenantThemeAppearance.allowed(theme)
            || !validRevision(expected)) throw invalidInput();
        String operationId = requireOperationId(request.path("operationId").textValue());

        writeLock.requireExclusiveLifecycleAvailable(tenantCode);
        BusinessWriteRoute route = routes.currentExclusiveWrite();
        if (!tenantCode.equals(route.getTenantCode())) throw forbidden();
        writeLock.lockExclusiveLifecycle(tenantCode);
        try (var scope = routes.currentThemeSave(route)) {
            String path = receiptPath(scope, operationId);
            var state = checkedState(sql(scope, () -> settings.lockState(scope, path)));
            if (state.receipt() != null) {
                Receipt recorded = parseReceipt(state.receipt(), operationId);
                scope.revalidate();
                if (!theme.equals(recorded.operation().themeId()) || !expected.equals(recorded.expectedRevision())) {
                    throw new BusinessException(1077, "同一主题请求编号已用于不同内容", HttpStatus.CONFLICT);
                }
                return recorded.operation();
            }

            TenantThemeAppearance before = appearance(scope, state);
            if (!expected.equals(before.revision())) {
                throw new BusinessException(1076, "主题设置已变化，请刷新后保存", HttpStatus.CONFLICT);
            }
            if (before.fallbackReason() != null) {
                throw new BusinessException(1078, "旧主题设置尚无可核实的保全记录，无法覆盖", HttpStatus.CONFLICT);
            }

            boolean changed = state.selection() == null || !theme.equals(before.themeId());
            TenantThemeAppearance after = before;
            if (changed) {
                String selection = JSON.createObjectNode().put("themeId", theme)
                    .put("definitionVersion", TenantThemeAppearance.DEFINITION_VERSION)
                    .put("revision", UUID.randomUUID().toString().replace("-", "")).toString();
                if (sql(scope, () -> settings.saveSelection(scope, state.selection(), selection)) != 1) {
                    throw TenantThemeAppearance.unavailable();
                }
                after = appearance(scope, checkedState(sql(scope, () -> settings.selectState(scope, path))));
                if (after.fallbackReason() != null || !theme.equals(after.themeId()) || expected.equals(after.revision())) {
                    throw TenantThemeAppearance.unavailable();
                }
                var proof = new ChangeProof(route, scope.actorUserId(), operationId, before, after);
                audits.begin(routes.currentThemeChangeAudit(scope), proof.action()).appendThemeChange(proof);
            }

            var original = new Operation(operationId, changed ? "CHANGED" : "NO_CHANGE", after.revision(),
                after.themeId(), after.definitionVersion());
            var receiptNode = JSON.createObjectNode().put("expectedRevision", expected);
            receiptNode.set("operation", JSON.valueToTree(original));
            String receipt = receiptNode.toString();
            if (sql(scope, () -> settings.insertReceipt(scope, path, receipt)) != 1) throw TenantThemeAppearance.unavailable();
            var stored = checkedState(sql(scope, () -> settings.selectState(scope, path)));
            if (!new Receipt(expected, original).equals(parseReceipt(stored.receipt(), operationId))) {
                throw TenantThemeAppearance.unavailable();
            }
            scope.revalidate();
            return original;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Operation receipt(String tenantCode, String operationId) {
        requireTenant(tenantCode);
        requireOperationId(operationId);
        try (var scope = routes.currentThemeReceiptRead(tenantCode)) {
            String path = receiptPath(scope, operationId);
            var state = checkedState(sql(scope, () -> settings.selectState(scope, path)));
            scope.revalidate();
            if (state.receipt() == null) {
                throw new BusinessException(1079, "尚未查到该主题请求的原结果", HttpStatus.NOT_FOUND);
            }
            return parseReceipt(state.receipt(), operationId).operation();
        }
    }

    private record Receipt(String expectedRevision, Operation operation) {}

    private static Receipt parseReceipt(String raw, String operationId) {
        JsonNode value = readJson(raw);
        JsonNode outcome = value.path("operation");
        String expected = value.path("expectedRevision").textValue();
        String result = outcome.path("result").textValue();
        String theme = outcome.path("themeId").textValue();
        String revision = outcome.path("revision").textValue();
        String definition = outcome.path("definitionVersion").textValue();
        if (!value.isObject() || value.size() != 2 || !outcome.isObject() || outcome.size() != 5
            || !operationId.equals(outcome.path("operationId").textValue())
            || !validRevision(expected) || !validRevision(revision) || !TenantThemeAppearance.allowed(theme)
            || !TenantThemeAppearance.DEFINITION_VERSION.equals(definition)
            || !("CHANGED".equals(result) && !expected.equals(revision)
                || "NO_CHANGE".equals(result) && expected.equals(revision))) throw TenantThemeAppearance.unavailable();
        return new Receipt(expected, new Operation(operationId, result, revision, theme, definition));
    }

    private static JsonNode readJson(String raw) {
        if (raw == null) throw TenantThemeAppearance.unavailable();
        try {
            JsonNode parsed = JSON.readTree(raw);
            if (parsed == null) throw TenantThemeAppearance.unavailable();
            return parsed;
        } catch (JsonProcessingException invalid) {
            throw TenantThemeAppearance.unavailable();
        }
    }

    private static TenantThemeSettingsMapper.State checkedState(TenantThemeSettingsMapper.State state) {
        if (state == null || !"1".equals(state.schemaVersion()) || !"OBJECT".equals(state.rootType())
            || (state.receiptRootType() != null && !"OBJECT".equals(state.receiptRootType()))) {
            throw TenantThemeAppearance.unavailable();
        }
        return state;
    }

    private static TenantThemeAppearance appearance(ThemeSettingsScope scope, TenantThemeSettingsMapper.State state) {
        return TenantThemeAppearance.project(scope.tenantId(), scope.tenantCode(),
            List.of(new TenantThemeAppearance.Stored(state.schemaVersion(), state.rootType(), state.selection())));
    }

    private static <T> T sql(ThemeSettingsScope scope, Supplier<T> query) {
        scope.beforeSql();
        T result = query.get();
        scope.afterSql();
        return result;
    }

    private static String receiptPath(ThemeSettingsScope scope, String operationId) {
        return "$." + OPERATIONS_KEY + ".\"" + scope.actorUserId() + "_" + operationId + "\"";
    }

    private static boolean validRevision(String revision) { return revision != null && revision.matches("[0-9a-f]{64}"); }

    private static String requireOperationId(String id) {
        if (id == null || !id.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
            || "00000000-0000-0000-0000-000000000000".equals(id)) throw invalidInput();
        return id;
    }

    private static void requireTenant(String tenantCode) {
        TenantCodeValidator.requireValid(tenantCode);
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
            || !(authentication.getPrincipal() instanceof JwtUserPrincipal actor)) {
            throw new BusinessException(401, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
        }
        if ("system".equalsIgnoreCase(tenantCode) || actor.isCrossTenant()
            || !tenantCode.equals(actor.tenantCode()) || !tenantCode.equals(actor.homeTenantCode())) throw forbidden();
    }

    private static BusinessException invalidInput() {
        return new BusinessException(4002, "主题设置请求参数不合法", HttpStatus.BAD_REQUEST);
    }

    private static BusinessException forbidden() {
        return new BusinessException(3001, "当前会话不能维护该企业界面主题", HttpStatus.FORBIDDEN);
    }

    /** 仅由本服务在真实变更读回后生成，供同连接成功审计一次认领。 */
    public static final class ChangeProof {
        private final BusinessWriteRoute route;
        private final long userId;
        private final String operationId;
        private final TenantThemeAppearance before;
        private final TenantThemeAppearance after;
        private boolean claimed;

        private ChangeProof(BusinessWriteRoute route, long userId, String operationId,
            TenantThemeAppearance before, TenantThemeAppearance after) {
            this.route = route;
            this.userId = userId;
            this.operationId = operationId;
            this.before = before;
            this.after = after;
        }

        private ActionFacts action() {
            return new ActionFacts("01", "修改企业界面主题", "企业界面主题", route.getTenantCode(), "修改企业界面主题");
        }

        public boolean matches(String tenant, long actorUserId, ActionFacts facts) {
            return userId == actorUserId && route.getTenantCode().equals(tenant) && action().equals(facts);
        }

        public AuditEventIdentity claim(BusinessWriteRoute expected) {
            if (claimed || route != expected) throw TenantThemeAppearance.unavailable();
            route.getTenantId();
            claimed = true;
            return new AuditEventIdentity("tenant.theme.v1", userId + ":" + operationId, null);
        }

        public String beforeSnapshot() { return snapshot(before); }
        public String afterSnapshot() { return snapshot(after); }

        private String snapshot(TenantThemeAppearance value) {
            return JSON.createObjectNode().put("themeId", value.themeId()).put("revision", value.revision())
                .put("operationId", operationId).toString();
        }
    }
}
