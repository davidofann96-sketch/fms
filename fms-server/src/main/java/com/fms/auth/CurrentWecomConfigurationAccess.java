package com.fms.auth;

import com.fasterxml.jackson.annotation.JsonValue;
import com.fms.common.exception.BusinessException;
import com.fms.security.JwtUserPrincipal;
import com.fms.tenant.TenantCodeValidator;
import com.fms.tenant.TenantDirectoryMapper;
import com.fms.tenant.TenantDirectoryRow;
import com.fms.tenant.TenantLifecycleFenceRepository;
import com.fms.tenant.TenantTransactionWriteLock;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.ExecutorType;
import org.apache.ibatis.session.SqlSession;
import org.mybatis.spring.SqlSessionHolder;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.fms.auth.TrustedTenantAccess.AccessMode;
import com.fms.auth.TrustedTenantAccess.TenantGrant;

/** 配置专用授权生产者；不注册通用授权Bean，不修改旧查询范围或从JWT权限快照补权。 */
public final class CurrentWecomConfigurationAccess {
    private static final String ACTION="wecom:config";
    private final PrimaryTransactionContexts contexts;
    private final SqlSessionTemplate sessions;
    private final TenantTransactionWriteLock locks;
    private final Configuration configuration;
    private final Environment environment;

    public CurrentWecomConfigurationAccess(PrimaryTransactionContexts contexts,SqlSessionTemplate sessions,TenantTransactionWriteLock locks) {
        this.contexts=Objects.requireNonNull(contexts);this.sessions=Objects.requireNonNull(sessions);this.locks=Objects.requireNonNull(locks);
        configuration=sessions.getSqlSessionFactory().getConfiguration();environment=configuration.getEnvironment();
    }

    /** 返回本次调用的固定目标/模式候选；每个原事务内仍须重新取得真实当前授权。 */
    public TrustedTenantAccess currentHome(AccessMode mode) {
        JwtUserPrincipal principal=principal();
        requirePermission(!principal.isCrossTenant() && !"system".equalsIgnoreCase(principal.homeTenantCode())
            && principal.tenantCode().equals(principal.homeTenantCode()));
        return new Request(this,principal.homeTenantCode(),mode,false);
    }
    public TrustedTenantAccess platformTarget(String tenantCode,AccessMode mode) {
        JwtUserPrincipal principal=principal();requirePlatform(principal);
        TenantCodeValidator.requireValid(tenantCode);require(!"system".equalsIgnoreCase(tenantCode));
        return new Request(this,tenantCode,mode,true);
    }

    /** 消费者必须核对实际签发类型/模式及原事务，不能从通用Grant的字符串重建写能力。 */
    public static ConfigGrant requireGrant(TenantGrant supplied,AccessMode expected,PrimaryTransactionContexts.CurrentTransaction transaction) {
        require(supplied instanceof ConfigGrant && expected!=null && transaction!=null);
        ConfigGrant grant=(ConfigGrant)supplied;
        require(grant.request.mode==expected);grant.revalidate();transaction.assertBound(grant.frame.connection);
        return grant;
    }

    public static ConfigGrant requireGrant(TenantGrant supplied,AccessMode expected,
            PrimaryTransactionContexts.CurrentTransaction transaction,SqlSessionTemplate sessions) {
        ConfigGrant grant=requireGrant(supplied,expected,transaction);
        require(sessions!=null && sessions.getSqlSessionFactory()==grant.request.owner.sessions.getSqlSessionFactory()
            && sessions.getExecutorType()==ExecutorType.SIMPLE);
        return grant;
    }

    /** 审计锚后的原写授权绑定检查；来源权限须在取得审计锚前完成重核。 */
    public static ConfigGrant requireBoundGrant(TenantGrant supplied,AccessMode expected,
            PrimaryTransactionContexts.CurrentTransaction transaction) {
        require(supplied instanceof ConfigGrant && expected==AccessMode.WRITE && transaction!=null);
        ConfigGrant grant=(ConfigGrant)supplied;
        require(grant.request.mode==expected);grant.requireReady();transaction.assertBound(grant.frame.connection);
        return grant;
    }

