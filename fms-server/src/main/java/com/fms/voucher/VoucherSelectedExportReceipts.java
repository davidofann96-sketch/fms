package com.fms.voucher;

import com.fasterxml.jackson.annotation.JsonIgnoreType;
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
import java.util.Arrays;
import java.util.UUID;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@Component
public final class VoucherSelectedExportReceipts {
    static final String PERMISSION = "voucher:export";
    public static final String AUDIT_ACTION = "VOUCHER_EXPORT_RESULT";
    public static final String TARGET_TYPE = "选中凭证导出";
    public static final String TARGET_CODE = "SELECTED_EXPORT";

    private final PermissionService permissions;
    private final CurrentTenantMemberReader members;

    public VoucherSelectedExportReceipts(PermissionService permissions, CurrentTenantMemberReader members) {
        this.permissions = permissions;
        this.members = members;
    }

    Source source(String requestedTenant, UUID key) {
        var principal = permissions.currentPrincipal();
        String tenant = principal.homeTenantCode();
        if (principal.isCrossTenant() || tenant == null || !tenant.equals(principal.tenantCode())
            || requestedTenant != null && !tenant.equals(requestedTenant)) {
            throw new BusinessException(3001, "只能导出当前企业的凭证", HttpStatus.FORBIDDEN);
        }
        permissions.requireCurrentHomeAction(PERMISSION, tenant);
        var member = members.requireCurrentHomeMember();
        if (!Long.valueOf(principal.userId()).equals(member.getUserId())) throw invalid();
        return new Source(principal, member.getTenantId(), key);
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
        private final AuditEventIdentity identity;

        private Source(JwtUserPrincipal principal, long tenantId, UUID key) {
            this.principal = principal;
            this.tenantId = tenantId;
            this.identity = new AuditEventIdentity("voucher.selected-export.v1",
                tenantId + "/" + principal.userId() + "/" + TARGET_CODE, key.toString());
            requireCurrent();
        }

        public void requireCurrent() {
            if (owner != Thread.currentThread() || security != SecurityContextHolder.getContext()
                || authentication == null || security.getAuthentication() != authentication
                || !authentication.isAuthenticated() || authentication.getPrincipal() != principal
                || principal.isCrossTenant() || !(request instanceof ServletRequestAttributes)
                || request != RequestContextHolder.getRequestAttributes()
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
        private final VoucherSelectedExportReceipts parent;
        private final Source source;
        private final BusinessWriteRoute route;
        private final SqlSessionTemplate sessions;
        private boolean lookedUp;
        private boolean unused;

        private Locked(VoucherSelectedExportReceipts parent, Source source, BusinessWriteRoute route, SqlSessionTemplate sessions) {
            this.parent = parent;
            this.source = source;
            this.route = route;
            this.sessions = sessions;
        }

        public void requireCurrent(SqlSessionTemplate current, Source expected) {
            if (source != expected || sessions != current) throw invalid();
            source.requireCurrent();
            route.requireMapperSession(current);
            if (route.getTenantId() != source.tenantId || !route.getTenantCode().equals(source.tenantCode())) throw invalid();
            parent.permissions.requireCurrentHomeAction(PERMISSION, source.tenantCode());
            var member = parent.members.requireCurrentHomeMember();
            if (!Long.valueOf(source.tenantId).equals(member.getTenantId())
                || !Long.valueOf(source.principal.userId()).equals(member.getUserId())) throw invalid();
            route.requireMapperSession(current);
        }

        public boolean matches(byte[] targetCode, String actionType, Long actorId, String tenantCode, String sourceTenantCode) {
            source.requireCurrent();
            return AUDIT_ACTION.equals(actionType) && Long.valueOf(source.principal.userId()).equals(actorId)
                && source.tenantCode().equals(tenantCode) && sourceTenantCode == null
                && Arrays.equals(TARGET_CODE.getBytes(StandardCharsets.US_ASCII), targetCode);
        }

        String lookup(TenantBusinessArchive archive) {
            requireCurrent(sessions, source);
            if (lookedUp) throw invalid();
            lookedUp = true;
            String result = archive.readVoucherSelectedExportReceipt(this);
            requireCurrent(sessions, source);
            unused = result == null;
            return result;
        }

        Append prepareAppend(String snapshot) {
            requireCurrent(sessions, source);
            if (!unused || snapshot == null) throw invalid();
            unused = false;
            return new Append(this, snapshot);
        }
    }

    @JsonIgnoreType
    public static final class Append {
        private final Locked locked;
        private final String snapshot;
        private final String occurredAt = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
        private boolean used;

        private Append(Locked locked, String snapshot) {
            this.locked = locked;
            this.snapshot = snapshot;
        }

        public boolean matches(String actionType, String targetType, String targetCode, Long actorId) {
            locked.requireCurrent(locked.sessions, locked.source);
            return !used && AUDIT_ACTION.equals(actionType) && TARGET_TYPE.equals(targetType)
                && TARGET_CODE.equals(targetCode) && Long.valueOf(locked.source.principal.userId()).equals(actorId);
        }

        public AuditEventIdentity claimAuditSource(BusinessWriteRoute route) {
            locked.requireCurrent(locked.sessions, locked.source);
            if (used || route != locked.route) throw invalid();
            used = true;
            return locked.source.identity();
        }

        public String afterSnapshot() { locked.source.requireCurrent(); return snapshot; }
        public String occurredAtIso() { locked.source.requireCurrent(); return occurredAt; }
    }

    private static TenantLifecycleFenceException invalid() {
        return new TenantLifecycleFenceException("选中凭证导出原请求与当前企业、成员或事务不一致");
    }
}
