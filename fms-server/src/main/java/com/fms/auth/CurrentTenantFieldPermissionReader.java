package com.fms.auth;

import com.fms.common.exception.BusinessException;
import com.fms.role.DataScope;
import com.fms.security.JwtUserPrincipal;
import com.fms.tenant.TenantDirectoryMapper;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessAction;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import com.fms.voucher.VoucherAuditFieldCatalog;
import java.sql.Connection;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.ExecutorType;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.SqlSessionHolder;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.SqlSessionUtils;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 仅计算本人home企业当前动作角色的字段规则；不是可信授权或业务SQL范围。 */
@Service
public final class CurrentTenantFieldPermissionReader {
    private final PrimaryTransactionContexts contexts;
    private final SqlSessionFactory sessionFactory;
    private final Configuration configuration;
    private final Environment environment;

    public CurrentTenantFieldPermissionReader(PrimaryTransactionContexts contexts, SqlSessionFactory sessionFactory) {
        this.contexts = Objects.requireNonNull(contexts);
        this.sessionFactory = Objects.requireNonNull(sessionFactory);
        this.configuration = sessionFactory.getConfiguration();
        this.environment = configuration == null ? null : configuration.getEnvironment();
        if (!sameFactory()) throw new IllegalArgumentException("字段读取需要同一主库Spring受管会话工厂");
    }

    public RoleFieldPermissionPolicy readCurrentHomeFields(String actionCode, String resourceCode, Set<String> requiredFields) {
        CurrentHomeFieldFacts facts = readFacts(actionCode, resourceCode, requiredFields, null);
        Set<Long> roleIds = new TreeSet<>();
        facts.grant().grantingRoles().forEach(role -> roleIds.add(role.roleId()));
        return RoleFieldPermissionPolicy.resolve(resourceCode, roleIds, requiredFields, facts.rules());
    }

    public CurrentHomeFieldFacts readCurrentEmployeeRealNameFacts(SqlSessionTemplate expected) {
        if (expected == null) throw new IllegalArgumentException("员工姓名规则缺少原会话模板");
        return readFacts("employee:view", "employee", Set.of("real_name"), expected);
    }

    /** 全企业对象的字段级别只能由具有该对象范围的角色提供。 */
    public RoleFieldPermissionPolicy readCurrentAllScopeFields(String actionCode, String resourceCode, Set<String> requiredFields) {
        CurrentHomeFieldFacts facts = readFacts(actionCode, resourceCode, requiredFields, null);
        Set<Long> roleIds = new TreeSet<>();
        facts.grant().grantingRoles().stream().filter(role -> role.dataScope() == DataScope.ALL)
            .forEach(role -> roleIds.add(role.roleId()));
        if (roleIds.isEmpty()) throw new BusinessException(3001, "无全企业数据范围", HttpStatus.FORBIDDEN);
        return RoleFieldPermissionPolicy.resolve(resourceCode, roleIds, requiredFields, facts.rules());
    }

    /** 只读当前动作的原角色与字段规则；不按对象授权，也不预先合并字段级别。 */
    public CurrentHomeFieldFacts readCurrentHomeFieldFacts(String actionCode, String resourceCode,
            Set<String> requiredFields, org.mybatis.spring.SqlSessionTemplate expected) {
        if (expected == null) throw new IllegalArgumentException("字段事实缺少原会话模板");
        return readFacts(actionCode, resourceCode, requireSensitiveFields(resourceCode, requiredFields), expected);
    }

    public CurrentHomeFieldFacts readCurrentMemberExportPhoneFacts(
            com.fms.tenant.TenantTableRouteService.UserManageScope source, SqlSessionTemplate sessions) {
        source.requireExportFieldSession(sessions);
        var facts = readFacts("user:export", com.fms.user.MemberExportFieldCatalog.RESOURCE,
            Set.of(com.fms.user.MemberExportFieldCatalog.CONTACT_PHONE), sessions);
        source.requireExportFieldSession(sessions);
        return facts;
    }

    /** 凭证写事务内读取原动作的角色及字段事实，不另开事务，也不授业务表权限。 */
    public CurrentHomeFieldFacts readCurrentVoucherFieldFacts(VoucherBusinessScope source, String actionCode,
            String resourceCode, Set<String> requiredFields, SqlSessionTemplate expected) {
        return readVoucherFacts(source, actionCode, resourceCode, requiredFields, expected, null);
    }

