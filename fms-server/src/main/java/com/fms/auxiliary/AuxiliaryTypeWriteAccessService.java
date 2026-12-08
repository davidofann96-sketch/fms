package com.fms.auxiliary;

import com.fms.common.exception.BusinessException;
import com.fms.security.PermissionService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.BusinessAuditAppendScope;
import com.fms.tenant.TenantTableRouteService.BusinessWriteRoute;
import com.fms.tenant.TenantTransactionWriteLock;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** 企业身份、排他生命周期锁与原辅助类型动作权限组成的逐SQL能力。 */
@Service
public class AuxiliaryTypeWriteAccessService {
    private final TenantTableRouteService routes;
    private final PermissionService permissions;
    private final TenantTransactionWriteLock transactionWriteLock;

    public AuxiliaryTypeWriteAccessService(TenantTableRouteService routes, PermissionService permissions,
        TenantTransactionWriteLock transactionWriteLock) {
        this.routes = routes;
        this.permissions = permissions;
        this.transactionWriteLock = transactionWriteLock;
    }

    public TypeUpdateAccess forUpdate(boolean changeStatus, boolean changeName, boolean changeGroup) {
        EnumSet<Action> actions = EnumSet.noneOf(Action.class);
        if (changeStatus) actions.add(Action.STATUS);
        if (changeName) actions.add(Action.CUSTOM_NAME);
        if (changeGroup) actions.add(Action.GROUP_SETTING);
        return open(actions);
    }

    public Access forStatus() { return standalone(Action.STATUS); }
    public Access forCustomNameEdit() { return standalone(Action.CUSTOM_NAME); }
    public Access forGroupSetting() { return standalone(Action.GROUP_SETTING); }

    Access forStatus(TypeUpdateAccess parent) { return child(parent, Action.STATUS); }
    Access forCustomNameEdit(TypeUpdateAccess parent) { return child(parent, Action.CUSTOM_NAME); }
    Access forGroupSetting(TypeUpdateAccess parent) { return child(parent, Action.GROUP_SETTING); }

    private Access standalone(Action action) {
        TypeUpdateAccess parent = open(EnumSet.of(action));
        return new Access(parent, action, true);
    }

    private Access child(TypeUpdateAccess parent, Action action) {
        if (parent == null) throw new TenantLifecycleFenceException("辅助类型父写入能力缺失");
        parent.requireAction(action);
        return new Access(parent, action, false);
    }

    private TypeUpdateAccess open(Set<Action> actions) {
        if (actions == null || actions.isEmpty()) throw new IllegalArgumentException("未指定辅助类型操作");
        for (Action action : actions) permissions.require(action.permission);
        BusinessWriteRoute core = routes.currentExclusiveWrite();
        String tenantCode = core.getTenantCode();
        transactionWriteLock.lock(tenantCode);
        var principal = permissions.currentPrincipal();
        if (principal.isCrossTenant() || !tenantCode.equals(principal.tenantCode())
            || !tenantCode.equals(principal.homeTenantCode())) {
            throw new BusinessException(3001, "跨企业视图不允许维护辅助基础资料", HttpStatus.FORBIDDEN);
        }
        for (Action action : actions) permissions.require(action.permission);
        return new TypeUpdateAccess(core, permissions, tenantCode, actions);
    }

    enum SqlOperation { TYPE_LOCK, TYPE_STATUS_UPDATE, TYPE_CUSTOM_NAME_UPDATE, TYPE_GROUP_UPDATE }

    private enum Action {
        STATUS("auxiliary:status"), CUSTOM_NAME("auxiliary:custom_name_edit"), GROUP_SETTING("auxiliary:group_setting");
        private final String permission;
        Action(String permission) { this.permission = permission; }
    }

    /** 一个更新请求共用的排他核心；先校验所有请求动作，再允许任何SQL。 */
    public static final class TypeUpdateAccess implements AutoCloseable {
        private final BusinessWriteRoute core;
        private final PermissionService permissions;
        private final String tenantCode;
        private final Set<Action> actions;
        private boolean active = true;

        private TypeUpdateAccess(BusinessWriteRoute core, PermissionService permissions, String tenantCode,
            Set<Action> actions) {
            this.core = core;
            this.permissions = permissions;
            this.tenantCode = tenantCode;
            this.actions = Set.copyOf(actions);
        }

