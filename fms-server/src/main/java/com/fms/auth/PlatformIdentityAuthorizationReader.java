package com.fms.auth;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.common.exception.BusinessException;
import com.fms.security.JwtUserPrincipal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** 仅以当前锁定的平台资料核验平台身份，不读取JWT权限快照或角色名称。 */
@Service
public class PlatformIdentityAuthorizationReader {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final PlatformIdentityProfileMapper mapper;
    private final DataSource primaryDataSource;
    private final PrimaryTransactionContexts transactionContexts;

    public PlatformIdentityAuthorizationReader(PlatformIdentityProfileMapper mapper, DataSource primaryDataSource) {
        this(mapper, primaryDataSource, null);
    }

    @Autowired
    public PlatformIdentityAuthorizationReader(PlatformIdentityProfileMapper mapper, DataSource primaryDataSource,
                                               PrimaryTransactionContexts transactionContexts) {
        this.mapper = Objects.requireNonNull(mapper);
        Objects.requireNonNull(primaryDataSource);
        if (transactionContexts != null && !transactionContexts.usesDataSource(primaryDataSource)) {
            throw new IllegalArgumentException("平台授权与原主事务数据源不一致");
        }
        this.transactionContexts = transactionContexts;
        this.primaryDataSource = transactionContexts == null ? primaryDataSource : transactionContexts.dataSource();
    }

    /** 在原主事务内签发固定企业查询授权，不创建或提交事务。 */
    public TenantQueryAuthorizer.PlatformScope openPlatformView() {
        return openPlatformRead(TenantQueryAuthorizer.PlatformRead.VIEW);
    }

