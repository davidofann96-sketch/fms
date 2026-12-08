package com.fms.external;

import com.fasterxml.jackson.annotation.JsonIgnoreType;
import java.util.List;
import java.util.Base64;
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

/** 来源系统命令原键按本企成员及动作隔离。复用审计身份锁覆盖在线与归档收据。 */
@Component
public final class ExternalSystemOperationReceipts {
    public enum Action { CREATE, EDIT, ENABLE, DISABLE }

    public static final String AUDIT_ACTION = "EXTERNAL_SYSTEM_COMMAND_RESULT";
    public static final String TARGET_TYPE = "来源系统操作";
    private static final String NAMESPACE = "external.system.command-result.v1";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final PermissionService permissions;
    private final CurrentTenantMemberReader members;

    public ExternalSystemOperationReceipts(PermissionService permissions, CurrentTenantMemberReader members) {
        this.permissions = permissions;
        this.members = members;
    }

    Source source(String tenantCode, Action action, String operationId) {
        if (action == null || operationId == null || operationId.isEmpty()
            || operationId.codePointCount(0, operationId.length()) > 128
            || operationId.codePoints().allMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c) || c == 0x85)
            || !StandardCharsets.UTF_8.newEncoder().canEncode(operationId)) {
            throw new BusinessException(4002, "来源系统动作或原请求标识无效", HttpStatus.BAD_REQUEST);
        }
        var principal = permissions.currentPrincipal();
        if (principal.isCrossTenant() || !principal.homeTenantCode().equals(tenantCode)
            || !principal.tenantCode().equals(tenantCode) || "system".equals(tenantCode)) {
            throw new BusinessException(3001, "当前身份不能操作该企业的来源系统", HttpStatus.FORBIDDEN);
        }
        requireAction(action, tenantCode);
        var member = members.requireCurrentHomeMember();
        if (!Long.valueOf(principal.userId()).equals(member.getUserId())) throw invalid();
        return new Source(principal, member.getTenantId(), action, operationId);
    }

    private void requireAction(Action action, String tenantCode) {
        permissions.requireCurrentHomeAction("external:manage", tenantCode);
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
        private final ExternalSystemOperationReceipts receipts;
        private final Source source;
        private final BusinessWriteRoute route;
        private final SqlSessionTemplate sessions;
        private boolean lookedUp;
        private boolean unusedProved;
        private CommandInput command;

        private Locked(ExternalSystemOperationReceipts receipts, Source source, BusinessWriteRoute route, SqlSessionTemplate sessions) {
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

        Result lookup(TenantBusinessArchive archive, Long id, Long expectedRowVersion, String name,
            String sourceCode, List<String> scopes) {
            requireCurrent(sessions, source);
            if (lookedUp || archive == null) throw invalid();
            lookedUp = true;
            command = CommandInput.of(source.action(), id, expectedRowVersion, name, sourceCode, scopes);
            // 缺少归档覆盖会抛出未知，只有完整原键查明确实未用，才能开始本次写入。
            String snapshot = archive.readExternalSystemOperationReceipt(this);
            requireCurrent(sessions, source);
            if (snapshot != null) return decode(source, command, snapshot);
            unusedProved = true;
            return null;
        }

        Append prepareAppend(Result result, JsonNode before, JsonNode after) {
            requireCurrent(sessions, source);
            if (!unusedProved || result == null) throw invalid();
            validateTransition(command, result, before, after);
            unusedProved = false;
            var snapshot = JSON.createObjectNode();
            snapshot.put("commandRequestId", source.operationId).put("action", source.action().name())
                .put("commandBytes", encode(command)).put("status", "COMMITTED");
            snapshot.set("result", JSON.valueToTree(result));
            snapshot.set("after", after.deepCopy());
            return new Append(this, before == null ? "{}" : before.toString(), snapshot.toString());
        }
    }

    @JsonIgnoreType
    public static final class Append {
        private final Locked locked;
        private final String before;
        private final String snapshot;
        private final String occurredAtIso = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
        private boolean claimed;

        private Append(Locked locked, String before, String snapshot) {
            this.locked = locked;
            this.before = before;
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

        public String beforeSnapshot() { locked.source.requireCurrent(); return before; }
        public String afterSnapshot() { locked.source.requireCurrent(); return snapshot; }
        public String occurredAtIso() { locked.source.requireCurrent(); return occurredAtIso; }
    }

    public record Result(String systemId, String rowVersion, boolean changed) { }

    private record CommandInput(String action, String id, String expectedRowVersion, String name, String sourceCode,
                                List<String> scopes) {
        static CommandInput of(Action action, Long id, Long version, String name, String code, List<String> scopes) {
            boolean create = action == Action.CREATE;
            boolean content = create || action == Action.EDIT;
            if ((create ? id != null || version != null : id == null || id <= 0 || version == null || version < 0)
                || (create != (code != null)) || (content != (name != null)) || (content != (scopes != null))) throw invalid();
            if (code != null) ExternalIntegrationSystemModels.requireSourceCode(code);
            if (name != null) ExternalIntegrationSystemModels.nameBytes(name);
            return new CommandInput(action.name(), id == null ? null : id.toString(), version == null ? null : version.toString(),
                name, code, content ? normalizedScopes(scopes) : null);
        }
    }

    private static List<String> normalizedScopes(List<String> scopes) {
        try {
            return ExternalIntegrationSystemModels.scopes(JSON.valueToTree(scopes));
        } catch (BusinessException malformed) {
            throw invalid();
        }
    }

    private static String encode(CommandInput input) {
        try {
            return Base64.getEncoder().encodeToString(JSON.writeValueAsBytes(input));
        } catch (JsonProcessingException broken) { throw invalid(); }
    }

    private static Result decode(Source source, CommandInput input, String evidence) {
        try {
            var envelope = JSON.readTree(evidence);
            if (envelope == null || !envelope.isObject()) throw invalid();
            var root = envelope.path("after");
            if (!root.isObject() || root.size() != 6 || !source.operationId.equals(root.path("commandRequestId").textValue())
                || !source.action().name().equals(root.path("action").textValue()) || !"COMMITTED".equals(root.path("status").textValue())
                || !root.path("commandBytes").isTextual() || !root.path("result").isObject()) throw invalid();
            byte[] stored = Base64.getDecoder().decode(root.get("commandBytes").textValue());
            var recorded = JSON.readValue(new String(stored, StandardCharsets.UTF_8), CommandInput.class);
            if (recorded == null || !source.action().name().equals(recorded.action())
                || !encode(recorded).equals(root.get("commandBytes").textValue())
                || !recorded.equals(CommandInput.of(source.action(), recorded.id == null ? null : Long.valueOf(recorded.id),
                    recorded.expectedRowVersion == null ? null : Long.valueOf(recorded.expectedRowVersion),
                    recorded.name, recorded.sourceCode, recorded.scopes))) throw invalid();
            var result = JSON.treeToValue(root.get("result"), Result.class);
            if (!root.get("result").equals(JSON.valueToTree(result))) throw invalid();
            JsonNode before = envelope.get("before");
            if (before == null || !before.isObject()) throw invalid();
            validateTransition(recorded, result, before.isEmpty() ? null : before, root.get("after"));
            // 哈希或当前主档不能证明原请求相同，完整规范输入含精确目标、前序与原名称字节。
            if (!Arrays.equals(stored, JSON.writeValueAsBytes(input))) {
                throw new BusinessException(409, "该原请求标识已用于其他来源系统操作内容", HttpStatus.CONFLICT);
            }
            return result;
        } catch (JsonProcessingException | IllegalArgumentException broken) { throw invalid(); }
    }

    private static void validateTransition(CommandInput cmd, Result result, JsonNode before, JsonNode after) {
        var action = Action.valueOf(cmd.action());
        State current = state(after);
        if (!current.id.equals(result.systemId()) || !current.version.equals(result.rowVersion())) throw invalid();
        if (action == Action.CREATE) {
            if (before != null || !result.changed() || !"0".equals(current.version) || !current.status.equals("DISABLED")
                || !current.name.equals(cmd.name) || !current.sourceCode.equals(cmd.sourceCode) || !current.scopes.equals(cmd.scopes)) throw invalid();
            return;
        }
        State prior = state(before);
        if (!prior.id.equals(current.id) || !prior.id.equals(cmd.id) || !prior.version.equals(cmd.expectedRowVersion)
            || !current.sourceCode.equals(prior.sourceCode)) throw invalid();
        boolean changed = !current.name.equals(prior.name) || !current.scopes.equals(prior.scopes) || !current.status.equals(prior.status);
        long version = Long.parseLong(prior.version);
        if (changed != result.changed() || changed && version == Long.MAX_VALUE
            || Long.parseLong(current.version) != (changed ? version + 1 : version)) throw invalid();
        if (action == Action.EDIT) {
            if (!current.name.equals(cmd.name) || !current.scopes.equals(cmd.scopes) || !current.status.equals(prior.status)) throw invalid();
        } else if (!current.name.equals(prior.name) || !current.scopes.equals(prior.scopes)
            || !current.status.equals(action == Action.ENABLE ? "ENABLED" : "DISABLED")) throw invalid();
    }

    // 审计只保存六项具名非秘密来源主档字段，防止调用者误夹带凭据或其他域正文。
    private record State(String id, String version, String name, String sourceCode, String status, List<String> scopes) { }
    private static State state(JsonNode node) {
        if (node == null || !node.isObject() || node.size() != 6 || !node.path("scopes").isArray()) throw invalid();
        String id = node.path("id").textValue();
        String version = node.path("rowVersion").textValue();
        String status = node.path("status").textValue();
        if (!decimal(id, false) || !decimal(version, true) || !("ENABLED".equals(status) || "DISABLED".equals(status))) throw invalid();
        String name = node.path("name").textValue();
        String code = node.path("sourceCode").textValue();
        ExternalIntegrationSystemModels.nameBytes(name);
        ExternalIntegrationSystemModels.requireSourceCode(code);
        var scopes = new java.util.ArrayList<String>();
        for (var scope : node.get("scopes")) scopes.add(scope.textValue());
        if (!normalizedScopes(scopes).equals(scopes)) throw invalid();
        return new State(id, version, name, code, status, scopes);
    }

    private static boolean decimal(String value, boolean zero) {
        return value != null && (zero && value.equals("0") || value.matches("[1-9][0-9]{0,18}")
            && (value.length() < 19 || value.compareTo(Long.toString(Long.MAX_VALUE)) <= 0));
    }

    private static TenantLifecycleFenceException invalid() {
        return new TenantLifecycleFenceException("来源系统操作收据与原主体、动作、来源或当前事务不一致");
    }
}