    /** 凭证本企业VIEW读事务内读取角色与字段事实，由凭证服务按真实对象筛选。 */
    public CurrentHomeFieldFacts readCurrentVoucherViewFieldFacts(VoucherBusinessScope source,
            String resourceCode, Set<String> requiredFields, SqlSessionTemplate expected) {
        return readVoucherFacts(source, "voucher:view", resourceCode, requiredFields, expected, VoucherBusinessAction.VOUCHER_VIEW);
    }

    public CurrentHomeFieldFacts readCurrentVoucherExportFieldFacts(VoucherBusinessScope source, SqlSessionTemplate expected) {
        String resource = VoucherAuditFieldCatalog.ENTRY;
        return readVoucherFacts(source, "voucher:export", resource,
            VoucherAuditFieldCatalog.configurableSensitiveFields(resource), expected, VoucherBusinessAction.VOUCHER_EXPORT);
    }

    public CurrentHomeFieldFacts readCurrentVoucherPrintFieldFacts(VoucherBusinessScope source, SqlSessionTemplate expected) {
        return readCurrentVoucherPrintFieldFacts(source, VoucherAuditFieldCatalog.ENTRY, expected);
    }

    public CurrentHomeFieldFacts readCurrentVoucherPrintFieldFacts(VoucherBusinessScope source, String resource,
            SqlSessionTemplate expected) {
        if (!VoucherAuditFieldCatalog.VOUCHER.equals(resource) && !VoucherAuditFieldCatalog.ENTRY.equals(resource)) {
            throw new IllegalArgumentException("凭证打印字段资源无效");
        }
        return readVoucherFacts(source, "voucher:print", resource,
            VoucherAuditFieldCatalog.configurableSensitiveFields(resource), expected, VoucherBusinessAction.VOUCHER_PRINT);
    }

    public CurrentHomeFieldFacts readCurrentEntryTemplateFieldFacts(VoucherBusinessScope source, SqlSessionTemplate expected) {
        String resource = VoucherAuditFieldCatalog.TEMPLATE_LINE;
        return readVoucherFacts(source, VoucherAuditFieldCatalog.readAction(resource), resource,
            VoucherAuditFieldCatalog.configurableSensitiveFields(resource), expected, VoucherBusinessAction.ENTRY_TEMPLATE_READ);
    }