    public TenantQueryAuthorizer.PlatformScope openPlatformRead(TenantQueryAuthorizer.PlatformRead action) {
        Objects.requireNonNull(action, "平台读取用途不能为空");
        if (transactionContexts == null) throw new IllegalStateException("缺少原主事务业务阶段组件");
        PrimaryTransactionContexts.CurrentTransaction current = transactionContexts.requireCurrent();
        try {
            requireReadCommittedPrimaryTransaction();
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            JwtUserPrincipal principal = requirePlatformPrincipal(authentication);
            ConnectionHolder holder = (ConnectionHolder) TransactionSynchronizationManager.getResource(primaryDataSource);
            PlatformReadScope scope = new PlatformReadScope(holder, authentication, principal, current, action);
            try {
                TransactionSynchronizationManager.registerSynchronization(scope.marker);
                scope.revalidate();
                return scope;
            } catch (RuntimeException | Error failure) {
                scope.close();
                throw failure;
            }
        } catch (RuntimeException | Error failure) {
            current.close();
            throw failure;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean currentPlatformAllows(String permission) {
        if (permission == null || permission.isBlank()) throw new IllegalArgumentException("平台权限不能为空");
        return requireCurrentPlatformProfile().permits(permission);
    }

    PlatformIdentityProfileRow currentWecomConfigurationProfile() {
        PlatformIdentityProfileRow row=requireCurrentPlatformProfile();
        if(!row.permits("wecom:config"))throw new BusinessException(3001,"无企微配置权限",HttpStatus.FORBIDDEN);
        return row;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void requireCurrentPlatformIdentity() {
        requireCurrentPlatformProfile();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PlatformManagementActor requireCurrentVoucherAuditActor() {
        PlatformIdentityProfileRow row = requireCurrentPlatformProfile();
        ServletRequestAttributes attributes = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        String clientIp = attributes == null || attributes.getRequest() == null
            ? null : attributes.getRequest().getRemoteAddr();
        if (clientIp == null || clientIp.isBlank()) {
            throw new IllegalStateException("凭证审计缺少可信连接来源");
        }
        return new PlatformManagementActor(row.userId(), row.username(), row.realName(), clientIp);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PlatformManagementActor requireCurrentVoucherPresetActor() {
        PlatformIdentityProfileRow row = requireCurrentPlatformProfile();
        if (!hasSystemAdminRole(mapper.lockRoleCodes(row.userId()))) {
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)
            || attributes.getRequest().getRemoteAddr() == null || attributes.getRequest().getRemoteAddr().isBlank()) {
            throw new IllegalStateException("平台业务凭证模板缺少可信连接来源");
        }
        return new PlatformManagementActor(row.userId(), row.username(), row.realName(),
            attributes.getRequest().getRemoteAddr());
    }

    /** 平台审计查询只接受当前锁定的系统管理员与本次实际动作。 */
    public PlatformManagementActor requireCurrentAuditActor(boolean export) {
        PlatformIdentityProfileRow row = requireCurrentPlatformProfile();
        if (!row.permits("audit:view") || export && !row.permits("audit:export")
            || !hasSystemAdminRole(mapper.lockRoleCodes(row.userId()))) {
            throw new BusinessException(3001, "无审计操作权限", HttpStatus.FORBIDDEN);
        }
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)
            || attributes.getRequest().getRemoteAddr() == null || attributes.getRequest().getRemoteAddr().isBlank()) {
            throw new IllegalStateException("平台审计读取缺少可信连接来源");
        }
        return new PlatformManagementActor(row.userId(), row.username(), row.realName(),
            attributes.getRequest().getRemoteAddr());
    }

    /** 预置维度只允许当前平台系统管理员，角色和直接权限均来自锁定的平台资料。 */
    public PlatformManagementActor requireCurrentAuxiliarySystemAdminActor() {
        return requireCurrentAuxiliaryPlatformActor("auxiliary:system_manage");
    }

    public PlatformManagementActor requireCurrentAuxiliaryRuleTemplateActor() {
        return requireCurrentAuxiliaryPlatformActor("auxiliary_rule_template:manage");
    }

    public PlatformManagementActor requireCurrentAssetCategoryPresetActor() {
        return requireCurrentSystemPresetActor("asset_category:system:manage", "平台资产分类预置");
    }

    private PlatformManagementActor requireCurrentAuxiliaryPlatformActor(String permission) {
        return requireCurrentSystemPresetActor(permission, "平台辅助核算配置");
    }

    private PlatformManagementActor requireCurrentSystemPresetActor(String permission, String purpose) {
        PlatformIdentityProfileRow row = requireCurrentPlatformProfile();
        if (!row.permits(permission) || !hasSystemAdminRole(mapper.lockRoleCodes(row.userId()))) {
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)
            || attributes.getRequest().getRemoteAddr() == null || attributes.getRequest().getRemoteAddr().isBlank()) {
            throw new IllegalStateException(purpose + "缺少可信连接来源");
        }
        return new PlatformManagementActor(row.userId(), row.username(), row.realName(),
            attributes.getRequest().getRemoteAddr());
    }

    /** 平台打印模板只在当前公共身份事实下读写，不进入任何企业模板作用域。 */
    public PlatformManagementActor requireCurrentPrintTemplateActor(boolean write) {
        PlatformIdentityProfileRow row = requireCurrentPlatformProfile();
        if (!row.permits("print_template:view") || (write && !row.permits("print_template:system:manage"))) {
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)
            || attributes.getRequest().getRemoteAddr() == null || attributes.getRequest().getRemoteAddr().isBlank()) {
            throw new IllegalStateException("平台打印模板缺少可信连接来源");
        }
        return new PlatformManagementActor(row.userId(), row.username(), row.realName(),
            attributes.getRequest().getRemoteAddr());
    }

    private static boolean hasSystemAdminRole(String roles) {
        if (roles == null) return false;
        try {
            var values = JSON.readTree(roles);
            if (values == null || !values.isArray()) return false;
            boolean systemAdmin = false;
            for (var value : values) {
                if (!value.isTextual() || value.textValue().isBlank()) return false;
                if ("system_admin".equals(value.textValue())) systemAdmin = true;
            }
            return systemAdmin;
        } catch (JsonProcessingException invalid) {
            return false;
        }
    }