    public static ConfigGrant requireBoundGrant(TenantGrant supplied,AccessMode expected,
            PrimaryTransactionContexts.CurrentTransaction transaction,SqlSessionTemplate sessions) {
        ConfigGrant grant=requireBoundGrant(supplied,expected,transaction);
        require(sessions!=null && sessions.getSqlSessionFactory()==grant.request.owner.sessions.getSqlSessionFactory()
            && sessions.getExecutorType()==ExecutorType.SIMPLE);
        return grant;
    }

    private static JwtUserPrincipal principal() {
        Authentication authentication=SecurityContextHolder.getContext().getAuthentication();
        require(authentication!=null && authentication.isAuthenticated() && authentication.getPrincipal() instanceof JwtUserPrincipal);
        JwtUserPrincipal principal=(JwtUserPrincipal)authentication.getPrincipal();
        require(principal.userId()>0 && principal.username()!=null && !principal.username().isBlank()
            && StandardCharsets.UTF_8.newEncoder().canEncode(principal.username()));
        TenantCodeValidator.requireValid(principal.tenantCode());TenantCodeValidator.requireValid(principal.homeTenantCode());
        return principal;
    }
    private static void requirePlatform(JwtUserPrincipal principal) {
        require(!principal.isCrossTenant() && "system".equals(principal.tenantCode()) && "system".equals(principal.homeTenantCode()));
    }

    private static final class Request implements TrustedTenantAccess {
        final CurrentWecomConfigurationAccess owner;
        final String code;
        final AccessMode mode;
        final boolean platform;
        final SecurityContext security=SecurityContextHolder.getContext();
        final Authentication authentication=security.getAuthentication();
        final JwtUserPrincipal principal=CurrentWecomConfigurationAccess.principal();
        final Thread thread=Thread.currentThread();
        boolean invalid;
        Request(CurrentWecomConfigurationAccess owner,String code,AccessMode mode,boolean platform) {
            this.owner=owner;this.code=code;this.mode=Objects.requireNonNull(mode);this.platform=platform;
        }
        void requireIdentity() {
            try {
                require(!invalid && Thread.currentThread()==thread && SecurityContextHolder.getContext()==security
                    && security.getAuthentication()==authentication && authentication.getPrincipal()==principal
                    && CurrentWecomConfigurationAccess.principal()==principal);
                if(platform)requirePlatform(principal);
                else require(!principal.isCrossTenant() && code.equals(principal.tenantCode()) && code.equals(principal.homeTenantCode()));
            }catch(RuntimeException failure){invalid=true;throw failure;}
        }
        @Override public TenantGrant requireCurrent(String action,AccessMode requestedMode) {
            requireIdentity();require(ACTION.equals(action) && requestedMode==mode);
            Frame frame=new Frame(this);ConfigGrant grant=null;
            try {
                grant=new ConfigGrant(this,frame);
                grant.open();grant.ready=true;grant.revalidate();return grant;
            }catch(RuntimeException | Error failure){if(grant!=null)grant.close();else frame.close();throw failure;}
        }
    }

