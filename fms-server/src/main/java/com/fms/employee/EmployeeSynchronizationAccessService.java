package com.fms.employee;

import com.fms.security.PermissionService;
import com.fms.tenant.TenantCodeValidator;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService;
import java.sql.Connection;
import java.util.List;
import java.util.Locale;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 普通员工同步的企业写入及审计能力，不能用于首次登录。 */
@Service
public class EmployeeSynchronizationAccessService {
    private static final String PERMISSION = "wecom:sync";
    private final TenantTableRouteService routes;
    private final PermissionService permissions;

    public EmployeeSynchronizationAccessService(TenantTableRouteService routes, PermissionService permissions) {
        this.routes = routes;
        this.permissions = permissions;
    }

    public Access forSynchronization() {
        permissions.require(PERMISSION);
        Access access = new Access(routes.currentExclusiveWrite(), permissions);
        access.getEmployeeLockTable();
        return access;
    }

    public static final class Access {
        private final TenantTableRouteService.BusinessWriteRoute core;
        private final PermissionService permissions;
        private SqlSessionTemplate mapperSession;
        private Connection mapperConnection;
        private boolean auditRequired;
        private EmployeeSynchronizationAuditWriter.Command auditCommand;
        private boolean identityClaimed;
        private boolean identityLocked;
        private boolean appendClaimed;
        private boolean appended;

        private Access(TenantTableRouteService.BusinessWriteRoute core, PermissionService permissions) {
            this.core = core;
            this.permissions = permissions;
        }

        public String getEmployeeLockTable() { return table(); }
        public String getEmployeeIdAllocationTable() { return table(); }
        public String getEmployeeInsertTable() { return table(); }
        public String getEmployeeUpdateTable() { return table(); }
        public String getEmployeeTypeLookupTable() { return table("auxiliary_type"); }
        public String getEmployeeValueLookupTable() { return table("auxiliary_value"); }
        public String getEmployeeValueInsertTable() { return table("auxiliary_value"); }
        public String getEmployeeValueNameUpdateTable() { return table("auxiliary_value"); }
        public String getEmployeeValueNameVersionTable() { return table("schema_version"); }
        public String getAuditIdentityGuardTable() {
            if (!identityClaimed || identityLocked) throw invalidAudit();
            return auditTable("audit_identity_guard");
        }

        public String getAuditAppendTable() {
            if (!appendClaimed || appended) throw invalidAudit();
            return auditTable("audit_event");
        }

        /** 本次可信目录原编码，只供审计身份核对与快照，不作请求方选表输入。 */
        public String getLogicalTenantCode() {
            return auditCommand == null ? checkedTenantCode() : core.getTenantCode();
        }

        void bindMapperSession(SqlSessionTemplate sessions) {
            if (mapperSession != null && mapperSession != sessions) throw invalidAudit();
            core.requireMapperSession(sessions);
            Connection physical = DataSourceUtils.getTargetConnection(sessions.getConnection());
            if (mapperConnection != null && mapperConnection != physical) throw invalidAudit();
            mapperSession = sessions;
            mapperConnection = physical;
        }

        void requireAuditBeforeCommit() {
            if (auditRequired || !TransactionSynchronizationManager.isSynchronizationActive()
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw invalidAudit();
            checkedTenantCode();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void beforeCommit(boolean readOnly) {
                    if (readOnly || !appended || auditCommand.requireAuditAccess() != Access.this) throw invalidAudit();
                    if (mapperSession != null) bindMapperSession(mapperSession);
                }
            });
            auditRequired = true;
        }

        void freezeAudit(EmployeeSynchronizationAuditWriter.Command command) {
            if (!auditRequired || auditCommand != null || command == null || command.requireAuditAccess() != this) {
                throw invalidAudit();
            }
            auditCommand = command;
        }

        void claimAuditIdentity(EmployeeSynchronizationAuditWriter.Command command) {
            if (command != auditCommand || identityClaimed) throw invalidAudit();
            identityClaimed = true;
        }

        void confirmAuditIdentity(List<Integer> rows) {
            if (!identityClaimed || identityLocked || !List.of(1).equals(rows)) throw invalidAudit();
            identityLocked = true;
        }

        void claimAuditAppend(EmployeeSynchronizationAuditWriter.Command command) {
            if (command != auditCommand || !identityLocked || appendClaimed) throw invalidAudit();
            appendClaimed = true;
        }

        void completeAudit(EmployeeSynchronizationAuditWriter.Command command, int count) {
            if (command != auditCommand || !appendClaimed || appended || count != 1 || command.requireAuditAccess() != this) {
                throw invalidAudit();
            }
            if (mapperSession != null) bindMapperSession(mapperSession);
            appended = true;
        }

        private String auditTable(String fixedSuffix) {
            if (auditCommand == null || auditCommand.requireAuditAccess() != this) throw invalidAudit();
            return core.getTenantCode().toLowerCase(Locale.ROOT) + "_" + fixedSuffix;
        }

        private String table() {
            return table("employee");
        }

        private String table(String fixedSuffix) {
            if (auditCommand != null) throw invalidAudit();
            return checkedTenantCode().toLowerCase(Locale.ROOT) + "_" + fixedSuffix;
        }

        private static TenantLifecycleFenceException invalidAudit() {
            return new TenantLifecycleFenceException("员工同步必须在原主事务完成企业成功审计");
        }

        private String checkedTenantCode() {
            // 先核验原核心的身份、线程及主事务连接，不能缓存脱离事务的表名。
            String tenantCode = core.getTenantCode();
            permissions.require(PERMISSION);
            try {
                TenantCodeValidator.requireValid(tenantCode);
            } catch (IllegalArgumentException invalid) {
                throw new TenantLifecycleFenceException("员工表组企业编码无效");
            }
            return tenantCode;
        }
    }
}
