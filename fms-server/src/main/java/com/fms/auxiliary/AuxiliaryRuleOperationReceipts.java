package com.fms.auxiliary;

import com.fasterxml.jackson.annotation.JsonIgnoreType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.auth.CurrentTenantMemberReader;
import com.fms.security.JwtUserPrincipal;
import com.fms.security.PermissionService;
import com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.BusinessWriteRoute;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** 辅助规则原请求的本企身份，供15在锁外预取归档、在原主事务内核对同一收据。 */
@Service
public final class AuxiliaryRuleOperationReceipts {
    public static final String NAMESPACE = "auxiliary.operation-result.v1";
    public static final String AUDIT_ACTION = "AUXILIARY_OPERATION_RESULT";
    public static final String TARGET_TYPE = "辅助规则操作";

    public enum Action {
        RULE_CREATE("auxiliary_rule:create"), RULE_EDIT("auxiliary_rule:edit"),
        RULE_COPY("auxiliary_rule:copy"), RULE_STATUS("auxiliary_rule:status"),
        RULE_DELETE("auxiliary_rule:delete"),
        RULE_TEMPLATE_APPLY("auxiliary_rule_template:apply"), GROUP_CREATE("auxiliary_group:create"),
        GROUP_RENAME("auxiliary_group:edit");

        private final String permission;
        Action(String permission) { this.permission = permission; }
        public String permission() { return permission; }
        boolean isGroup() { return this == GROUP_CREATE || this == GROUP_RENAME; }
        public String targetType() { return isGroup() ? "辅助分组操作" : TARGET_TYPE; }
    }

    private final CurrentTenantMemberReader members;
    private final PermissionService permissions;

    public AuxiliaryRuleOperationReceipts(CurrentTenantMemberReader members, PermissionService permissions) {
        this.members = members;
        this.permissions = permissions;
    }

    /** 调用方在短主事务取得本人的原动作授权及公共成员联合主键，再离开主事务预取。 */
    Source source(Action action, String operationId) {
        if (action == null || operationId == null || operationId.isBlank()
            || !StandardCharsets.UTF_8.newEncoder().canEncode(operationId)) {
            throw new IllegalArgumentException("辅助规则操作标识无效");
        }
        var principal = permissions.currentPrincipal();
        permissions.requireCurrentHomeAction(action.permission(), principal.homeTenantCode());
        var member = members.requireCurrentHomeMember();
        if (!Long.valueOf(principal.userId()).equals(member.getUserId())) throw invalid();
        return new Source(principal, member.getTenantId(), action, operationId);
    }

    /** route 由实际原业务或收据读取入口在当前主事务取得企业排他锁后传入。 */
    Locked locked(Source source, BusinessWriteRoute route, SqlSessionTemplate sessions) {
        if (source == null || route == null || sessions == null) throw invalid();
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
        private final Action action;
        private final String operationId;
        private final AuditEventIdentity identity;

        private Source(JwtUserPrincipal principal, long tenantId, Action action, String operationId) {
            this.principal = principal;
            this.tenantId = tenantId;
            this.action = action;
            this.operationId = operationId;
            // 公共成员主键为 (tenant_id,user_id)。原操作键使用独立子事件字节，保留字符及边界。
            identity = new AuditEventIdentity(NAMESPACE, tenantId + "/" + principal.userId() + "/" + action.name(), operationId);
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
        public Action action() { requireCurrent(); return action; }
        public String operationId() { requireCurrent(); return operationId; }
        public long userId() { requireCurrent(); return principal.userId(); }
    }

    @JsonIgnoreType
    public static final class Locked {
        private final AuxiliaryRuleOperationReceipts receipts;
        private final Source source;
        private final BusinessWriteRoute route;
        private final SqlSessionTemplate sessions;
        private boolean lookedUp;
        private boolean unusedProved;

        private Locked(AuxiliaryRuleOperationReceipts receipts, Source source, BusinessWriteRoute route,
            SqlSessionTemplate sessions) {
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
            receipts.permissions.requireCurrentHomeAction(source.action().permission(), source.tenantCode());
            var member = receipts.members.requireCurrentHomeMember();
            if (!Long.valueOf(source.tenantId()).equals(member.getTenantId())
                || !Long.valueOf(source.userId()).equals(member.getUserId())) throw invalid();
            route.requireMapperSession(current);
        }

        public boolean matches(byte[] targetCode, String actionType, Long actorId, String tenantCode, String sourceTenantCode) {
            source.requireCurrent();
            return AUDIT_ACTION.equals(actionType) && Long.valueOf(source.userId()).equals(actorId)
                && source.tenantCode().equals(tenantCode) && sourceTenantCode == null
                && Arrays.equals(targetCode, source.action().name().getBytes(StandardCharsets.US_ASCII));
        }

        /** null 仅在原企业排他锁和审计身份锁内证实所有来源均未使用该键时返回。 */
        AuxiliaryRuleOperationReceipt lookup(TenantBusinessArchive archive) {
            requireCurrent(sessions, source);
            if (lookedUp || archive == null) throw invalid();
            lookedUp = true;
            String snapshot = archive.readAuxiliaryRuleOperationReceipt(this);
            requireCurrent(sessions, source);
            if (snapshot != null) return AuxiliaryRuleOperationReceipt.decode(source, snapshot);
            unusedProved = true;
            return null;
        }

        /** 业务入口核准完整真实操作结果后签发，在同一主事务追加且只允许一次。 */
        Append prepareAppend(String requestSha256, boolean changed, ArrayNode targets, JsonNode originalState,
            ObjectNode result, List<Long> businessAuditIds, List<Long> ruleChangeIds) {
            requireCurrent(sessions, source);
            if (!unusedProved) throw invalid();
            var receipt = AuxiliaryRuleOperationReceipt.of(source, requestSha256, changed, targets, originalState,
                result, businessAuditIds, ruleChangeIds);
            unusedProved = false;
            return new Append(this, receipt.afterSnapshot());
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
            return !claimed && AUDIT_ACTION.equals(actionType) && locked.source.action().targetType().equals(targetType)
                && locked.source.action().name().equals(targetCode) && Long.valueOf(locked.source.userId()).equals(operatorUserId);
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

    private static TenantLifecycleFenceException invalid() {
        return new TenantLifecycleFenceException("辅助规则操作收据与当前企业、成员或主事务不一致");
    }
}
