package com.fms.asset;

import com.fasterxml.jackson.annotation.JsonIgnoreType;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** 标签命令原键按本企成员及动作隔离。复用审计身份锁覆盖在线与归档收据。 */
@Component
public final class AssetLabelOperationReceipts {
    public enum Action { CREATE, DRAFT, PUBLISH, ACTIVATE, DISABLE, DELETE_DRAFT, CALIBRATE, OUTPUT }

    public static final String AUDIT_ACTION = "ASSET_LABEL_COMMAND_RESULT";
    public static final String TARGET_TYPE = "资产标签操作";
    private static final String NAMESPACE = "asset.label.command-result.v1";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final PermissionService permissions;
    private final CurrentTenantMemberReader members;

    public AssetLabelOperationReceipts(PermissionService permissions, CurrentTenantMemberReader members) {
        this.permissions = permissions;
        this.members = members;
    }

    Source source(String tenantCode, Action action, String operationId) {
        if (action == null || operationId == null || operationId.isBlank()
            || !StandardCharsets.UTF_8.newEncoder().canEncode(operationId)) {
            throw new BusinessException(4002, "标签动作或操作标识无效", HttpStatus.BAD_REQUEST);
        }
        var principal = permissions.currentPrincipal();
        if (principal.isCrossTenant() || !principal.homeTenantCode().equals(tenantCode)
            || !principal.tenantCode().equals(tenantCode) || "system".equals(tenantCode)) {
            throw new BusinessException(3001, "当前身份不能操作该企业的资产标签", HttpStatus.FORBIDDEN);
        }
        requireAction(action, tenantCode);
        var member = members.requireCurrentHomeMember();
        if (!Long.valueOf(principal.userId()).equals(member.getUserId())) throw invalid();
        return new Source(principal, member.getTenantId(), action, operationId);
    }

    private void requireAction(Action action, String tenantCode) {
        permissions.requireCurrentHomeAction("asset:view", tenantCode);
        if (action != Action.OUTPUT) permissions.requireCurrentHomeAction("asset:manage", tenantCode);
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
        private final Action action;
        private final String operationId;
        private final AuditEventIdentity identity;

        private Source(JwtUserPrincipal principal, long tenantId, Action action, String operationId) {
            this.principal = principal;
            this.tenantId = tenantId;
            this.action = action;
            this.operationId = operationId;
            // 成员的真实主键为企业 ID 和用户 ID；用户提供的 operationId 独立保留完整字节。
            identity = new AuditEventIdentity(NAMESPACE, tenantId + "/" + principal.userId() + "/" + action.name(), operationId);
            requireCurrent();
        }

        public void requireCurrent() {
            if (owner != Thread.currentThread() || request != RequestContextHolder.getRequestAttributes()
                || !(request instanceof ServletRequestAttributes) || security != SecurityContextHolder.getContext()
                || authentication == null || security.getAuthentication() != authentication || !authentication.isAuthenticated()
                || authentication.getPrincipal() != principal || principal.isCrossTenant()
                || !principal.homeTenantCode().equals(principal.tenantCode()) || tenantId <= 0 || principal.userId() <= 0) {
                throw invalid();
            }
        }

        public long tenantId() { requireCurrent(); return tenantId; }
        public String tenantCode() { requireCurrent(); return principal.homeTenantCode(); }
        public long actorUserId() { requireCurrent(); return principal.userId(); }
        public Action action() { requireCurrent(); return action; }
        public AuditEventIdentity identity() { requireCurrent(); return identity; }
    }

    @JsonIgnoreType
    public static final class Locked {
        private final AssetLabelOperationReceipts receipts;
        private final Source source;
        private final BusinessWriteRoute route;
        private final SqlSessionTemplate sessions;
        private boolean lookedUp;
        private boolean unusedProved;

        private Locked(AssetLabelOperationReceipts receipts, Source source, BusinessWriteRoute route, SqlSessionTemplate sessions) {
            this.receipts = receipts;
            this.source = source;
            this.route = route;
            this.sessions = sessions;
        }

        public void requireCurrent(SqlSessionTemplate current, Source expected) {
            if (current != sessions || source != expected) throw invalid();
            source.requireCurrent();
            route.requireMapperSession(current);
            if (route.getTenantId() != source.tenantId() || !source.tenantCode().equals(route.getTenantCode())) throw invalid();
            receipts.requireAction(source.action(), source.tenantCode());
            var member = receipts.members.requireCurrentHomeMember();
            if (!Long.valueOf(source.tenantId()).equals(member.getTenantId())
                || !Long.valueOf(source.actorUserId()).equals(member.getUserId())) throw invalid();
            route.requireMapperSession(current);
        }