    private static final class Frame implements TransactionSynchronization,AutoCloseable {
        final Request request;
        final PrimaryTransactionContexts.CurrentTransaction phase;
        final ConnectionHolder connectionHolder;
        final SqlSessionHolder sessionHolder;
        final SqlSession session;
        final Connection connection;
        boolean active=true;
        Frame(Request request) {
            this.request=request;
            var owner=request.owner;
            require(owner.sessions.getSqlSessionFactory().getConfiguration()==owner.configuration
                && owner.configuration.getEnvironment()==owner.environment && owner.environment!=null
                && owner.contexts.usesDataSource(owner.environment.getDataSource())
                && owner.environment.getTransactionFactory() instanceof SpringManagedTransactionFactory
                && owner.sessions.getExecutorType()==ExecutorType.SIMPLE);
            phase=owner.contexts.requireCurrent();
            require(TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(item -> item instanceof Frame));
            Object resource=TransactionSynchronizationManager.getResource(owner.contexts.dataSource());
            require(resource instanceof ConnectionHolder);connectionHolder=(ConnectionHolder)resource;connection=connectionHolder.getConnection();
            phase.assertBound(connection);
            // 这里只借原受管会话建立同步资源；不执行SQL或另开连接/事务。
            phase.assertBound(owner.sessions.getConnection());
            Object bound=TransactionSynchronizationManager.getResource(owner.sessions.getSqlSessionFactory());
            require(bound instanceof SqlSessionHolder);sessionHolder=(SqlSessionHolder)bound;session=sessionHolder.getSqlSession();
            requireCurrent();TransactionSynchronizationManager.registerSynchronization(this);
        }
        void requireCurrent() {
            try {
                var owner=request.owner;request.requireIdentity();
                require(active && owner.sessions.getSqlSessionFactory().getConfiguration()==owner.configuration
                    && owner.configuration.getEnvironment()==owner.environment
                    && TransactionSynchronizationManager.getResource(owner.contexts.dataSource())==connectionHolder
                    && TransactionSynchronizationManager.getResource(owner.sessions.getSqlSessionFactory())==sessionHolder
                    && sessionHolder.isSynchronizedWithTransaction() && sessionHolder.getExecutorType()==ExecutorType.SIMPLE
                    && sessionHolder.getSqlSession()==session && session.getConfiguration()==owner.configuration);
                phase.assertBound(connection);phase.assertBound(session.getConnection());
            }catch(RuntimeException failure){close();throw failure;}
        }
        @Override public void suspend(){close();}
        @Override public void beforeCompletion(){close();}
        @Override public void afterCompletion(int status){close();}
        @Override public void close(){active=false;phase.close();}
    }

    public static final class Location {
        private final Frame frame;
        private Location(Frame frame){this.frame=frame;}
        public static Location require(Location location){requireLocation(location);return location;}
        private static void requireLocation(Location location){CurrentWecomConfigurationAccess.require(location!=null);location.frame.requireCurrent();}
        public String getCodeKey(){requireLocation(this);return frame.request.code.toUpperCase(Locale.ROOT);}
        public String getFenceKey(){requireLocation(this);return TenantLifecycleFenceRepository.keyFor(frame.request.code);}
        public boolean isWrite(){requireLocation(this);return frame.request.mode==AccessMode.WRITE;}
        @JsonValue @Override public String toString(){return "Location[配置目标锁定候选]";}
    }

    public static final class ConfigGrant implements TenantGrant {
        private final Request request;
        private final Frame frame;
        private final Location location;
        private Long tenantId;
        private String tenantCode,status;
        private CurrentTenantMemberReader.HomeUserReadScope home;
        private CurrentTenantEffectivePermissionsReader permissions;
        private PlatformIdentityAuthorizationReader platform;
        private List<RoleKey> candidates=List.of();
        private boolean ready;
        private ConfigGrant(Request request,Frame frame){this.request=request;this.frame=frame;location=new Location(frame);}