    /** 报表模板平台审计主体：复用当前平台资料及可信HTTP对端，不借用凭证审计用途。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PlatformManagementActor requireCurrentReportTemplateActor() {
        PlatformIdentityProfileRow row = requireCurrentPlatformProfile();
        if (!row.permits("report:template_system_manage")) {
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
        ServletRequestAttributes attributes = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        String clientIp = attributes == null || attributes.getRequest() == null
            ? null : attributes.getRequest().getRemoteAddr();
        if (clientIp == null || clientIp.isBlank()) {
            throw new IllegalStateException("报表模板审计缺少可信连接来源");
        }
        return new PlatformManagementActor(row.userId(), row.username(), row.realName(), clientIp);
    }

    /** 科目预置审计须绑定该动作的已核写入事实和当前平台权限。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PlatformManagementActor requireCurrentSubjectPresetAuditActor(
        com.fms.tenant.TenantTableRouteService.SystemSubjectPresetScope scope) {
        if (scope == null) throw new IllegalArgumentException("科目预置审计作用域无效");
        scope.checkCurrentAuditActor();
        var action = scope.getAction();
        if (action != com.fms.tenant.TenantTableRouteService.SystemSubjectPresetAction.PUBLISH
            && action != com.fms.tenant.TenantTableRouteService.SystemSubjectPresetAction.CANCEL_PUBLISH
            && action != com.fms.tenant.TenantTableRouteService.SystemSubjectPresetAction.COPY_DRAFT
            && action != com.fms.tenant.TenantTableRouteService.SystemSubjectPresetAction.DRAFT_CONTENT
            && action != com.fms.tenant.TenantTableRouteService.SystemSubjectPresetAction.FIXED_PUBLISH) {
            throw new IllegalArgumentException("科目预置审计用途无效");
        }
        PlatformIdentityProfileRow row = requireCurrentPlatformProfile();
        if (!row.permits("subject:system_template_manage")) {
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)
            || attributes.getRequest() == null || attributes.getRequest().getRemoteAddr() == null
            || attributes.getRequest().getRemoteAddr().isBlank()) {
            throw new IllegalStateException("科目预置审计缺少可信连接来源");
        }
        scope.checkCurrentAuditActor();
        return new PlatformManagementActor(row.userId(), row.username(), row.realName(),
            attributes.getRequest().getRemoteAddr());
    }

    public TenantCreationActor requireCurrentTenantCreationActor(boolean automaticInitialization) {
        PlatformIdentityProfileRow row = requireCurrentPlatformProfile();
        if (!row.permits("tenant:create")
            || (automaticInitialization && !row.permits("tenant:initialize_auto"))) {
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
        ServletRequestAttributes attributes = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attributes == null || attributes.getRequest() == null
            || attributes.getRequest().getRemoteAddr() == null
            || attributes.getRequest().getRemoteAddr().isBlank()) {
            throw new IllegalStateException("企业创建缺少可信连接来源");
        }
        return new TenantCreationActor(row.userId(), row.username(), row.realName(),
            attributes.getRequest().getRemoteAddr());
    }

    /** 企业重置/删除平台审计只接受当前已核的平台身份及tenant:delete用途。 */
    public PlatformManagementActor requireCurrentTenantDestructiveActor() {
        PlatformIdentityProfileRow row = requireCurrentPlatformProfile();
        if (!row.permits("tenant:delete")) {
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
        ServletRequestAttributes attributes = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attributes == null || attributes.getRequest() == null
            || attributes.getRequest().getRemoteAddr() == null
            || attributes.getRequest().getRemoteAddr().isBlank()) {
            throw new IllegalStateException("企业生命周期审计缺少可信连接来源");
        }
        return new PlatformManagementActor(row.userId(), row.username(), row.realName(),
            attributes.getRequest().getRemoteAddr());
    }

    /** 仅取得本次企业启停的当前平台操作者。 */
    public PlatformManagementActor requireCurrentTenantStatusActor() {
        return requireCurrentTenantChangeActor("tenant:status");
    }

    /** 仅取得本次企业编辑的当前平台操作者。 */
    public PlatformManagementActor requireCurrentTenantEditActor() {
        return requireCurrentTenantChangeActor("tenant:edit");
    }

    /** 仅取得本次企业配置的当前平台操作者。 */
    public PlatformManagementActor requireCurrentTenantConfigActor() {
        return requireCurrentTenantChangeActor("tenant:config");
    }