        public boolean matches(byte[] targetCode, String actionType, Long operator, String tenantCode, String sourceTenantCode) {
            return AUDIT_ACTION.equals(actionType) && Long.valueOf(source.actorUserId()).equals(operator)
                && source.tenantCode().equals(tenantCode) && sourceTenantCode == null
                && Arrays.equals(source.action().name().getBytes(StandardCharsets.US_ASCII), targetCode);
        }

        Receipt lookup(TenantBusinessArchive archive) {
            requireCurrent(sessions, source);
            if (lookedUp || archive == null) throw invalid();
            lookedUp = true;
            // 唯有完整核对归档与在线证据后返回的空结果能允许首次写入。
            String snapshot = archive.readAssetLabelOperationReceipt(this);
            requireCurrent(sessions, source);
            if (snapshot != null) return Receipt.decode(source, snapshot);
            unusedProved = true;
            return null;
        }

        Append prepareAppend(String requestSha256, Result result) {
            requireCurrent(sessions, source);
            if (!unusedProved || result == null || !validDigest(requestSha256)) throw invalid();
            result.check(source.action());
            unusedProved = false;
            var snapshot = JSON.createObjectNode();
            snapshot.put("operationId", source.operationId).put("action", source.action().name())
                .put("requestSha256", requestSha256).put("status", "COMMITTED");
            snapshot.set("result", JSON.valueToTree(result));
            return new Append(this, snapshot.toString());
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

        public boolean matches(String actionType, String targetType, String targetCode, Long operator) {
            locked.requireCurrent(locked.sessions, locked.source);
            return !claimed && AUDIT_ACTION.equals(actionType) && TARGET_TYPE.equals(targetType)
                && locked.source.action().name().equals(targetCode) && Long.valueOf(locked.source.actorUserId()).equals(operator);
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

    /** 收据仅绑定确切业务行及修订。输出内容和有序资产清单由原预览行提供。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Result(String templateId, String templateVersionId, String revision, String calibrationRevision,
        String previewId, String calibrationId) {
        public Result(String templateId, String templateVersionId, String revision, String calibrationRevision,
            String previewId) {
            this(templateId, templateVersionId, revision, calibrationRevision, previewId, null);
        }

        private void check(Action action) {
            if (!validId(templateId) || templateVersionId != null && !validId(templateVersionId)
                || revision != null && !validId(revision) || calibrationRevision != null && !validId(calibrationRevision)
                || previewId != null && !validId(previewId) || calibrationId != null && !validId(calibrationId)
                || (calibrationId == null) != (calibrationRevision == null)) throw invalid();
            boolean valid = switch (action) {
                case CREATE, DRAFT, DISABLE, DELETE_DRAFT -> revision != null && calibrationRevision == null && previewId == null;
                case PUBLISH, ACTIVATE -> revision != null && templateVersionId != null && calibrationRevision == null && previewId == null;
                case CALIBRATE -> templateVersionId != null && calibrationRevision != null && previewId == null;
                case OUTPUT -> templateVersionId != null && calibrationRevision != null && previewId != null;
            };
            if (!valid) throw invalid();
        }
    }

    record Receipt(String requestSha256, Result result) {
        private static Receipt decode(Source source, String snapshot) {
            try {
                JsonNode root = JSON.readTree(snapshot);
                if (root == null || !root.isObject() || root.size() != 5
                    || !source.operationId.equals(root.path("operationId").textValue())
                    || !source.action().name().equals(root.path("action").textValue())
                    || !"COMMITTED".equals(root.path("status").textValue())
                    || !validDigest(root.path("requestSha256").textValue()) || !root.path("result").isObject()) throw invalid();
                var result = JSON.treeToValue(root.get("result"), Result.class);
                result.check(source.action());
                if (!root.get("result").equals(JSON.valueToTree(result))) throw invalid();
                return new Receipt(root.get("requestSha256").textValue(), result);
            } catch (JsonProcessingException broken) {
                throw invalid();
            }
        }
    }

    private static boolean validId(String value) {
        return value != null && value.matches("[1-9][0-9]{0,18}")
            && (value.length() < 19 || value.compareTo(Long.toString(Long.MAX_VALUE)) <= 0);
    }

    private static boolean validDigest(String value) { return value != null && value.matches("[0-9a-f]{64}"); }

    private static TenantLifecycleFenceException invalid() {
        return new TenantLifecycleFenceException("资产标签操作收据与原主体、动作、来源或当前事务不一致");
    }
}