        private void requireAction(Action action) {
            verifyCurrent();
            if (!actions.contains(action)) throw new TenantLifecycleFenceException("辅助类型更新缺少请求动作权限");
            permissions.require(action.permission);
        }

        private void verifyCurrent() {
            if (!active) throw new TenantLifecycleFenceException("辅助类型写入能力已关闭");
            if (!tenantCode.equals(core.getTenantCode())) throw new TenantLifecycleFenceException("辅助类型企业身份已改变");
            for (Action action : actions) permissions.require(action.permission);
        }

        public String getTenantCode() { verifyCurrent(); return tenantCode; }

        BusinessAuditAppendScope auditScope(TenantTableRouteService routes) {
            verifyCurrent();
            return routes.currentHomeBusinessAuditAppend(core);
        }

        @Override public void close() { active = false; }
    }

    /** 每个固定SQL都需先claim；Mapper绑定的表名getter也只在claim期间有效。 */
    public static final class Access implements AutoCloseable {
        private final TypeUpdateAccess parent;
        private final Action action;
        private final boolean ownsParent;
        private SqlOperation claimed;
        private boolean active = true;

        private Access(TypeUpdateAccess parent, Action action, boolean ownsParent) {
            this.parent = parent;
            this.action = action;
            this.ownsParent = ownsParent;
        }

        public <T> T execute(SqlOperation operation, Supplier<T> statement) {
            beforeSql();
            boolean claimedOperation = false;
            Throwable failure = null;
            try {
                claimSql(operation);
                claimedOperation = true;
                return statement.get();
            } catch (RuntimeException | Error thrown) {
                failure = thrown;
                throw thrown;
            } finally {
                if (claimedOperation) {
                    try { afterSql(); }
                    catch (RuntimeException | Error cleanupFailure) {
                        if (failure == null) throw cleanupFailure;
                        if (failure != cleanupFailure) failure.addSuppressed(cleanupFailure);
                    }
                }
            }
        }

        public void beforeSql() { verifyCurrent(); }

        public void claimSql(SqlOperation operation) {
            verifyCurrent();
            if (claimed != null || operation == null || !permits(operation)) {
                throw new TenantLifecycleFenceException("辅助类型固定SQL超出原动作能力");
            }
            claimed = operation;
        }

        public void afterSql() {
            try {
                verifyCurrent();
                if (claimed == null) throw new TenantLifecycleFenceException("辅助类型SQL未处于已签发调用中");
            } finally {
                claimed = null;
            }
        }

        private boolean permits(SqlOperation operation) {
            return operation == SqlOperation.TYPE_LOCK
                ? !parent.actions.isEmpty()
                : switch (operation) {
                    case TYPE_STATUS_UPDATE -> action == Action.STATUS;
                    case TYPE_CUSTOM_NAME_UPDATE -> action == Action.CUSTOM_NAME;
                    case TYPE_GROUP_UPDATE -> action == Action.GROUP_SETTING;
                    case TYPE_LOCK -> false;
                };
        }

        private void verifyCurrent() {
            if (!active) throw new TenantLifecycleFenceException("辅助类型单动作能力已关闭");
            parent.verifyCurrent();
            if (!parent.actions.contains(action)) throw new TenantLifecycleFenceException("辅助类型动作能力与父事务不一致");
        }

        public String getAuxiliaryTypeLockTable() { return table(SqlOperation.TYPE_LOCK); }
        public String getAuxiliaryTypeStatusTable() { return table(SqlOperation.TYPE_STATUS_UPDATE); }
        public String getCustomNameTable() { return table(SqlOperation.TYPE_CUSTOM_NAME_UPDATE); }
        public String getAuxiliaryTypeGroupTable() { return table(SqlOperation.TYPE_GROUP_UPDATE); }

        private String table(SqlOperation operation) {
            verifyCurrent();
            if (claimed != operation) throw new TenantLifecycleFenceException("辅助类型表名未由当前SQL能力签发");
            return parent.tenantCode.toLowerCase(Locale.ROOT) + "_auxiliary_type";
        }

        @Override public void close() {
            active = false;
            claimed = null;
            if (ownsParent) parent.close();
        }
    }
}