    private CurrentHomeFieldFacts readVoucherFacts(VoucherBusinessScope source, String actionCode,
            String resourceCode, Set<String> requiredFields, SqlSessionTemplate expected, VoucherBusinessAction readAction) {
        if (source == null) throw new IllegalArgumentException("凭证字段事实缺少来源范围");
        VoucherFieldBinding binding = null;
        VoucherFieldAttempt attempt = new VoucherFieldAttempt(readAction != null);
        try {
            if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
                throw new IllegalStateException("凭证字段事实缺少原事务");
            }
            TransactionSynchronizationManager.registerSynchronization(attempt);
            if (expected == null) throw new IllegalArgumentException("凭证字段事实缺少原会话模板");
            Set<String> requested = requireSensitiveFields(resourceCode, requiredFields);
            if (readAction != null) source.requireFieldReadSession(expected, readAction);
            else {
                source.requireSourceSession(expected);
                source.checkCurrentAction();
            }
            String actualAction = switch (readAction) {
                case null -> voucherAction(source);
                case VOUCHER_EXPORT -> "voucher:export";
                case VOUCHER_PRINT -> "voucher:print";
                default -> VoucherAuditFieldCatalog.readAction(resourceCode);
            };
            if (!actualAction.equals(actionCode)) throw new IllegalStateException("凭证字段动作与来源不一致");
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            Object principal = authentication == null ? null : authentication.getPrincipal();
            if (authentication == null || !authentication.isAuthenticated()
                || !(principal instanceof JwtUserPrincipal user) || user.isCrossTenant()
                || !source.getTenantCode().equals(user.homeTenantCode())) {
                throw new IllegalStateException("凭证字段主体与来源企业不一致");
            }
            ConnectionHolder connectionHolder = CurrentTenantMemberReader.requireTransaction(contexts.dataSource());
            if (!sameFactory() || expected.getSqlSessionFactory() != sessionFactory
                || expected.getExecutorType() != ExecutorType.SIMPLE
                || expected.getConnection() != connectionHolder.getConnection()) {
                throw new IllegalStateException("凭证字段事实不属于原主会话");
            }
            Object previous = TransactionSynchronizationManager.getResource(sessionFactory);
            if (previous != null && (!(previous instanceof SqlSessionHolder prior)
                || !prior.isSynchronizedWithTransaction() || prior.getExecutorType() != ExecutorType.SIMPLE
                || prior.getSqlSession() == null)) {
                throw new IllegalStateException("凭证字段主会话资源无效");
            }
            SqlSession session = SqlSessionUtils.getSqlSession(sessionFactory, ExecutorType.SIMPLE, null);
            try {
                Object resource = TransactionSynchronizationManager.getResource(sessionFactory);
                if (!(resource instanceof SqlSessionHolder holder) || previous != null && previous != holder
                    || holder.getSqlSession() != session || !holder.isSynchronizedWithTransaction()
                    || holder.getExecutorType() != ExecutorType.SIMPLE || session.getConfiguration() != configuration
                    || session.getConnection() != connectionHolder.getConnection()) {
                    throw new IllegalStateException("凭证字段主会话绑定已变化");
                }
                binding = new VoucherFieldBinding(source, expected, session, holder, connectionHolder,
                    authentication, principal, actualAction, attempt, readAction);
                attempt.binding = binding;
                binding.require();
                var members = new CurrentTenantMemberReader(contexts.dataSource(),
                    session.getMapper(TenantDirectoryMapper.class), session.getMapper(TenantMemberIdentityMapper.class));
                var permissions = new CurrentTenantEffectivePermissionsReader(members,
                    session.getMapper(TenantRolePermissionFactsMapper.class));
                try (var home = members.openVoucherHomeUserReadScope(expected)) {
                    if (!source.getTenantCode().equals(home.getHomeTenantCode())
                        || !source.getTenantId().equals(home.member().getTenantId())
                        || home.connection() != connectionHolder.getConnection()) {
                        throw new IllegalStateException("凭证字段本人成员与来源企业不一致");
                    }
                    binding.require();
                    var current = permissions.readCurrentHomePermissionsForFieldRules(home,
                        session.getMapper(TenantRolePermissionFactsMapper.class));
                    var grant = current.forAction(actualAction)
                        .orElseThrow(() -> new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN));
                    Set<Long> roleIds = new TreeSet<>();
                    for (var role : grant.grantingRoles()) {
                        if (role.roleId() == null || role.roleId() <= 0) {
                            throw new IllegalStateException("凭证字段动作角色身份无效");
                        }
                        roleIds.add(role.roleId());
                    }
                    if (roleIds.isEmpty()) throw new IllegalStateException("凭证字段动作角色缺失");
                    var scope = new FieldRuleReadScope(binding, home, resourceCode, roleIds, requested);
                    try {
                        FieldRuleReadScope.require(scope);
                        var rows = session.getMapper(TenantRoleFieldPermissionFactsMapper.class).selectCurrentRules(scope);
                        FieldRuleReadScope.require(scope);
                        var result = new CurrentHomeFieldFacts(grant, checkedRules(rows, resourceCode, roleIds, requested));
                        if (readAction != null) source.requireFieldReadSession(expected, readAction);
                        else source.checkCurrentAction();
                        binding.require();
                        return result;
                    } finally {
                        scope.active = false;
                    }
                }
            } finally {
                SqlSessionUtils.closeSqlSession(session, sessionFactory);
                if (binding != null) binding.complete();
            }
        } catch (RuntimeException | Error failure) {
            attempt.valid = false;
            if (binding != null) binding.valid = false;
            try { source.failAuditWrite(); } catch (RuntimeException | Error closeFailure) { failure.addSuppressed(closeFailure); }
            throw failure;
        }
    }

    private static Set<String> requireSensitiveFields(String resourceCode, Set<String> requiredFields) {
        if (resourceCode == null || !VoucherAuditFieldCatalog.resources().contains(resourceCode)
            || requiredFields == null || requiredFields.isEmpty()) {
            throw new IllegalArgumentException("字段规则读取范围无效");
        }
        Set<String> requested = new LinkedHashSet<>(requiredFields);
        requested.forEach(RoleFieldPermissionPolicy::requireFieldCode);
        if (!VoucherAuditFieldCatalog.configurableSensitiveFields(resourceCode).containsAll(requested)) {
            throw new IllegalArgumentException("字段未登记为可配置敏感字段");
        }
        return requested;
    }

    private static String voucherAction(VoucherBusinessScope source) {
        return switch (source.getFieldWriteAction()) {
            case VOUCHER_CREATE -> "voucher:create";
            case VOUCHER_SUBMIT -> "voucher:submit";
            case VOUCHER_IMPORT -> "voucher:import";
            case VOUCHER_EDIT -> "voucher:edit";
            case VOUCHER_REVIEW -> "voucher:review";
            case VOUCHER_POST -> "voucher:post";
            case VOUCHER_VOID -> "voucher:void";
            case VOUCHER_RESTORE -> "voucher:restore";
            case VOUCHER_DELETE -> "voucher:delete";
            case ENTRY_TEMPLATE_MANAGE, ENTRY_TEMPLATE_ARCHIVE -> "voucher_template:manage";
            default -> throw new IllegalStateException("凭证字段动作未登记");
        };
    }

    public static final class CurrentHomeFieldFacts {
        private final CurrentTenantEffectivePermissionsReader.ActionGrant grant;
        private final List<RoleFieldPermissionPolicy.FieldRule> rules;
        private CurrentHomeFieldFacts(CurrentTenantEffectivePermissionsReader.ActionGrant grant,
                List<RoleFieldPermissionPolicy.FieldRule> rules) {
            this.grant = Objects.requireNonNull(grant);
            this.rules = List.copyOf(rules);
        }
        public CurrentTenantEffectivePermissionsReader.ActionGrant grant() { return grant; }
        public List<RoleFieldPermissionPolicy.FieldRule> rules() { return rules; }
    }

    private CurrentHomeFieldFacts readFacts(String actionCode, String resourceCode, Set<String> requiredFields,
            org.mybatis.spring.SqlSessionTemplate expected) {
        RoleFieldPermissionPolicy.requireCode(actionCode);
        RoleFieldPermissionPolicy.requireCode(resourceCode);
        if (resourceCode.codePointCount(0, resourceCode.length()) > 256
            || requiredFields == null || requiredFields.isEmpty()) {
            throw new IllegalArgumentException("资源容量或所需字段无效");
        }
        Set<String> requested = new LinkedHashSet<>(requiredFields);
        requested.forEach(RoleFieldPermissionPolicy::requireFieldCode);
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        Object principal = authentication == null ? null : authentication.getPrincipal();
        var transaction = contexts.requireCurrent();
        try {
            SqlSessionHolder previous = beforeBorrow(transaction);
            SqlSession session = borrow(transaction);
            SqlSessionHolder holder = null;
            try {
                holder = requireSession(session, previous, transaction);
                if (expected != null) requireExpectedSession(expected, session, transaction);
                CurrentHomeFieldFacts result = readInSession(session, holder, transaction, authentication, principal,
                    actionCode, resourceCode, requested);
                if (expected != null) requireExpectedSession(expected, session, transaction);
                return result;
            } finally {
                try {
                    if (holder != null) requireSession(session, holder, transaction);
                } finally {
                    try { SqlSessionUtils.closeSqlSession(session, sessionFactory); }
                    catch (RuntimeException | Error failure) { transaction.rejectBinding(); throw failure; }
                }
            }
        } finally {
            transaction.close();
        }
    }

    private CurrentHomeFieldFacts readInSession(SqlSession session, SqlSessionHolder holder,
            PrimaryTransactionContexts.CurrentTransaction transaction, Authentication authentication, Object principal,
            String actionCode, String resourceCode, Set<String> requested) {
        var members = new CurrentTenantMemberReader(contexts.dataSource(), session.getMapper(TenantDirectoryMapper.class),
            session.getMapper(TenantMemberIdentityMapper.class));
        var roles = session.getMapper(TenantRolePermissionFactsMapper.class);
        var permissions = new CurrentTenantEffectivePermissionsReader(members, roles);
        var fields = session.getMapper(TenantRoleFieldPermissionFactsMapper.class);
        var home = members.openHomeUserReadScope(true);
        try {
            requireSession(session, holder, transaction);
            transaction.assertBound(home.connection());
            var currentPermissions = permissions.readCurrentHomePermissionsForFieldRules(home, roles);
            var grant = currentPermissions.forAction(actionCode)
                .orElseThrow(() -> new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN));
            requireSession(session, holder, transaction);
            Set<Long> roleIds = new TreeSet<>();
            for (var role : grant.grantingRoles()) {
                if (role.roleId() == null || role.roleId() <= 0) throw new IllegalStateException("当前动作角色身份无效");
                roleIds.add(role.roleId());
            }
            if (roleIds.isEmpty()) throw new IllegalStateException("当前动作角色缺失");
            var scope = new FieldRuleReadScope(this, session, holder, home, transaction, authentication, principal,
                resourceCode, roleIds, requested);
            try {
                FieldRuleReadScope.require(scope);
                var rows = fields.selectCurrentRules(scope);
                FieldRuleReadScope.require(scope);
                var result = new CurrentHomeFieldFacts(grant, checkedRules(rows, resourceCode, roleIds, requested));
                FieldRuleReadScope.require(scope);
                return result;
            } finally {
                scope.active = false;
            }
        } finally {
            home.close();
        }
    }

    private record RuleIdentity(long roleId, String fieldCode) { }

    private static List<RoleFieldPermissionPolicy.FieldRule> checkedRules(List<TenantRoleFieldPermissionRow> rows,
            String resourceCode, Set<Long> roleIds, Set<String> requested) {
        if (rows == null) throw new IllegalStateException("当前字段规则不可核");
        var rules = new ArrayList<RoleFieldPermissionPolicy.FieldRule>();
        var seen = new java.util.HashSet<RuleIdentity>();
        for (var row : rows) {
            if (row == null || row.roleId() == null || !roleIds.contains(row.roleId())
                || !resourceCode.equals(row.resourceCode()) || !requested.contains(row.fieldCode())
                || row.revision() == null || row.revision() <= 0
                || !seen.add(new RuleIdentity(row.roleId(), row.fieldCode()))) {
                throw new IllegalStateException("当前字段规则不在本次读取范围或修订无效");
            }
            try {
                rules.add(new RoleFieldPermissionPolicy.FieldRule(row.roleId(), row.resourceCode(),
                    row.fieldCode(), FieldAccessLevel.parse(row.accessLevel()), row.revision()));
            } catch (IllegalArgumentException invalid) {
                throw new IllegalStateException("当前字段规则级别或内容无效");
            }
        }
        return rules;
    }

    private void requireExpectedSession(org.mybatis.spring.SqlSessionTemplate expected, SqlSession session,
            PrimaryTransactionContexts.CurrentTransaction transaction) {
        try {
            if (expected.getSqlSessionFactory() != sessionFactory || expected.getExecutorType() != ExecutorType.SIMPLE
                || expected.getConnection() != session.getConnection()) {
                throw new IllegalStateException("字段事实与来源不属于同一原会话");
            }
            transaction.assertBound(expected.getConnection());
        } catch (RuntimeException | Error failure) { transaction.rejectBinding(); throw failure; }
    }

    private boolean sameFactory() {
        return configuration != null && environment != null && sessionFactory.getConfiguration() == configuration
            && configuration.getEnvironment() == environment && contexts.usesDataSource(environment.getDataSource())
            && environment.getTransactionFactory() instanceof SpringManagedTransactionFactory;
    }

    private SqlSessionHolder beforeBorrow(PrimaryTransactionContexts.CurrentTransaction transaction) {
        try {
            if (!sameFactory()) throw new IllegalStateException("字段读取会话工厂配置已变化");
            Object resource = TransactionSynchronizationManager.getResource(sessionFactory);
            if (resource != null && (!(resource instanceof SqlSessionHolder holder)
                || !holder.isSynchronizedWithTransaction() || holder.getExecutorType() != ExecutorType.SIMPLE
                || holder.getSqlSession() == null)) {
                throw new IllegalStateException("主会话资源不是同步的SIMPLE会话");
            }
            transaction.assertCurrent();
            return (SqlSessionHolder) resource;
        } catch (RuntimeException | Error failure) { transaction.rejectBinding(); throw failure; }
    }

    private SqlSession borrow(PrimaryTransactionContexts.CurrentTransaction transaction) {
        try { return SqlSessionUtils.getSqlSession(sessionFactory, ExecutorType.SIMPLE, null); }
        catch (RuntimeException | Error failure) { transaction.rejectBinding(); throw failure; }
    }

    private SqlSessionHolder requireSession(SqlSession session, SqlSessionHolder expected,
            PrimaryTransactionContexts.CurrentTransaction transaction) {
        try {
            Object resource = TransactionSynchronizationManager.getResource(sessionFactory);
            if (!sameFactory() || !(resource instanceof SqlSessionHolder holder)
                || expected != null && resource != expected || holder.getSqlSession() != session
                || !holder.isSynchronizedWithTransaction() || holder.getExecutorType() != ExecutorType.SIMPLE
                || session.getConfiguration() != configuration) {
                throw new IllegalStateException("字段读取原会话绑定已变化");
            }
            transaction.assertCurrent();
            transaction.assertBound(session.getConnection());
            return holder;
        } catch (RuntimeException | Error failure) { transaction.rejectBinding(); throw failure; }
    }

    private final class VoucherFieldAttempt implements TransactionSynchronization {
        private final Thread thread = Thread.currentThread();
        private final boolean view;
        private VoucherFieldBinding binding;
        private boolean valid = true;
        private boolean completed;

        private VoucherFieldAttempt(boolean view) { this.view = view; }
        @Override public void suspend() { valid = false; }
        @Override public void beforeCommit(boolean readOnly) {
            if (readOnly && !view || !valid || !completed || Thread.currentThread() != thread || binding == null) {
                throw new IllegalStateException("凭证字段事实未在原事务完成");
            }
            binding.requireAtCommit();
        }
        @Override public void afterCompletion(int status) { valid = false; }
    }

    /** 字段事实绑定当前业务范围与主会话。已锁定的手工模板可在判断是否需要写入时核字段权限。 */
    private final class VoucherFieldBinding {
        private final CurrentTenantFieldPermissionReader owner = CurrentTenantFieldPermissionReader.this;
        private final VoucherBusinessScope source;
        private final SqlSessionTemplate expected;
        private final SqlSession session;
        private final SqlSessionHolder holder;
        private final ConnectionHolder connectionHolder;
        private final Connection connection;
        private final Authentication authentication;
        private final Object principal;
        private final String action;
        private final VoucherFieldAttempt attempt;
        private final VoucherBusinessAction readAction;
        private final Thread thread = Thread.currentThread();
        private boolean valid = true;

        private VoucherFieldBinding(VoucherBusinessScope source, SqlSessionTemplate expected, SqlSession session,
                SqlSessionHolder holder, ConnectionHolder connectionHolder, Authentication authentication,
                Object principal, String action, VoucherFieldAttempt attempt, VoucherBusinessAction readAction) {
            this.source = source;
            this.expected = expected;
            this.session = session;
            this.holder = holder;
            this.connectionHolder = connectionHolder;
            this.connection = connectionHolder.getConnection();
            this.authentication = authentication;
            this.principal = principal;
            this.action = action;
            this.attempt = attempt;
            this.readAction = readAction;
        }

        private void requireAtCommit() {
            if (!valid || Thread.currentThread() != thread || !sameFactory()
                || CurrentTenantMemberReader.requireTransaction(contexts.dataSource()) != connectionHolder
                || connectionHolder.getConnection() != connection
                || TransactionSynchronizationManager.getResource(sessionFactory) != holder
                || holder.getSqlSession() != session || holder.getExecutorType() != ExecutorType.SIMPLE
                || !holder.isSynchronizedWithTransaction()
                || SecurityContextHolder.getContext().getAuthentication() != authentication
                || !authentication.isAuthenticated()
                || authentication.getPrincipal() != principal) {
                throw new IllegalStateException("凭证字段事实原事务绑定已变化");
            }
        }

        private void require() {
            if (!valid || !attempt.valid || Thread.currentThread() != thread || !sameFactory()
                || SecurityContextHolder.getContext().getAuthentication() != authentication
                || authentication == null || !authentication.isAuthenticated()
                || authentication.getPrincipal() != principal
                || CurrentTenantMemberReader.requireTransaction(contexts.dataSource()) != connectionHolder
                || connectionHolder.getConnection() != connection
                || TransactionSynchronizationManager.getResource(sessionFactory) != holder
                || holder.getSqlSession() != session || !holder.isSynchronizedWithTransaction()
                || holder.getExecutorType() != ExecutorType.SIMPLE || session.getConfiguration() != configuration
                || session.getConnection() != connection || expected.getSqlSessionFactory() != sessionFactory
                || expected.getExecutorType() != ExecutorType.SIMPLE || expected.getConnection() != connection
                || TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(item -> item == attempt)) {
                valid = false;
                throw new IllegalStateException("凭证字段事实原事务或认证绑定已变化");
            }
            if (readAction != null) source.requireFieldReadSession(expected, readAction);
            else {
                source.requireSourceSession(expected);
                if (!action.equals(voucherAction(source))) {
                    valid = false;
                    throw new IllegalStateException("凭证字段动作绑定已变化");
                }
            }
        }

        private void complete() {
            require();
            attempt.completed = true;
        }
    }

    public static final class FieldRuleReadScope {
        private final CurrentTenantFieldPermissionReader owner;
        private final SqlSession session;
        private final SqlSessionHolder holder;
        private final CurrentTenantMemberReader.HomeUserReadScope home;
        private final PrimaryTransactionContexts.CurrentTransaction transaction;
        private final VoucherFieldBinding voucher;
        private final Authentication authentication;
        private final Object principal;
        private final String tableName;
        private final String resourceCode;
        private final List<Long> roleIds;
        private final List<String> fieldCodes;
        private volatile boolean active = true;

        private FieldRuleReadScope(CurrentTenantFieldPermissionReader owner, SqlSession session, SqlSessionHolder holder,
                CurrentTenantMemberReader.HomeUserReadScope home,
                PrimaryTransactionContexts.CurrentTransaction transaction, Authentication authentication,
                Object principal, String resourceCode, Set<Long> roleIds, Set<String> fieldCodes) {
            this(owner, session, holder, home, transaction, null, authentication, principal, resourceCode, roleIds, fieldCodes);
        }

        private FieldRuleReadScope(VoucherFieldBinding voucher, CurrentTenantMemberReader.HomeUserReadScope home,
                String resourceCode, Set<Long> roleIds, Set<String> fieldCodes) {
            this(voucher.owner, voucher.session, voucher.holder, home, null, voucher,
                voucher.authentication, voucher.principal, resourceCode, roleIds, fieldCodes);
        }

        private FieldRuleReadScope(CurrentTenantFieldPermissionReader owner, SqlSession session, SqlSessionHolder holder,
                CurrentTenantMemberReader.HomeUserReadScope home,
                PrimaryTransactionContexts.CurrentTransaction transaction, VoucherFieldBinding voucher,
                Authentication authentication, Object principal, String resourceCode, Set<Long> roleIds,
                Set<String> fieldCodes) {
            this.owner = owner;
            this.session = session;
            this.holder = holder;
            this.home = home;
            this.transaction = transaction;
            this.voucher = voucher;
            this.authentication = authentication;
            this.principal = principal;
            this.tableName = home.getRoleTable() + "_field_permission";
            if (tableName.length() > 64 || !tableName.matches("[a-z0-9_]+")) {
                throw new IllegalStateException("字段规则表名超出可信范围");
            }
            this.resourceCode = resourceCode;
            this.roleIds = List.copyOf(roleIds);
            this.fieldCodes = List.copyOf(new TreeSet<>(fieldCodes));
        }

        public String getTableName() { require(this); return tableName; }
        public List<Long> getRoleIds() { require(this); return roleIds; }
        public String getResourceCode() { require(this); return resourceCode; }
        public List<String> getFieldCodes() { require(this); return fieldCodes; }
        public byte[] getResourceBytes() { require(this); return resourceCode.getBytes(StandardCharsets.UTF_8); }
        public List<byte[]> getFieldBytes() {
            require(this);
            return fieldCodes.stream().map(code -> code.getBytes(StandardCharsets.UTF_8)).toList();
        }
        public static FieldRuleReadScope require(FieldRuleReadScope scope) {
            if (scope == null) throw new IllegalStateException("字段读取范围缺失");
            try {
                if (!scope.active || SecurityContextHolder.getContext().getAuthentication() != scope.authentication
                    || scope.authentication == null || !scope.authentication.isAuthenticated()
                    || scope.authentication.getPrincipal() != scope.principal) {
                    throw new IllegalStateException("字段读取认证或范围已失效");
                }
                if (scope.voucher == null) {
                    scope.owner.requireSession(scope.session, scope.holder, scope.transaction);
                    CurrentTenantMemberReader.HomeUserReadScope.require(scope.home);
                    scope.transaction.assertBound(scope.home.connection());
                } else {
                    scope.voucher.require();
                    CurrentTenantMemberReader.HomeUserReadScope.require(scope.home);
                    if (scope.home.connection() != scope.voucher.connection) {
                        throw new IllegalStateException("凭证字段成员与原连接不一致");
                    }
                }
                return scope;
            } catch (RuntimeException | Error failure) {
                scope.active = false;
                if (scope.voucher != null) scope.voucher.valid = false;
                throw failure;
            }
        }
    }
}
