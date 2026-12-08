package com.fms.auth;

import com.fms.tenant.TenantDirectoryMapper;
import com.fms.tenant.TenantCodeValidator;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.security.JwtUserPrincipal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Locale;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 当前认证主体的本人home事实读取；调用方仍负责生命周期锁、角色及具体动作授权。 */
@Service
public final class CurrentTenantMemberReader {
    private final DataSource source;
    private final TenantDirectoryMapper directory;
    private final TenantMemberIdentityMapper members;

    public CurrentTenantMemberReader(DataSource source, TenantDirectoryMapper directory, TenantMemberIdentityMapper members) {
        this.source = source;
        this.directory = directory;
        this.members = members;
    }

    public TenantMemberIdentityRow requireCurrentHomeMember() {
        ReadScope scope = openMemberScope();
        try {
            return readCurrentMember(scope);
        } finally {
            scope.active = false;
        }
    }

    private ReadScope openMemberScope() {
        JwtUserPrincipal principal = requirePrincipal();
        ConnectionHolder holder = requireTransaction(source);
        ReadScope scope = new ReadScope(source, holder, holder.getConnection(), principal, null, null);
        try {
            TransactionSynchronizationManager.registerSynchronization(scope.marker);
            scope.requireContext();
            return scope;
        } catch (RuntimeException | Error failure) {
            scope.active = false;
            throw failure;
        }
    }

    HomeUserReadScope openVerifiedLoginScope(AuthService.VerifiedHomeLogin proof) {
        return openVerifiedLoginScope(proof, null);
    }

