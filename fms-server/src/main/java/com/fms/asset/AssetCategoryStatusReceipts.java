package com.fms.asset;

import com.fasterxml.jackson.annotation.JsonIgnoreType;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.auth.CurrentTenantMemberReader;
import com.fms.common.exception.BusinessException;
import com.fms.security.JwtUserPrincipal;
import com.fms.security.PermissionService;
import com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.BusinessWriteRoute;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** 原分类批量命令的审计身份与同事务提交凭证。 */
@Component
public final class AssetCategoryStatusReceipts {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String NAMESPACE = "asset.category-status-result.v1";
    static final String PERMISSION = "asset_category:manage";
    public static final String AUDIT_ACTION = "ASSET_CATEGORY_STATUS_RESULT";
    public static final String TARGET_TYPE = "资产分类批量启停";
    public static final String TARGET_CODE = "BATCH_STATUS";

    private final PermissionService permissions;
    private final CurrentTenantMemberReader members;

    public AssetCategoryStatusReceipts(PermissionService permissions, CurrentTenantMemberReader members) {
        this.permissions = permissions;
        this.members = members;
    }

    Source source(String tenantCode, String operationId) {
        var principal = permissions.currentPrincipal();
        if (principal.isCrossTenant() || !tenantCode.equals(principal.homeTenantCode())
            || !tenantCode.equals(principal.tenantCode())) {
            throw new BusinessException(4404, "不能访问其他企业的资产分类", HttpStatus.FORBIDDEN);
        }
        permissions.requireCurrentHomeAction(PERMISSION, tenantCode);
        var member = members.requireCurrentHomeMember();
        if (!Long.valueOf(principal.userId()).equals(member.getUserId())) throw invalid();
        return new Source(principal, member.getTenantId(), operationId);
    }

    Locked locked(Source source, BusinessWriteRoute route, SqlSessionTemplate sessions) {
        var locked = new Locked(this, source, route, sessions);
        locked.requireCurrent(sessions, source);
        return locked;
    }

    @JsonIgnoreType
    public static final class Source {
        private final Thread owner = Thread.currentThread();
        private final RequestAttributes request = RequestContextHolder.getRequestAttributes();
        private final SecurityContext security = SecurityContextHolder.getContext();
        private final Authentication authentication = security.getAuthentication();
        private final JwtUserPrincipal principal;
        private final long tenantId;
        private final String operationId;
        private final AuditEventIdentity identity;

        private Source(JwtUserPrincipal principal, long tenantId, String operationId) {
            this.principal = principal;
            this.tenantId = tenantId;
            this.operationId = operationId;
            // 企业成员以 (tenant_id,user_id) 标识。子事件键保留用户原命令字节。
            identity = new AuditEventIdentity(NAMESPACE, tenantId + "/" + principal.userId() + "/" + TARGET_CODE, operationId);
            requireCurrent();
        }

        public void requireCurrent() {
            if (owner != Thread.currentThread() || security != SecurityContextHolder.getContext()
                || authentication == null || authentication != security.getAuthentication() || !authentication.isAuthenticated()
                || authentication.getPrincipal() != principal || principal.isCrossTenant()
                || !(request instanceof ServletRequestAttributes) || request != RequestContextHolder.getRequestAttributes()
                || !principal.homeTenantCode().equals(principal.tenantCode()) || tenantId <= 0 || principal.userId() <= 0) {
                throw invalid();
            }
        }

        public long tenantId() { requireCurrent(); return tenantId; }
        public String tenantCode() { requireCurrent(); return principal.homeTenantCode(); }
        public AuditEventIdentity identity() { requireCurrent(); return identity; }
    }

    @JsonIgnoreType
    public static final class Locked {
        private final AssetCategoryStatusReceipts receipts;
        private final Source source;
        private final BusinessWriteRoute route;
        private final SqlSessionTemplate sessions;
        private boolean lookedUp;
        private boolean unusedProved;

        private Locked(AssetCategoryStatusReceipts receipts, Source source, BusinessWriteRoute route, SqlSessionTemplate sessions) {
            this.receipts = receipts;
            this.source = source;
            this.route = route;
            this.sessions = sessions;
        }

        public void requireCurrent(SqlSessionTemplate current, Source expected) {
            if (source != expected || sessions != current) throw invalid();
            source.requireCurrent();
            route.requireMapperSession(current);
            if (route.getTenantId() != source.tenantId() || !route.getTenantCode().equals(source.tenantCode())) throw invalid();
            receipts.permissions.requireCurrentHomeAction(PERMISSION, source.tenantCode());
            var member = receipts.members.requireCurrentHomeMember();
            if (!Long.valueOf(source.tenantId).equals(member.getTenantId())
                || !Long.valueOf(source.principal.userId()).equals(member.getUserId())) throw invalid();
            route.requireMapperSession(current);
        }

