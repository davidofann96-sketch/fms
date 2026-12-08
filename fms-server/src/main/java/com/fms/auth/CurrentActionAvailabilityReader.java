package com.fms.auth;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonIgnoreType;
import com.fms.crossauth.CrossTenantPackageCatalog;
import com.fms.tenant.TenantModuleAvailability;
import com.fms.tenant.TenantQueryModels.ModuleCode;
import com.fms.tenant.TenantQueryModels.SourceState;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.Objects;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 当前所属模块入口可用性；与执行权、模块启用、跨企关系及对象条件分别判断。 */
@Service
public final class CurrentActionAvailabilityReader {
    private final PrimaryTransactionContexts contexts;
    private final ActionOwnerPublications publications;

    public CurrentActionAvailabilityReader(PrimaryTransactionContexts contexts, ActionOwnerPublications publications) {
        this.contexts = Objects.requireNonNull(contexts); this.publications = Objects.requireNonNull(publications);
    }

    /** 从既有可信目标和原事务绑定定位上下文；不要求配置者先持待配置动作的执行权。 */
    public Context bindContext(TenantModuleAvailability moduleContext, PrimaryTransactionContexts.CurrentTransaction consumer,
            String semanticsVersion) {
        Objects.requireNonNull(moduleContext); Objects.requireNonNull(consumer);
        CrossTenantPackageCatalog.packageActions(semanticsVersion);
        var phase = contexts.requireCurrent();
        try {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            if (authentication == null || !authentication.isAuthenticated() || authentication.getPrincipal() == null) {
                throw new IllegalStateException("动作可用性缺少原认证主体");
            }
            Object principal = authentication.getPrincipal();
            Object resource = TransactionSynchronizationManager.getResource(contexts.dataSource());
            if (!(resource instanceof ConnectionHolder holder)) throw new IllegalStateException("动作可用性缺少原主连接");
            var connection = holder.getConnection();
            phase.assertBound(connection); consumer.assertBound(connection);
            var tenant = moduleContext.tenantCode(); var module = moduleContext.moduleCode();
            moduleContext.enabledFor(tenant, module, consumer, connection);
            var context = new Context(this, moduleContext, consumer, phase, holder, connection, tenant, module,
                semanticsVersion, authentication, principal);
            context.requireBound();
            return context;
        } catch (RuntimeException | Error failure) {
            try { phase.rejectBinding(); } catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            phase.close(); throw failure;
        }
    }

    public Availability resolveActionAvailability(String actionCode, Context context) {
        Objects.requireNonNull(context).requireCurrent();
        if (context.owner != this) context.reject("动作可用性上下文不属于原读取服务");
        var action = CrossTenantActionCode.find(actionCode).orElse(null);
        if (action != null && action.moduleCode() != context.module) context.reject("动作与原可信模块范围不一致");
        var facts = readFacts(action, context.semanticsVersion);
        context.requireCurrent();
        return new Availability(context, action, facts);
    }

    public enum Opening { OPEN, CLOSED, UNKNOWN }

    /** 切换与后续跨企请求均须同时符合关系版本和成员分配版本。 */
    public Opening openingForVersions(CrossTenantActionCode action, TenantModuleAvailability module,
            PrimaryTransactionContexts.CurrentTransaction binding, String relationshipVersion, String memberVersion) {
        try (var relationship = bindContext(module, binding, relationshipVersion);
             var member = bindContext(module, binding, memberVersion)) {
            var first = resolveActionAvailability(action.code(), relationship).currentFacts();
            var second = resolveActionAvailability(action.code(), member).currentFacts();
            if (first.state() != SourceState.KNOWN || second.state() != SourceState.KNOWN
                || !Objects.equals(first.releaseId(), second.releaseId())
                || !Objects.equals(first.directoryRevision(), second.directoryRevision())) return Opening.UNKNOWN;
            return Boolean.TRUE.equals(first.opened()) && Boolean.TRUE.equals(second.opened()) ? Opening.OPEN : Opening.CLOSED;
        }
    }

    private Facts readFacts(CrossTenantActionCode action, String version) {
        if (action == null) return Facts.unknown(null, version, Reason.UNKNOWN_ACTION);
        try {
            var current = publications.current(action, version);
            if (current.isEmpty()) return Facts.unknown(action, version, Reason.OWNER_PUBLICATION_MISSING);
            var row = current.orElseThrow();
            if (row.action() != action || !version.equals(row.semanticsVersion())
                || !validText(row.releaseId()) || !validText(row.directoryRevision())) {
                return Facts.unknown(action, version, Reason.OWNER_PUBLICATION_UNAVAILABLE);
            }
            return new Facts(SourceState.KNOWN, action.moduleCode(), action.code(), action.resourceOwner(), version,
                row.releaseId(), row.opened(), row.directoryRevision(), null);
        } catch (RuntimeException failure) {
            return Facts.unknown(action, version, Reason.OWNER_PUBLICATION_UNAVAILABLE);
        }
    }
    private static boolean validText(String value) {
        return value != null && !value.isBlank() && StandardCharsets.UTF_8.newEncoder().canEncode(value);
    }
    public enum Reason { UNKNOWN_ACTION, OWNER_PUBLICATION_MISSING, OWNER_PUBLICATION_UNAVAILABLE }
    /** 普通元数据，不是授权上下文；UNKNOWN不携带假开放值、发布标识或目录修订。 */
    public record Facts(SourceState state, ModuleCode moduleCode, String actionCode, String resourceOwner,
            String permissionSemanticsVersion, String releaseId, Boolean opened, String directoryRevision, Reason reason) {
        private static Facts unknown(CrossTenantActionCode action, String version, Reason reason) {
            return new Facts(SourceState.UNKNOWN, action == null ? null : action.moduleCode(), action == null ? null : action.code(),
                action == null ? null : action.resourceOwner(), version, null, null, null, reason);
        }
    }