        private void open() {
            frame.requireCurrent();var owner=request.owner;
            if(request.mode==AccessMode.WRITE)owner.locks.requireExclusiveLifecycleAvailable(request.code);
            var mapper=frame.session.getMapper(WecomConfigurationAuthorizationMapper.class);
            require(one(mapper.lockCode(location)).equals(location.getCodeKey()));
            var lifecycle=one(mapper.lockLifecycle(location));frame.requireCurrent();
            require(lifecycle.key()!=null && lifecycle.key().equals(location.getFenceKey()) && lifecycle.fenceId()!=null && lifecycle.fenceId()>0
                && lifecycle.fenceId().equals(lifecycle.registryId()) && request.code.equals(lifecycle.fenceCode())
                && request.code.equals(lifecycle.registryCode()) && lifecycle.retiredAt()==null && Long.valueOf(1).equals(lifecycle.activeIdentityCount())
                && ("enabled".equals(lifecycle.status()) || "disabled".equals(lifecycle.status())));
            tenantId=lifecycle.fenceId();tenantCode=lifecycle.fenceCode();status=lifecycle.status();
            if(request.mode==AccessMode.WRITE && !"enabled".equals(status))throw new BusinessException(2006,"企业已禁用",HttpStatus.FORBIDDEN);
            directory();
            if(request.mode==AccessMode.WRITE)owner.locks.lockExclusiveLifecycle(tenantCode);else owner.locks.lock(tenantCode);
            directory();
            if(request.platform) {
                platform=new PlatformIdentityAuthorizationReader(frame.session.getMapper(PlatformIdentityProfileMapper.class),owner.contexts.dataSource(),owner.contexts);
                requirePermission(platform.currentPlatformAllows(ACTION));
            }else {
                var members=new CurrentTenantMemberReader(owner.contexts.dataSource(),frame.session.getMapper(TenantDirectoryMapper.class),
                    frame.session.getMapper(TenantMemberIdentityMapper.class));
                home=members.openHomeUserReadScope();
                require(tenantId.equals(home.member().getTenantId()) && tenantCode.equals(home.getHomeTenantCode()));
                permissions=new CurrentTenantEffectivePermissionsReader(members,frame.session.getMapper(TenantRolePermissionFactsMapper.class));
                checkUser(one(mapper.lockMember(this)));checkUser(one(mapper.lockUser(this)));
                candidates=keys(readRoles());
                for(var role:candidates) {
                    var locked=one(mapper.lockRole(this,role.id(),role.code().getBytes(StandardCharsets.UTF_8)));
                    require(role.id().equals(locked.id()) && Arrays.equals(role.code().getBytes(StandardCharsets.UTF_8),locked.code()));
                }
                var finalRoles=readRoles();require(candidates.equals(keys(finalRoles)));requirePermission(finalRoles.forAction(ACTION).isPresent());
            }
            frame.requireCurrent();
        }
        private TenantDirectoryRow directory() {
            frame.requireCurrent();TenantDirectoryRow row=frame.session.getMapper(TenantDirectoryMapper.class).findDirectory(request.code);
            require(row!=null);row.requireConsistent();
            require(tenantId.equals(row.getId()) && tenantCode.equals(row.getTenantCode()) && status.equals(row.getStatus()));frame.requireCurrent();return row;
        }
        private CurrentTenantEffectivePermissionsReader.CurrentHomePermissions readRoles() {
            requireHome(this);var result=permissions.readCurrentHomePermissions(home);requireHome(this);
            require(tenantCode.equals(result.homeTenantCode()) && home.getUserId().equals(result.userId()));return result;
        }
        private void checkUser(WecomConfigurationAuthorizationMapper.UserRow row) {
            requireHome(this);
            require(tenantId.equals(row.tenantId()) && home.getUserId().equals(row.userId())
                && Arrays.equals(request.principal.username().getBytes(StandardCharsets.UTF_8),row.username())
                && Integer.valueOf(1).equals(row.enabled()) && Integer.valueOf(0).equals(row.deleted()));
        }
        private void requireReady(){require(ready);frame.requireCurrent();}
        public static ConfigGrant requireHome(ConfigGrant scope) {
            require(scope!=null);scope.frame.requireCurrent();require(scope.home!=null);
            CurrentTenantMemberReader.HomeUserReadScope.require(scope.home);scope.frame.phase.assertBound(scope.home.connection());return scope;
        }
        public static ConfigGrant requireRole(ConfigGrant scope,Long id,byte[] code) {
            requireHome(scope);require(scope.candidates.stream().anyMatch(role -> role.id().equals(id)
                && Arrays.equals(role.code().getBytes(StandardCharsets.UTF_8),code)));return scope;
        }
        public Long getTenantId(){requireHome(this);return tenantId;}
        public Long getUserId(){requireHome(this);return home.getUserId();}
        public String getUserTable(){requireHome(this);return home.getUserTable();}
        public String getRoleTable(){requireHome(this);return home.getRoleTable();}
        @Override public String tenantId(){requireReady();return tenantId.toString();}
        @Override public String tenantCode(){requireReady();return tenantCode;}
        @Override public String subjectType(){requireReady();return "USER";}
        @Override public String subjectId(){requireReady();return Long.toString(request.principal.userId());}
        public AuditSubject auditSubject() {
            require(request.mode==AccessMode.WRITE);revalidate();var tenant=directory();
            var attributes=org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
            require(attributes instanceof org.springframework.web.context.request.ServletRequestAttributes);
            String ip=((org.springframework.web.context.request.ServletRequestAttributes)attributes).getRequest().getRemoteAddr();
            require(ip!=null && !ip.isBlank());
            String username,realName;
            if(platform!=null) {
                var row=platform.currentWecomConfigurationProfile();
                require(Long.valueOf(request.principal.userId()).equals(row.userId()));username=row.username();realName=row.realName();
            }else {
                var row=one(frame.session.getMapper(WecomConfigurationAuthorizationMapper.class).auditUser(this));
                require(home.getUserId().equals(row.userId()) && Integer.valueOf(1).equals(row.enabled()) && Integer.valueOf(0).equals(row.deleted())
                    && Arrays.equals(request.principal.username().getBytes(StandardCharsets.UTF_8),row.username()));
                username=request.principal.username();realName=row.realName();
            }
            revalidate();return new AuditSubject(tenantId,tenantCode,tenant.getTenantName(),request.platform?"PLATFORM_USER":"USER",
                request.principal.userId(),username,realName,ip);
        }
        @Override public void revalidate() {
            requireReady();
            try {
                directory();
                if(platform!=null)requirePermission(platform.currentPlatformAllows(ACTION));
                else {var roles=readRoles();require(candidates.equals(keys(roles)));requirePermission(roles.forAction(ACTION).isPresent());}
                frame.requireCurrent();
            }catch(RuntimeException failure){close();throw failure;}
        }
        @Override public void close(){ready=false;if(home!=null)home.close();frame.close();}
        @JsonValue @Override public String toString(){return "ConfigGrant[当前配置动作与目标授权]";}
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public record AuditSubject(Long tenantId,String tenantCode,String tenantName,String actorKind,Long userId,String username,String realName,String clientIp) {
        @JsonValue @Override public String toString(){return "AuditSubject[企微配置审计主体快照]";}
    }