        public boolean matches(byte[] targetCode, String actionType, Long actorId, String tenantCode, String sourceTenantCode) {
            source.requireCurrent();
            return AUDIT_ACTION.equals(actionType) && Long.valueOf(source.principal.userId()).equals(actorId)
                && source.tenantCode().equals(tenantCode) && sourceTenantCode == null
                && Arrays.equals(targetCode, TARGET_CODE.getBytes(StandardCharsets.US_ASCII));
        }

        Receipt lookup(TenantBusinessArchive archive) {
            requireCurrent(sessions, source);
            if (lookedUp || archive == null) throw invalid();
            lookedUp = true;
            String snapshot = archive.readAssetCategoryStatusReceipt(this);
            requireCurrent(sessions, source);
            if (snapshot != null) return Receipt.decode(source.operationId, snapshot);
            unusedProved = true;
            return null;
        }

        Append prepareAppend(String requestSha256, List<Item> items) {
            requireCurrent(sessions, source);
            if (!unusedProved) throw invalid();
            unusedProved = false;
            return new Append(this, new Receipt(requestSha256, List.copyOf(items)).snapshot(source.operationId));
        }
    }

    @JsonIgnoreType
    public static final class Append {
        private final Locked locked;
        private final String snapshot;
        private final String occurredAtIso = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
        private boolean claimed;

        private Append(Locked locked, String snapshot) {
            this.locked = locked;
            this.snapshot = snapshot;
        }

        public boolean matches(String actionType, String targetType, String targetCode, Long operatorUserId) {
            locked.requireCurrent(locked.sessions, locked.source);
            return !claimed && AUDIT_ACTION.equals(actionType) && TARGET_TYPE.equals(targetType)
                && TARGET_CODE.equals(targetCode) && Long.valueOf(locked.source.principal.userId()).equals(operatorUserId);
        }

        public AuditEventIdentity claimAuditSource(BusinessWriteRoute route) {
            locked.requireCurrent(locked.sessions, locked.source);
            if (route != locked.route || claimed) throw invalid();
            claimed = true;
            return locked.source.identity();
        }

        public String afterSnapshot() { locked.source.requireCurrent(); return snapshot; }
        public String occurredAtIso() { locked.source.requireCurrent(); return occurredAtIso; }
    }

    public record Item(String categoryId, boolean enabled, boolean changed) {}

    public record Result(List<Item> items) {}

    public record Outcome(String operationId, String status,
        @JsonInclude(JsonInclude.Include.NON_NULL) Result result) {
        static Outcome unknown(String operationId) {
            return new Outcome(operationId, "UNKNOWN", null);
        }

        static Outcome committed(String operationId, List<Item> items) {
            return new Outcome(operationId, items.stream().anyMatch(Item::changed) ? "COMMITTED" : "NO_CHANGE",
                new Result(List.copyOf(items)));
        }
    }

    record Receipt(String requestSha256, List<Item> items) {
        private String snapshot(String operationId) {
            ObjectNode node = JSON.createObjectNode().put("requestSha256", requestSha256);
            node.set("outcome", JSON.valueToTree(Outcome.committed(operationId, items)));
            return node.toString();
        }

        private static Receipt decode(String operationId, String snapshot) {
            try {
                var root = JSON.readTree(snapshot);
                String digest = root.path("requestSha256").textValue();
                var outcome = root.path("outcome");
                var result = outcome.path("result");
                var rows = result.path("items");
                if (!root.isObject() || root.size() != 2 || digest == null || !digest.matches("[0-9a-f]{64}")
                    || !outcome.isObject() || outcome.size() != 3 || !operationId.equals(outcome.path("operationId").textValue())
                    || !result.isObject() || result.size() != 1 || !rows.isArray() || rows.isEmpty()) throw invalid();
                var ids = new HashSet<String>();
                var items = new ArrayList<Item>();
                Boolean enabled = null;
                for (var row : rows) {
                    String id = row.path("categoryId").textValue();
                    var current = row.path("enabled");
                    var changed = row.path("changed");
                    if (!row.isObject() || row.size() != 3 || !validCategoryId(id) || !ids.add(id)
                        || !current.isBoolean() || !changed.isBoolean()
                        || (enabled != null && enabled != current.booleanValue())) throw invalid();
                    enabled = current.booleanValue();
                    items.add(new Item(id, enabled, changed.booleanValue()));
                }
                if (!Outcome.committed(operationId, items).status().equals(outcome.path("status").textValue())) throw invalid();
                return new Receipt(digest, List.copyOf(items));
            } catch (JsonProcessingException failure) {
                throw invalid();
            }
        }
    }

    static boolean validCategoryId(String id) {
        if (id == null || !id.matches("[1-9][0-9]{0,18}")) return false;
        return id.length() < 19 || id.compareTo(Long.toString(Long.MAX_VALUE)) <= 0;
    }

    private static TenantLifecycleFenceException invalid() {
        return new TenantLifecycleFenceException("资产分类批量启停收据与当前企业、成员或主事务不一致");
    }
}