    @JsonIgnoreType
    @JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.NONE, getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE, creatorVisibility = JsonAutoDetect.Visibility.NONE)
    public static final class Context implements AutoCloseable {
        private final CurrentActionAvailabilityReader owner;
        private final TenantModuleAvailability moduleContext;
        private final PrimaryTransactionContexts.CurrentTransaction consumer;
        private final PrimaryTransactionContexts.CurrentTransaction phase;
        private final ConnectionHolder holder;
        private final Connection connection;
        private final String tenant;
        private final ModuleCode module;
        private final String semanticsVersion;
        private final Authentication authentication;
        private final Object principal;
        private volatile boolean active = true;
        private volatile boolean invalid;
        private Context(CurrentActionAvailabilityReader owner, TenantModuleAvailability moduleContext,
                PrimaryTransactionContexts.CurrentTransaction consumer, PrimaryTransactionContexts.CurrentTransaction phase,
                ConnectionHolder holder, Connection connection, String tenant, ModuleCode module, String semanticsVersion,
                Authentication authentication, Object principal) {
            this.owner = owner; this.moduleContext = moduleContext; this.consumer = consumer; this.phase = phase;
            this.holder = holder; this.connection = connection; this.tenant = tenant; this.module = module; this.semanticsVersion = semanticsVersion;
            this.authentication = authentication;
            this.principal = principal;
        }
        private void requireBound() {
            phase.assertBound(connection);
            if (!active || invalid || TransactionSynchronizationManager.getResource(owner.contexts.dataSource()) != holder
                || holder.getConnection() != connection || SecurityContextHolder.getContext().getAuthentication() != authentication
                || !authentication.isAuthenticated() || authentication.getPrincipal() != principal) {
                throw new IllegalStateException("动作可用性上下文已失效");
            }
        }
        private void requireCurrent() {
            try {
                requireBound();
                moduleContext.enabledFor(tenant, module, consumer, connection);
                requireBound();
            } catch (RuntimeException | Error failure) {
                invalid = true;
                try { phase.rejectBinding(); } catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
        }
        private void reject(String message) {
            requireCurrent(); invalid = true;
            phase.rejectBinding();
            throw new IllegalStateException(message);
        }
        @Override public void close() { active = false; phase.close(); }
        @Override public String toString() { return "ActionAvailabilityContext[原事务只读上下文]"; }
    }

    @JsonIgnoreType
    @JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.NONE, getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE, creatorVisibility = JsonAutoDetect.Visibility.NONE)
    public static final class Availability {
        private final Context context;
        private final CrossTenantActionCode action;
        private final Facts initial;
        private volatile boolean invalid;
        private Availability(Context context, CrossTenantActionCode action, Facts initial) {
            this.context = context; this.action = action; this.initial = initial;
        }
        public Facts currentFacts() {
            context.requireCurrent();
            if (invalid) context.reject("动作可用性证明已失效");
            var current = context.owner.readFacts(action, context.semanticsVersion);
            context.requireCurrent();
            if (!initial.equals(current)) {
                invalid = true; context.reject("动作所属模块发布事实已变化");
            }
            return initial;
        }
        /** 仅核所属模块入口；不能代替01模块启用、13关系分配及领域执行权限。 */
        public void requireOpen() {
            var facts = currentFacts();
            if (facts.state() != SourceState.KNOWN || !Boolean.TRUE.equals(facts.opened())) {
                invalid = true; context.reject("动作入口未开放或发布事实暂不可核");
            }
        }
        /** 在业务签发时核对发布证明确属所用模块、版本、动作及原事务。 */
        public Facts requireOpenFor(CrossTenantActionCode expectedAction, TenantModuleAvailability module,
                String version, PrimaryTransactionContexts.CurrentTransaction transaction) {
            if (action != expectedAction || context.moduleContext != module || context.consumer != transaction
                || !context.semanticsVersion.equals(version)) context.reject("动作发布证明与业务范围不一致");
            requireOpen();
            return initial;
        }
        @Override public String toString() { return "ActionAvailability[原事务入口可用性]"; }
    }
}