    private static List<RoleKey> keys(CurrentTenantEffectivePermissionsReader.CurrentHomePermissions facts) {
        var keys=new ArrayList<RoleKey>();var ids=new HashSet<Long>();var codes=new HashSet<String>();
        for(var role:facts.roles()) {
            require(role!=null && role.roleId()!=null && role.roleId()>0 && role.roleCode()!=null
                && ids.add(role.roleId()) && codes.add(role.roleCode()));
            keys.add(new RoleKey(role.roleId(),role.roleCode()));
        }
        keys.sort(Comparator.comparing(RoleKey::code,(String a,String b) -> Arrays.compareUnsigned(a.getBytes(StandardCharsets.UTF_8),b.getBytes(StandardCharsets.UTF_8)))
            .thenComparing(RoleKey::id));return List.copyOf(keys);
    }
    private record RoleKey(Long id,String code) {}
    private static <T> T one(List<T> rows){require(rows!=null && rows.size()==1 && rows.getFirst()!=null);return rows.getFirst();}
    private static void requirePermission(boolean permitted){if(!permitted)throw new BusinessException(3001,"无企微配置权限",HttpStatus.FORBIDDEN);}
    private static void require(boolean condition){if(!condition)throw com.fms.wecom.WecomConfigurationFailure.unavailable();}
}
