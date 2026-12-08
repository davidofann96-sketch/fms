package com.fms.auth;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonIgnoreType;
import com.fms.common.exception.BusinessException;
import com.fms.security.JwtUserPrincipal;
import com.fms.tenant.TenantDirectoryMapper;
import com.fms.tenant.TenantLifecycleFenceException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.ExecutorType;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.SqlSessionHolder;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 企业查询组合适配；沿平台权威及本人完整成员/角色接口，不另解析权限。 */
@Service
public class CurrentPlatformTenantQueryAuthorizer implements TenantQueryAuthorizer, TrustedTenantAccess {
    private final PlatformIdentityAuthorizationReader identities;
    private final PrimaryTransactionContexts contexts;
    private final SqlSessionFactory factory;
    private final Configuration configuration;
    private final Environment environment;
    private final Object homeGrantKey = new Object();

    /** 保留已存在的纯平台程序调用；此构造不提供本企资格入口。 */
    public CurrentPlatformTenantQueryAuthorizer(PlatformIdentityAuthorizationReader identities) { this(identities, null, null); }

    @Autowired
    public CurrentPlatformTenantQueryAuthorizer(PlatformIdentityAuthorizationReader identities,
            PrimaryTransactionContexts contexts, SqlSessionFactory factory) {
        this.identities = Objects.requireNonNull(identities);
        if ((contexts == null) != (factory == null)) throw new IllegalArgumentException("本企查询主上下文与会话工厂必须同时提供");
        this.contexts = contexts;
        this.factory = factory;
        configuration = factory == null ? null : factory.getConfiguration();
        environment = configuration == null ? null : configuration.getEnvironment();
        if (factory != null) requireFactory();
    }

    @Override public PlatformScope openPlatformView() { return identities.openPlatformView(); }
    @Override public PlatformScope openPlatformRead(PlatformRead action) { return identities.openPlatformRead(action); }

    /** 共享投影只承接已经锁后核验的本企目标搜索范围，不签发其他动作或WRITE。 */
    @Override
    public TenantGrant requireCurrent(String actionCode, AccessMode mode) {
        if (!"cross:manage".equals(actionCode) || mode != AccessMode.READ) {
            throw new BusinessException(3001, "当前读取范围不授予该动作或模式", org.springframework.http.HttpStatus.FORBIDDEN);
        }
        requireFactory();
        Object bound = TransactionSynchronizationManager.getResource(homeGrantKey);
        if (!(bound instanceof CurrentHomeScope scope) || scope.locator.owner != this) {
            throw new IllegalStateException("缺少本次已核验的本企目标搜索范围");
        }
        var grant = new HomeTenantGrant(this, scope);
        grant.requireCurrent();
        return grant;
    }