    private PlatformManagementActor requireCurrentTenantChangeActor(String permission) {
        PlatformIdentityProfileRow row = requireCurrentPlatformProfile();
        if (!row.permits(permission)) {
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)
            || attributes.getRequest() == null || attributes.getRequest().getRemoteAddr() == null
            || attributes.getRequest().getRemoteAddr().isBlank()) {
            throw new IllegalStateException("企业变更缺少可信连接来源");
        }
        return new PlatformManagementActor(row.userId(), row.username(), row.realName(),
            attributes.getRequest().getRemoteAddr());
    }

    /** 仅从已授权的用户／角色管理追加scope重核平台审计主体。 */
    public PlatformManagementActor requireCurrentManagementActor(
        com.fms.tenant.TenantTableRouteService.ManagementAuditAppendScope scope) {
        if (scope == null || !scope.isPlatformActor()) {
            throw new IllegalArgumentException("平台管理审计scope无效");
        }
        scope.checkCurrentAction();
        Long expectedUserId = scope.getOperatorUserId();
        PlatformIdentityProfileRow row = requireCurrentPlatformProfile();
        if (expectedUserId == null || expectedUserId <= 0 || !expectedUserId.equals(row.userId())) {
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
        ServletRequestAttributes attributes = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attributes == null || attributes.getRequest() == null
            || attributes.getRequest().getRemoteAddr() == null
            || attributes.getRequest().getRemoteAddr().isBlank()) {
            throw new IllegalStateException("平台管理审计缺少可信连接来源");
        }
        scope.checkCurrentAction();
        return new PlatformManagementActor(row.userId(), row.username(), row.realName(),
            attributes.getRequest().getRemoteAddr());
    }

    private PlatformIdentityProfileRow requireCurrentPlatformProfile() {
        requireReadCommittedPrimaryTransaction();
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        JwtUserPrincipal principal = requirePlatformPrincipal(authentication);
        List<PlatformIdentityProfileRow> rows = mapper.lockCurrent(principal.userId());
        if (rows == null || rows.size() != 1) {
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
        PlatformIdentityProfileRow row = rows.getFirst();
        if (!Objects.equals(principal.userId(), row.userId())
            || !principal.username().equals(row.username())
            || !Integer.valueOf(1).equals(row.enabled())
            || !Integer.valueOf(0).equals(row.deleted())) {
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
        return row;
    }

    private static JwtUserPrincipal requirePlatformPrincipal(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()
            || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal)) {
            throw new BusinessException(2007, "未登录", HttpStatus.UNAUTHORIZED);
        }
        if (principal.userId() <= 0 || principal.username() == null || principal.username().isBlank()
            || principal.isCrossTenant() || !"system".equals(principal.tenantCode())
            || !"system".equals(principal.homeTenantCode())) {
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
        return principal;
    }

    /** 签发动作只在本次原主事务内有效，不携带企业表路由或其他动作权。 */
    private final class PlatformReadScope implements TenantQueryAuthorizer.PlatformScope {
        private final TenantQueryAuthorizer.PlatformRead action;
        private final ConnectionHolder holder;
        private final Connection connection;
        private final Authentication authentication;
        private final JwtUserPrincipal principal;
        private final PrimaryTransactionContexts.CurrentTransaction transaction;
        private final Thread thread = Thread.currentThread();
        private volatile boolean active = true;
        private final TransactionSynchronization marker = new TransactionSynchronization() {
            @Override public void suspend() { active = false; }
            // 提交后的回调仍可能持有原资源，必须在物理提交前熔断。
            @Override public void beforeCompletion() { active = false; }
            @Override public void afterCompletion(int status) { active = false; }
        };

        private PlatformReadScope(ConnectionHolder holder, Authentication authentication, JwtUserPrincipal principal,
                                  PrimaryTransactionContexts.CurrentTransaction transaction, TenantQueryAuthorizer.PlatformRead action) {
            this.action = action;
            this.holder = holder;
            this.connection = holder.getConnection();
            this.authentication = authentication;
            this.principal = principal;
            this.transaction = transaction;
        }

        @Override
        public void requireAction(TenantQueryAuthorizer.PlatformRead expected) {
            assertBound(connection);
            if (action != expected) {
                active = false;
                throw new IllegalStateException("平台读取用途与原签发动作不一致");
            }
        }

        @Override
        public long initializationReservationOwner() {
            requireAction(TenantQueryAuthorizer.PlatformRead.INITIALIZATION_RESULTS);
            return principal.userId();
        }

        @Override
        public com.fms.tenant.TenantDirectoryExport.Visibility exportVisibility() {
            requireAction(TenantQueryAuthorizer.PlatformRead.EXPORT);
            revalidate();
            // 只有可信平台主体的当前独立导出动作可采用正式目录的固定八列。
            return com.fms.tenant.TenantDirectoryExport.Visibility.formalDirectory();
        }

        @Override
        public void assertBound(Connection expectedConnection) {
            try {
                transaction.assertBound(expectedConnection);
                if (!active || thread != Thread.currentThread()
                    || !TransactionSynchronizationManager.isActualTransactionActive()
                    || !TransactionSynchronizationManager.isSynchronizationActive()
                    || TransactionSynchronizationManager.getResource(primaryDataSource) != holder
                    || holder.getConnection() != connection
                    || !TransactionSynchronizationManager.getSynchronizations().contains(marker)
                    || SecurityContextHolder.getContext().getAuthentication() != authentication
                    || !authentication.isAuthenticated() || authentication.getPrincipal() != principal) {
                    throw new IllegalStateException("平台查询授权范围已失效");
                }
                requireReadCommittedPrimaryTransaction();
                if (connection.getAutoCommit()) {
                    throw new IllegalStateException("平台查询授权必须绑定非自动提交的原主连接");
                }
            } catch (SQLException failure) {
                active = false;
                throw new IllegalStateException("平台查询授权无法核实原主连接状态");
            } catch (RuntimeException | Error failure) {
                active = false;
                throw failure;
            }
        }

        @Override
        public void revalidate() {
            try {
                assertBound(connection);
                PlatformIdentityProfileRow row = requireCurrentPlatformProfile();
                // 平台结果查看同时要求平台目录动作。本企结果范围使用独立的成员动作核验。
                if (!row.permits(action.permission()) || action == TenantQueryAuthorizer.PlatformRead.INITIALIZATION_RESULTS
                    && !row.permits("tenant:view")) {
                    throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
                }
                assertBound(connection);
            } catch (RuntimeException | Error failure) {
                active = false;
                throw failure;
            }
        }

        @Override
        public void close() {
            active = false;
            transaction.close();
        }
    }

    private void requireReadCommittedPrimaryTransaction() {
        Object resource = TransactionSynchronizationManager.getResource(primaryDataSource);
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()
            || !Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),
                Connection.TRANSACTION_READ_COMMITTED)
            || !(resource instanceof ConnectionHolder holder)) {
            throw new IllegalStateException("平台创建权限核验必须绑定READ_COMMITTED主事务");
        }
        Connection connection;
        try {
            connection = holder.getConnection();
        } catch (IllegalStateException missing) {
            throw new IllegalStateException("平台创建权限核验事务连接无效", missing);
        }
        try {
            if (connection.isClosed()
                || connection.getTransactionIsolation() != Connection.TRANSACTION_READ_COMMITTED) {
                throw new IllegalStateException("平台创建权限核验事务连接或隔离级别无效");
            }
        } catch (SQLException invalid) {
            throw new IllegalStateException("平台创建权限核验事务连接无效");
        }
    }

    /** 只保存平台审计所需快照；不携带权限或可序列化认证对象。 */
    public static final class TenantCreationActor {
        private final Long userId;
        private final String username;
        private final String realName;
        private final String clientIp;

        private TenantCreationActor(Long userId, String username, String realName, String clientIp) {
            if (userId == null || userId <= 0 || username == null || username.isBlank()
                || !StandardCharsets.UTF_8.newEncoder().canEncode(username)
                || realName != null && !StandardCharsets.UTF_8.newEncoder().canEncode(realName)
                || clientIp == null || clientIp.isBlank()) {
                throw new IllegalArgumentException("企业创建操作者资料无效");
            }
            this.userId = userId;
            this.username = username;
            this.realName = realName;
            this.clientIp = clientIp;
        }

        public Long userId() { return userId; }
        public String username() { return username; }
        public String realName() { return realName; }
        public String clientIp() { return clientIp; }

        @Override
        public String toString() { return "TenantCreationActor[平台操作者资料不回显]"; }
    }

    /** 平台审计只持有公共资料行已核实的操作者标量，不携带权限列表。 */
    public static final class PlatformManagementActor {
        private final Long userId;
        private final String username;
        private final String realName;
        private final String clientIp;

        private PlatformManagementActor(Long userId, String username, String realName, String clientIp) {
            if (userId == null || userId <= 0 || username == null || username.isBlank()
                || !StandardCharsets.UTF_8.newEncoder().canEncode(username)
                || realName != null && !StandardCharsets.UTF_8.newEncoder().canEncode(realName)
                || clientIp == null || clientIp.isBlank()) {
                throw new IllegalArgumentException("平台管理审计操作者资料无效");
            }
            this.userId = userId;
            this.username = username;
            this.realName = realName;
            this.clientIp = clientIp;
        }

        public Long userId() { return userId; }
        public String username() { return username; }
        public String realName() { return realName; }
        public String clientIp() { return clientIp; }

        @Override public String toString() { return "PlatformManagementActor[平台操作者资料不回显]"; }
    }
}