    HomeUserReadScope openVerifiedLoginScope(AuthService.VerifiedHomeLogin proof,
        org.mybatis.spring.SqlSessionTemplate sessions) {
        AuthService.VerifiedHomeLogin.requireForConsumption(proof, source);
        ConnectionHolder holder = requireTransaction(source);
        if (sessions != null) {
            var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
            if (sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE || environment == null
                || environment.getDataSource() != source
                || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)
                || sessions.getConnection() != holder.getConnection()) {
                throw new TenantLifecycleFenceException("登录成员读取不属于原主事务");
            }
        }
        ReadScope scope = new ReadScope(source, holder, holder.getConnection(), null, proof, null);
        try {
            TransactionSynchronizationManager.registerSynchronization(scope.marker);
            TenantMemberIdentityRow member = sessions == null ? readCurrentMember(scope)
                : readCurrentMember(scope, sessions.getMapper(TenantDirectoryMapper.class),
                    sessions.getMapper(TenantMemberIdentityMapper.class));
            if (!proof.getTenantId().equals(scope.getTenantId()) || !proof.getUserId().equals(member.getUserId())) {
                throw new TenantLifecycleFenceException("登录候选与当前目录或成员事实不一致");
            }
            return new HomeUserReadScope(scope, member);
        } catch (RuntimeException | Error failure) {
            scope.active = false;
            proof.close();
            throw failure;
        }
    }

    HomeUserReadScope openVerifiedRefreshScope(AuthService.VerifiedRefresh proof) {
        return openVerifiedRefreshScope(proof, null);
    }

    HomeUserReadScope openVerifiedRefreshScope(AuthService.VerifiedRefresh proof,
        org.mybatis.spring.SqlSessionTemplate sessions) {
        AuthService.VerifiedRefresh.requireForConsumption(proof, source);
        ConnectionHolder holder = requireTransaction(source);
        if (sessions != null) {
            var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
            if (sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE || environment == null
                || environment.getDataSource() != source
                || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)
                || sessions.getConnection() != holder.getConnection()) {
                throw new TenantLifecycleFenceException("会话成员读取不属于原主事务");
            }
        }
        ReadScope scope = new ReadScope(source, holder, holder.getConnection(), null, null, proof);
        try {
            TransactionSynchronizationManager.registerSynchronization(scope.marker);
            TenantMemberIdentityRow member = sessions == null ? readCurrentMember(scope)
                : readCurrentMember(scope, sessions.getMapper(TenantDirectoryMapper.class),
                    sessions.getMapper(TenantMemberIdentityMapper.class));
            if (!proof.getUserId().equals(member.getUserId())) {
                throw new TenantLifecycleFenceException("刷新主体与当前公共成员事实不一致");
            }
            return new HomeUserReadScope(scope, member);
        } catch (RuntimeException | Error failure) {
            scope.active = false;
            proof.close();
            throw failure;
        }
    }

    HomeUserReadScope openVerifiedWecomScope(WecomBoundMemberReader.BoundMember proof) {
        proof.consume(source);
        ConnectionHolder holder=requireTransaction(source);
        ReadScope scope=new ReadScope(source,holder,holder.getConnection(),null,null,null,proof);
        try {
            TransactionSynchronizationManager.registerSynchronization(scope.marker);
            return new HomeUserReadScope(scope,readCurrentMember(scope));
        } catch(RuntimeException | Error failure) {scope.active=false; proof.close(); throw failure;}
    }

    private TenantMemberIdentityRow readCurrentMember(ReadScope scope) {
        return readCurrentMember(scope, directory, members);
    }

    private TenantMemberIdentityRow readCurrentMember(ReadScope scope, TenantDirectoryMapper fixedDirectory,
        TenantMemberIdentityMapper fixedMembers) {
        return readCurrentMember(scope, fixedDirectory, fixedMembers, false);
    }

    private TenantMemberIdentityRow readCurrentMember(ReadScope scope, TenantDirectoryMapper fixedDirectory,
        TenantMemberIdentityMapper fixedMembers, boolean lockForFieldRules) {
        scope.requireContext();
        String homeTenantCode = scope.homeTenantCode();
        var home = fixedDirectory.findDirectory(homeTenantCode);
        scope.requireContext();
        if (home == null) throw new TenantLifecycleFenceException("本人归属企业公共目录缺失");
        home.requireConsistent();
        if (!homeTenantCode.equals(home.getTenantCode()) || !"enabled".equals(home.getStatus())) {
            throw new TenantLifecycleFenceException("本人归属企业目录编码不符或已停用");
        }
        scope.bindTenant(home.getId());
        var rows = scope.verifiedWecom==null ? (lockForFieldRules
            ? fixedMembers.selectCurrentForFieldRules(ReadScope.require(scope))
            : fixedMembers.selectCurrent(ReadScope.require(scope)))
            : java.util.List.of(scope.verifiedWecom.member());
        scope.requireBound();
        if (rows == null || rows.size() != 1 || rows.get(0) == null) {
            throw new TenantLifecycleFenceException("本人公共成员事实缺失或不唯一");
        }
        TenantMemberIdentityRow row = rows.get(0);
        if (!scope.getTenantId().equals(row.getTenantId()) || !scope.getUserId().equals(row.getUserId())
            || !scope.username().equals(row.getUsername())
            || (!Integer.valueOf(0).equals(row.getEnabled()) && !Integer.valueOf(1).equals(row.getEnabled()))
            || (!Integer.valueOf(0).equals(row.getDeleted()) && !Integer.valueOf(1).equals(row.getDeleted()))) {
            throw new TenantLifecycleFenceException("本人公共成员身份不一致或状态无效");
        }
        if (Integer.valueOf(0).equals(row.getEnabled()) || Integer.valueOf(1).equals(row.getDeleted())) {
            scope.requireBound();
            throw new MembershipRevokedException();
        }
        scope.requireBound();
        return row;
    }

    // 仅复用既有主体检查取得定位值；不签资格、表路由或业务权限。
    static JwtUserPrincipal currentHomePrincipalForLocation() { return requirePrincipal(); }

    private static JwtUserPrincipal requirePrincipal() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
            || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal)
            || principal.userId() <= 0 || principal.username() == null || principal.username().isBlank()) {
            throw new TenantLifecycleFenceException("本人公共成员读取要求有效的已认证主体");
        }
        try {
            TenantCodeValidator.requireValid(principal.homeTenantCode());
            TenantCodeValidator.requireValid(principal.tenantCode());
        } catch (IllegalArgumentException invalid) {
            throw new TenantLifecycleFenceException("本人公共成员读取的企业编码无效", invalid);
        }
        if ("system".equalsIgnoreCase(principal.homeTenantCode()) || "system".equalsIgnoreCase(principal.tenantCode())
            || (!principal.isCrossTenant() && !principal.homeTenantCode().equals(principal.tenantCode()))) {
            throw new TenantLifecycleFenceException("本人公共成员读取不适用于平台或不一致的普通企业范围");
        }
        return principal;
    }

    static ConnectionHolder requireTransaction(DataSource source) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()
            || !(TransactionSynchronizationManager.getResource(source) instanceof ConnectionHolder holder)) {
            throw new TenantLifecycleFenceException("本人公共成员读取必须绑定当前主事务");
        }
        boolean autoCommit;
        int isolation;
        try {
            Connection connection = holder.getConnection();
            autoCommit = connection.getAutoCommit();
            isolation = connection.getTransactionIsolation();
        } catch (SQLException | IllegalStateException failure) {
            throw new TenantLifecycleFenceException("本人公共成员读取无法核实主连接状态", failure);
        }
        if (autoCommit || isolation != Connection.TRANSACTION_READ_COMMITTED) {
            throw new TenantLifecycleFenceException("本人公共成员读取要求非自动提交的主连接READ_COMMITTED事务");
        }
        return holder;
    }

    /** 仅供固定Mapper访问本次两项稳定ID；不能被缓存为后续动作的授权。 */
    public static final class ReadScope {
        private final DataSource source;
        private final ConnectionHolder holder;
        private final Connection connection;
        private final Thread owner = Thread.currentThread();
        private final JwtUserPrincipal principal;
        private final org.springframework.security.core.Authentication authentication;
        private final AuthService.VerifiedHomeLogin verifiedLogin;
        private final AuthService.VerifiedRefresh verifiedRefresh;
        private final WecomBoundMemberReader.BoundMember verifiedWecom;
        private Long tenantId;
        private volatile boolean active = true;
        private final TransactionSynchronization marker = new TransactionSynchronization() {
            @Override public void suspend() { active = false; }
            @Override public void beforeCompletion() { active = false; }
            @Override public void afterCompletion(int status) { active = false; }
        };

        private ReadScope(DataSource source, ConnectionHolder holder, Connection connection, JwtUserPrincipal principal,
            AuthService.VerifiedHomeLogin verifiedLogin, AuthService.VerifiedRefresh verifiedRefresh) {
            this(source,holder,connection,principal,verifiedLogin,verifiedRefresh,null);
        }
        private ReadScope(DataSource source,ConnectionHolder holder,Connection connection,JwtUserPrincipal principal,
                AuthService.VerifiedHomeLogin verifiedLogin,AuthService.VerifiedRefresh verifiedRefresh,
                WecomBoundMemberReader.BoundMember verifiedWecom) {
            if ((principal != null ? 1 : 0) + (verifiedLogin != null ? 1 : 0) + (verifiedRefresh != null ? 1 : 0)
                + (verifiedWecom!=null ? 1 : 0) != 1) {
                throw new TenantLifecycleFenceException("本人公共成员读取身份必须且只能有一种证明");
            }
            this.source = source;
            this.holder = holder;
            this.connection = connection;
            this.principal = principal;
            this.authentication = principal == null ? null : SecurityContextHolder.getContext().getAuthentication();
            this.verifiedLogin = verifiedLogin;
            this.verifiedRefresh = verifiedRefresh;
            this.verifiedWecom=verifiedWecom;
        }

        public Long getTenantId() { requireBound(); return tenantId; }
        public Long getUserId() { requireBound(); return principal != null ? principal.userId()
            : verifiedLogin != null ? verifiedLogin.getUserId() : verifiedRefresh!=null ? verifiedRefresh.getUserId() : verifiedWecom.member().getUserId(); }
        private String homeTenantCode() { requireContext(); return principal != null ? principal.homeTenantCode()
            : verifiedLogin != null ? verifiedLogin.getTenantCode() : verifiedRefresh!=null ? verifiedRefresh.getTenantCode() : verifiedWecom.tenantCode(); }
        private String username() { requireBound(); return principal != null ? (principal.wecomSession()!=null
            && "wecom-session".equals(principal.authenticationSource()) ? principal.wecomSession().memberUsername() : principal.username())
            : verifiedLogin != null ? verifiedLogin.getUsername() : verifiedRefresh!=null ? verifiedRefresh.getUsername() : verifiedWecom.member().getUsername(); }
        public static ReadScope require(ReadScope scope) {
            if (scope == null) throw new TenantLifecycleFenceException("本人公共成员读取范围缺失");
            scope.requireBound();
            return scope;
        }

        private void bindTenant(Long checkedTenantId) {
            requireContext();
            if (tenantId != null || checkedTenantId == null || checkedTenantId <= 0) {
                active = false;
                throw new TenantLifecycleFenceException("本人公共成员稳定企业ID不能缺失或重复绑定");
            }
            tenantId = checkedTenantId;
        }

        private void requireBound() {
            requireContext();
            if (tenantId == null) {
                active = false;
                throw new TenantLifecycleFenceException("本人公共成员读取范围尚未绑定企业ID");
            }
        }

        private void requireContext() {
            if (Thread.currentThread() != owner) {
                active = false;
                throw new TenantLifecycleFenceException("本人公共成员读取范围不属于当前线程");
            }
            try {
                ConnectionHolder current = requireTransaction(source);
                boolean identityUnchanged;
                if (principal != null) {
                    var currentAuthentication = SecurityContextHolder.getContext().getAuthentication();
                    identityUnchanged = authentication != null && currentAuthentication == authentication
                        && authentication.isAuthenticated() && authentication.getPrincipal() == principal;
                } else if (verifiedLogin != null) {
                    identityUnchanged = verifiedLogin != null && verifiedLogin.isBoundTo(source, holder, connection, owner);
                } else if(verifiedRefresh!=null) {
                    identityUnchanged = verifiedRefresh.isBoundTo(source, holder, connection, owner);
                } else {
                    verifiedWecom.requireCurrent(source,connection); identityUnchanged=true;
                }
                if (!active || current != holder || current.getConnection() != connection || !identityUnchanged
                    || TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(item -> item == marker)) {
                    throw new TenantLifecycleFenceException("本人公共成员读取范围已失效或原事务与身份已改变");
                }
            } catch (RuntimeException failure) {
                active = false;
                throw failure;
            }
        }
    }

    HomeUserReadScope openHomeUserReadScope() {
        return openHomeUserReadScope(false);
    }

    HomeUserReadScope openHomeUserReadScope(boolean lockForFieldRules) {
        ReadScope scope = openMemberScope();
        try {
            TenantMemberIdentityRow member = readCurrentMember(scope, directory, members, lockForFieldRules);
            return new HomeUserReadScope(scope, member);
        } catch (RuntimeException | Error failure) {
            scope.active = false;
            throw failure;
        }
    }

    HomeUserReadScope openPrintHomeUserReadScope(org.mybatis.spring.SqlSessionTemplate sessions) {
        return openBoundHomeUserReadScope(sessions);
    }

    private HomeUserReadScope openBoundHomeUserReadScope(org.mybatis.spring.SqlSessionTemplate sessions) {
        return openBoundHomeUserReadScope(sessions, false);
    }

    private HomeUserReadScope openBoundHomeUserReadScope(org.mybatis.spring.SqlSessionTemplate sessions,
            boolean lockForFieldRules) {
        if (sessions == null || sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE) {
            throw new TenantLifecycleFenceException("本人主体读取缺少原主会话");
        }
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        ConnectionHolder holder = requireTransaction(source);
        if (environment == null || environment.getDataSource() != source
            || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)
            || sessions.getConnection() != holder.getConnection()) {
            throw new TenantLifecycleFenceException("本人主体读取不属于原主事务");
        }
        ReadScope scope = openMemberScope();
        try {
            TenantMemberIdentityRow member = readCurrentMember(scope, sessions.getMapper(TenantDirectoryMapper.class),
                sessions.getMapper(TenantMemberIdentityMapper.class), lockForFieldRules);
            return new HomeUserReadScope(scope, member);
        } catch (RuntimeException | Error failure) {
            scope.active = false;
            throw failure;
        }
    }

    HomeUserReadScope openSessionHomeUserReadScope(org.mybatis.spring.SqlSessionTemplate sessions) {
        return openBoundHomeUserReadScope(sessions);
    }

    HomeUserReadScope openVoucherHomeUserReadScope(org.mybatis.spring.SqlSessionTemplate sessions) {
        return openBoundHomeUserReadScope(sessions, true);
    }

    public TenantMemberIdentityRow requireCurrentPrintHomeMember(org.mybatis.spring.SqlSessionTemplate sessions) {
        try (HomeUserReadScope scope = openPrintHomeUserReadScope(sessions)) {
            return scope.member();
        }
    }

    /** 仅延续本人资料及关联角色事实查询的原绑定，不授动作权限或业务表操作能力。 */
    public static final class HomeUserReadScope implements AutoCloseable {
        private final ReadScope binding;
        private final TenantMemberIdentityRow member;
        private final String userTable;
        private final String roleTable;

        private HomeUserReadScope(ReadScope binding, TenantMemberIdentityRow member) {
            ReadScope.require(binding);
            this.binding = binding;
            this.member = member;
            // 原home编码已与公共目录精确相等，不从请求或业务来源企业取表名。
            this.userTable = binding.homeTenantCode().toLowerCase(Locale.ROOT) + "_user";
            this.roleTable = binding.homeTenantCode().toLowerCase(Locale.ROOT) + "_role";
        }

        public String getUserTable() { require(this); return userTable; }
        public String getRoleTable() { require(this); return roleTable; }
        Connection connection() { require(this); return binding.connection; }
        public Long getUserId() { require(this); return binding.getUserId(); }
        String getHomeTenantCode() { require(this); return binding.homeTenantCode(); }
        public static HomeUserReadScope require(HomeUserReadScope scope) {
            if (scope == null) throw new TenantLifecycleFenceException("本人企业用户读取范围缺失");
            ReadScope.require(scope.binding);
            return scope;
        }
        TenantMemberIdentityRow member() { require(this); return member; }
        void requireWecomIdentity(com.fms.wecom.WecomLoginAttempts.VerifiedWecomIdentity identity) {
            require(this);
            if(binding.verifiedWecom==null)throw new TenantLifecycleFenceException("本人读取范围不是本次企微来源");
            binding.verifiedWecom.requireIdentity(identity);
        }
        @Override public void close() {
            binding.active = false;
            if (binding.verifiedLogin != null) binding.verifiedLogin.close();
            if (binding.verifiedRefresh != null) binding.verifiedRefresh.close();
            if (binding.verifiedWecom != null) binding.verifiedWecom.close();
        }
        @com.fasterxml.jackson.annotation.JsonValue @Override public String toString() {return "本人资料读取范围[内部绑定]";}
    }

    /** 仅供事实完整匹配后已停用或软删的成员撤销分类。 */
    public static final class MembershipRevokedException extends TenantLifecycleFenceException {
        private MembershipRevokedException() { super("当前企业成员已撤销"); }
    }
}