    private void publishHomeGrantScope(CurrentHomeScope scope) {
        if (TransactionSynchronizationManager.hasResource(homeGrantKey)) {
            throw new IllegalStateException("本企目标搜索范围不能重叠绑定");
        }
        TransactionSynchronizationManager.bindResource(homeGrantKey, scope);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            private void expire() {
                scope.close();
                TransactionSynchronizationManager.unbindResourceIfPossible(homeGrantKey);
            }
            @Override public void suspend() { expire(); }
            @Override public void beforeCompletion() { expire(); }
            @Override public void afterCompletion(int status) { expire(); }
        });
    }

    private void requireFactory() {
        if (contexts == null || factory == null || configuration == null || environment == null
            || factory.getConfiguration() != configuration || configuration.getEnvironment() != environment
            || !contexts.usesDataSource(environment.getDataSource())
            || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)) {
            throw new IllegalStateException("本企查询需要原主库Spring受管会话工厂");
        }
    }

    @Override
    public HomeLocator locateHome(PrimaryTransactionContexts owner, SqlSessionFactory expectedFactory) {
        return locateHome(owner, expectedFactory, false);
    }

    @Override
    public HomeLocator locateCrossTargetHome(PrimaryTransactionContexts owner, SqlSessionFactory expectedFactory) {
        return locateHome(owner, expectedFactory, true);
    }

    private HomeLocator locateHome(PrimaryTransactionContexts owner, SqlSessionFactory expectedFactory, boolean crossTarget) {
        requireFactory();
        if (contexts != owner || factory != expectedFactory) throw new IllegalStateException("本企查询主上下文或工厂不一致");
        var phase = contexts.requireCurrent();
        try {
            Object resource = TransactionSynchronizationManager.getResource(factory);
            if (!(resource instanceof SqlSessionHolder holder) || !holder.isSynchronizedWithTransaction()
                || holder.getExecutorType() != ExecutorType.SIMPLE || holder.getSqlSession() == null
                || holder.getSqlSession().getConfiguration() != configuration) {
                throw new IllegalStateException("本企查询缺少调用方持有的原同步SIMPLE会话");
            }
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            if (crossTarget && (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof JwtUserPrincipal subject)
                || subject.isCrossTenant() || "system".equalsIgnoreCase(subject.homeTenantCode())
                || "system".equalsIgnoreCase(subject.tenantCode()) || !Objects.equals(subject.homeTenantCode(), subject.tenantCode()))) {
                throw new BusinessException(3001, "当前范围不能管理本企授权", org.springframework.http.HttpStatus.FORBIDDEN);
            }
            if (!crossTarget && authentication != null && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof JwtUserPrincipal subject && !subject.isCrossTenant()
                && "system".equalsIgnoreCase(subject.homeTenantCode()) && "system".equalsIgnoreCase(subject.tenantCode())) {
                throw new BusinessException(3001, "平台会话不能查看本企信息", org.springframework.http.HttpStatus.FORBIDDEN);
            }
            var principal = CurrentTenantMemberReader.currentHomePrincipalForLocation();
            var locator = new HomeLocator(this, phase, holder, authentication, principal);
            locator.requireCurrent();
            return locator;
        } catch (RuntimeException | Error failure) { phase.close(); throw failure; }
    }

    @Override
    public HomeScope openHomeSummary(HomeLocator locator, Long expectedTenantId, String expectedTenantCode) {
        return openHome(locator, expectedTenantId, expectedTenantCode, HomeRead.SUMMARY);
    }

    @Override
    public HomeScope openHomeTheme(HomeLocator locator, Long expectedTenantId, String expectedTenantCode) {
        Objects.requireNonNull(locator).requireCurrent();
        if (locator.principal.isCrossTenant() || !locator.principal.tenantCode().equals(locator.principal.homeTenantCode())) {
            throw new BusinessException(3001, "当前会话不能读取企业外观配置", org.springframework.http.HttpStatus.FORBIDDEN);
        }
        return openHome(locator, expectedTenantId, expectedTenantCode, HomeRead.THEME);
    }

    @Override
    public HomeScope openCrossTargetSearch(HomeLocator locator, Long expectedTenantId, String expectedTenantCode) {
        Objects.requireNonNull(locator).requireCurrent();
        if (locator.principal.isCrossTenant() || !locator.principal.tenantCode().equals(locator.principal.homeTenantCode())) {
            throw new BusinessException(3001, "当前范围不能管理本企授权", org.springframework.http.HttpStatus.FORBIDDEN);
        }
        return openHome(locator, expectedTenantId, expectedTenantCode, HomeRead.CROSS_TARGET_SEARCH);
    }

    @Override
    public HomeScope openHomeInitializationResults(HomeLocator locator, Long expectedTenantId, String expectedTenantCode) {
        return openHome(locator, expectedTenantId, expectedTenantCode, HomeRead.INITIALIZATION_RESULTS);
    }

    public HomeScope openHomeInitializationOperation(HomeLocator locator, Long expectedTenantId, String expectedTenantCode,
        HomeRead action) {
        if (action != HomeRead.MANUAL_INITIALIZATION_OPERATION && action != HomeRead.RETRY_INITIALIZATION_OPERATION) {
            throw new IllegalArgumentException("不支持的原初始化操作查看用途");
        }
        return openHome(locator, expectedTenantId, expectedTenantCode, action);
    }

    private HomeScope openHome(HomeLocator locator, Long expectedTenantId, String expectedTenantCode, HomeRead purpose) {
        Objects.requireNonNull(locator).requireCurrent();
        if (locator.owner != this || expectedTenantId == null || expectedTenantId <= 0
            || !locator.principal.homeTenantCode().equals(expectedTenantCode)) throw new IllegalStateException("本企定位与锁定目标不一致");
        var session = locator.session;
        var members = new CurrentTenantMemberReader(contexts.dataSource(), session.getMapper(TenantDirectoryMapper.class),
            session.getMapper(TenantMemberIdentityMapper.class));
        CurrentTenantMemberReader.HomeUserReadScope home = null;
        CurrentHomeScope scope = null;
        try {
            home = members.openHomeUserReadScope();
            locator.requireCurrent();
            if (!expectedTenantId.equals(home.member().getTenantId()) || !expectedTenantCode.equals(home.getHomeTenantCode())) {
                throw new TenantLifecycleFenceException("本企已锁目录与当前成员身份不一致");
            }
            var permissions = new CurrentTenantEffectivePermissionsReader(members, session.getMapper(TenantRolePermissionFactsMapper.class));
            scope = new CurrentHomeScope(locator, home, expectedTenantId, expectedTenantCode, permissions, purpose);
            var locks = session.getMapper(TenantQueryAuthorizationLockMapper.class);
            scope.requireLockedUser(locks.lockMember(scope));
            scope.requireLockedUser(locks.lockUser(scope));
            if (purpose == HomeRead.THEME) {
                scope.available = true;
                scope.ready = true;
                return scope;
            }
            var candidates = scope.readRoles();
            scope.candidates = roleKeys(candidates);
            for (var role : scope.candidates) {
                var locked = locks.lockRole(scope, role.id(), role.code().getBytes(StandardCharsets.UTF_8));
                scope.requireCurrent();
                if (locked == null || locked.size() != 1 || locked.getFirst() == null
                    || !role.id().equals(locked.getFirst().id())
                    || !Arrays.equals(role.code().getBytes(StandardCharsets.UTF_8), locked.getFirst().code())) {
                    throw new TenantLifecycleFenceException("本企当前角色锁读结果缺失或矛盾");
                }
            }
            var finalRoles = scope.readRoles();
            if (!scope.candidates.equals(roleKeys(finalRoles))) { scope.changed = true; throw new RoleReferencesChanged(); }
            scope.available = scope.qualifies(finalRoles);
            scope.initializationRetryAvailable = purpose == HomeRead.INITIALIZATION_RESULTS && scope.available
                && !locator.principal.isCrossTenant() && finalRoles.forAction("tenant:initialize_retry").isPresent();
            scope.ready = true;
            if (purpose == HomeRead.CROSS_TARGET_SEARCH && !scope.available) {
                throw new BusinessException(3001, "无操作权限", org.springframework.http.HttpStatus.FORBIDDEN);
            }
            scope.requireCurrent();
            if (purpose == HomeRead.CROSS_TARGET_SEARCH) publishHomeGrantScope(scope);
            return scope;
        } catch (RuntimeException | Error failure) {
            if (scope != null) scope.close(); else if (home != null) home.close();
            locator.requireCurrent();
            if (failure instanceof RoleReferencesChanged changed) throw changed;
            if (failure instanceof Error fatal) throw fatal;
            if (failure instanceof CurrentTenantMemberReader.MembershipRevokedException revoked) throw revoked;
            if (failure instanceof BusinessException business && business.code() == 3001) throw business;
            throw authorityFailure();
        }
    }

    private static BusinessException authorityFailure() {
        return new BusinessException(1090, "企业查询来源暂不可核，请稍后重试", org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE);
    }

    private static boolean companyAdministrator(CurrentTenantEffectivePermissionsReader.CurrentHomePermissions permissions) {
        return permissions.roles().stream().anyMatch(role -> role.enabled() && "company_admin".equals(role.roleCode()));
    }

    private static List<RoleKey> roleKeys(CurrentTenantEffectivePermissionsReader.CurrentHomePermissions permissions) {
        var keys = new ArrayList<RoleKey>();
        var ids = new HashSet<Long>();
        var codes = new HashSet<String>();
        for (var role : permissions.roles()) {
            if (role == null || role.roleId() == null || role.roleId() <= 0 || role.roleCode() == null
                || !ids.add(role.roleId()) || !codes.add(role.roleCode())) throw new TenantLifecycleFenceException("本企当前角色引用缺失或重复");
            keys.add(new RoleKey(role.roleId(), role.roleCode()));
        }
        keys.sort(Comparator.comparing(RoleKey::code, (String first, String second) -> Arrays.compareUnsigned(
            first.getBytes(StandardCharsets.UTF_8), second.getBytes(StandardCharsets.UTF_8))).thenComparing(RoleKey::id));
        return List.copyOf(keys);
    }

    record RoleKey(Long id, String code) {}
    record RoleLockRow(Long id, byte[] code) {}
    record UserLockRow(Long tenantId, Long userId, byte[] username, Integer enabled, Integer deleted) {}

    @JsonIgnoreType
    @JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.NONE, getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE)
    /** 只固定原主体、主事务和会话用于定位，不授业务权限；由本适配私有签发。 */
    public static final class HomeLocator implements AutoCloseable {
        private final CurrentPlatformTenantQueryAuthorizer owner;
        private final PrimaryTransactionContexts.CurrentTransaction phase;
        private final SqlSessionHolder holder;
        private final SqlSession session;
        private final Connection connection;
        private final Authentication authentication;
        private final JwtUserPrincipal principal;
        private final Thread thread = Thread.currentThread();
        private volatile boolean active = true;
        private HomeLocator(CurrentPlatformTenantQueryAuthorizer owner, PrimaryTransactionContexts.CurrentTransaction phase,
                SqlSessionHolder holder, Authentication authentication, JwtUserPrincipal principal) {
            this.owner = owner;
            this.phase = phase;
            this.holder = holder;
            this.session = holder.getSqlSession();
            this.connection = session.getConnection();
            this.authentication = authentication;
            this.principal = principal;
        }
        private void requireCurrent() {
            try {
                if (!active || thread != Thread.currentThread()) throw new IllegalStateException("本企定位窗口已失效");
                phase.assertBound(connection);
                owner.requireFactory();
                if (TransactionSynchronizationManager.getResource(owner.factory) != holder || holder.getSqlSession() != session
                    || !holder.isSynchronizedWithTransaction() || holder.getExecutorType() != ExecutorType.SIMPLE
                    || session.getConfiguration() != owner.configuration
                    || SecurityContextHolder.getContext().getAuthentication() != authentication
                    || authentication == null || !authentication.isAuthenticated() || authentication.getPrincipal() != principal) {
                    throw new IllegalStateException("本企定位原主体或会话绑定已变化");
                }
                phase.assertBound(session.getConnection());
            } catch (RuntimeException | Error failure) { active = false; throw failure; }
        }
        public String tenantCode() { requireCurrent(); return principal.homeTenantCode(); }
        @Override public void close() { active = false; phase.close(); }
    }

    @JsonIgnoreType
    @JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.NONE, getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE)
    /** 原主窗口内的本企资格；仅原适配创建，关闭及任何真实绑定失败均不可复活。 */
    public static final class CurrentHomeScope implements HomeScope {
        private final HomeLocator locator;
        private final HomeRead purpose;
        private final CurrentTenantMemberReader.HomeUserReadScope home;
        private final Long tenantId;
        private final String tenantCode;
        private final CurrentTenantEffectivePermissionsReader permissions;
        private List<RoleKey> candidates = List.of();
        private boolean available;
        private boolean initializationRetryAvailable;
        private boolean ready;
        private volatile boolean active = true;
        private volatile boolean invalid;
        private volatile boolean changed;
        private CurrentHomeScope(HomeLocator locator, CurrentTenantMemberReader.HomeUserReadScope home, Long tenantId,
                String tenantCode, CurrentTenantEffectivePermissionsReader permissions, HomeRead purpose) {
            this.locator = locator;
            this.purpose = purpose;
            this.home = home;
            this.tenantId = tenantId;
            this.tenantCode = tenantCode;
            this.permissions = permissions;
            requireCurrent();
        }
        private void requireCurrent() {
            try {
                if (!active || invalid) throw new IllegalStateException("本企查询资格窗口已失效");
                locator.requireCurrent();
                CurrentTenantMemberReader.HomeUserReadScope.require(home);
                locator.phase.assertBound(home.connection());
                if (!tenantId.equals(home.member().getTenantId()) || !tenantCode.equals(home.getHomeTenantCode())) {
                    throw new TenantLifecycleFenceException("本企查询稳定目标变化");
                }
            } catch (RuntimeException | Error failure) { invalid = true; throw failure; }
            if (changed) throw new RoleReferencesChanged();
        }
        private CurrentTenantEffectivePermissionsReader.CurrentHomePermissions readRoles() {
            requireCurrent();
            var result = permissions.readCurrentHomePermissions(home);
            requireCurrent();
            if (!tenantCode.equals(result.homeTenantCode()) || !home.getUserId().equals(result.userId())) {
                invalid = true;
                throw new TenantLifecycleFenceException("本企完整角色事实不属于当前主体");
            }
            return result;
        }
        private void requireLockedUser(List<UserLockRow> rows) {
            requireCurrent();
            if (rows == null || rows.size() != 1 || rows.getFirst() == null) throw new TenantLifecycleFenceException("本企成员或资料锁读缺失或重复");
            var row = rows.getFirst();
            String memberUsername = locator.principal.wecomSession() != null
                && "wecom-session".equals(locator.principal.authenticationSource())
                ? locator.principal.wecomSession().memberUsername() : locator.principal.username();
            if (!tenantId.equals(row.tenantId()) || !home.getUserId().equals(row.userId())
                || memberUsername == null || !Arrays.equals(memberUsername.getBytes(StandardCharsets.UTF_8), row.username())
                || row.enabled() == null || row.deleted() == null || row.enabled() < 0 || row.enabled() > 1
                || row.deleted() < 0 || row.deleted() > 1) throw new TenantLifecycleFenceException("本企成员或资料锁读身份矛盾");
            if (row.enabled() != 1 || row.deleted() != 0) throw new TenantLifecycleFenceException("本人企业成员已停用或软移除");
        }
        public static CurrentHomeScope require(CurrentHomeScope scope) {
            if (scope == null) throw new IllegalStateException("本企查询资格范围缺失");
            scope.requireCurrent();
            return scope;
        }
        public static CurrentHomeScope requireRole(CurrentHomeScope scope, Long roleId, byte[] roleCode) {
            require(scope);
            if (scope.candidates.stream().noneMatch(role -> role.id().equals(roleId)
                && Arrays.equals(role.code().getBytes(StandardCharsets.UTF_8), roleCode))) {
                scope.invalid = true;
                throw new IllegalStateException("角色锁不属于本次本人引用集合");
            }
            return scope;
        }
        public Long getTenantId() { requireCurrent(); return tenantId; }
        public Long getUserId() { requireCurrent(); return home.getUserId(); }
        public String getUserTable() { requireCurrent(); return home.getUserTable(); }
        public String getRoleTable() { requireCurrent(); return home.getRoleTable(); }
        public void requireCrossTargetAll() {
            requirePurpose(HomeRead.CROSS_TARGET_SEARCH);
            if (!ready) throw new IllegalStateException("本企查询资格尚未完成锁后核验");
            var current = readRoles();
            if (!candidates.equals(roleKeys(current))) { changed = true; throw new RoleReferencesChanged(); }
            if (current.forAction("cross:manage").filter(grant -> grant.dataScope() == com.fms.role.DataScope.ALL).isEmpty()) {
                throw new BusinessException(3001, "无操作权限", org.springframework.http.HttpStatus.FORBIDDEN);
            }
            requireCurrent();
        }
        private boolean qualifies(CurrentTenantEffectivePermissionsReader.CurrentHomePermissions current) {
            return switch (purpose) {
                case SUMMARY -> companyAdministrator(current);
                case INITIALIZATION_RESULTS -> current.forAction("tenant:initialize_view").isPresent();
                case MANUAL_INITIALIZATION_OPERATION -> current.forAction("tenant:initialize_manual").isPresent();
                case RETRY_INITIALIZATION_OPERATION -> current.forAction("tenant:initialize_retry").isPresent();
                case CROSS_TARGET_SEARCH -> current.forAction("cross:manage").isPresent();
                case THEME -> throw new IllegalStateException("主题读取按成员身份单独核验");
            };
        }
        @Override public void requirePurpose(HomeRead expected) {
            requireCurrent();
            if (purpose != expected) {
                invalid = true;
                throw new IllegalStateException("本企读取用途与原签发范围不一致");
            }
        }
        @Override public boolean available() {
            requireCurrent();
            if (!ready) throw new IllegalStateException("本企查询资格尚未完成锁后核验");
            return available;
        }
        public boolean initializationRetryAvailable() {
            requirePurpose(HomeRead.INITIALIZATION_RESULTS);
            return available() && initializationRetryAvailable;
        }
        /** 提示只发给当前本企且同时有查看和重试权的主体，原查看资格仍单独校验。 */
        public boolean revalidateInitializationRetry() {
            return initializationRetryAvailable()
                && revalidateRoles().forAction("tenant:initialize_retry").isPresent();
        }
        @Override public void assertBound(Connection expected) {
            requireCurrent();
            try { locator.phase.assertBound(expected); }
            catch (RuntimeException | Error failure) { invalid = true; throw failure; }
            requireCurrent();
        }
        @Override public void revalidate() {
            requireCurrent();
            if (purpose == HomeRead.THEME) {
                var locks = locator.session.getMapper(TenantQueryAuthorizationLockMapper.class);
                requireLockedUser(locks.lockMember(this));
                requireLockedUser(locks.lockUser(this));
                return;
            }
            revalidateRoles();
        }
        private CurrentTenantEffectivePermissionsReader.CurrentHomePermissions revalidateRoles() {
            try {
                var current = readRoles();
                if (!candidates.equals(roleKeys(current))) { changed = true; throw new RoleReferencesChanged(); }
                if (qualifies(current) != available) {
                    throw new BusinessException(3001, "本企查询资格已变化", org.springframework.http.HttpStatus.FORBIDDEN);
                }
                requireCurrent();
                return current;
            } catch (RoleReferencesChanged changedReference) { throw changedReference; }
            catch (RuntimeException | Error failure) {
                invalid = true;
                locator.requireCurrent();
                if (failure instanceof Error fatal) throw fatal;
                if (failure instanceof BusinessException business && business.code() == 3001) {
                    throw new BusinessException(3001, "本企查询资格已变化", org.springframework.http.HttpStatus.FORBIDDEN);
                }
                throw authorityFailure();
            }
        }
        @Override public void close() {
            active = false;
            home.close();
            Object key = locator.owner.homeGrantKey;
            if (TransactionSynchronizationManager.getResource(key) == this) {
                TransactionSynchronizationManager.unbindResource(key);
            }
        }
    }

    @JsonIgnoreType
    @JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.NONE, getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE)
    private static final class HomeTenantGrant implements TenantGrant {
        private final CurrentPlatformTenantQueryAuthorizer owner;
        private final CurrentHomeScope scope;
        private final Thread thread = Thread.currentThread();
        private volatile boolean active = true;
        private HomeTenantGrant(CurrentPlatformTenantQueryAuthorizer owner, CurrentHomeScope scope) {
            this.owner = owner;
            this.scope = scope;
        }
        private void requireCurrent() {
            try {
                if (!active || thread != Thread.currentThread()
                    || TransactionSynchronizationManager.getResource(owner.homeGrantKey) != scope) {
                    throw new IllegalStateException("共享本企读取授权已失效");
                }
                scope.requirePurpose(HomeRead.CROSS_TARGET_SEARCH);
                if (!scope.available()) throw new IllegalStateException("本企读取授权尚未通过锁后核验");
            } catch (RuntimeException | Error failure) { active = false; throw failure; }
        }
        @Override public String tenantId() { requireCurrent(); return scope.tenantId.toString(); }
        @Override public String tenantCode() { requireCurrent(); return scope.tenantCode; }
        @Override public String subjectType() { requireCurrent(); return "USER"; }
        @Override public String subjectId() { requireCurrent(); return scope.getUserId().toString(); }
        @Override public void revalidate() {
            try { requireCurrent(); scope.revalidate(); requireCurrent(); }
            catch (RuntimeException | Error failure) { active = false; throw failure; }
        }
        @Override public void close() { active = false; }
    }

    public static final class RoleReferencesChanged extends RuntimeException {
        private RoleReferencesChanged() { super("本企角色引用变化，需结束原事务后重新核验"); }
    }
}
