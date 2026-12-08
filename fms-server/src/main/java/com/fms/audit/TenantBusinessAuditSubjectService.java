package com.fms.audit;

import com.fms.auth.CurrentTenantMemberReader;
import com.fms.auth.CurrentTenantUserFactsReader;
import com.fms.auth.PlatformIdentityAuthorizationReader;
import com.fms.auth.TenantMemberIdentityRow;
import com.fms.auth.TenantUserFactsRow;
import com.fms.tenant.TenantDirectoryMapper;
import com.fms.tenant.TenantDirectoryRow;
import com.fms.tenant.TenantStatus;
import com.fms.tenant.TenantTableRouteService;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** 普通home企业审计只捕获本人的可信身份、目录及HTTP连接对端快照。 */
@Service
public final class TenantBusinessAuditSubjectService {
    private final CurrentTenantMemberReader members;
    private final CurrentTenantUserFactsReader users;
    private final PlatformIdentityAuthorizationReader platformActors;
    private final TenantDirectoryMapper directory;

    public TenantBusinessAuditSubjectService(CurrentTenantMemberReader members,
        CurrentTenantUserFactsReader users, PlatformIdentityAuthorizationReader platformActors,
        TenantDirectoryMapper directory) {
        this.members = Objects.requireNonNull(members);
        this.users = Objects.requireNonNull(users);
        this.platformActors = Objects.requireNonNull(platformActors);
        this.directory = Objects.requireNonNull(directory);
    }

    HomeIdentityFacts capture(TenantTableRouteService.BusinessAuditAppendScope scope) {
        Objects.requireNonNull(scope, "普通企业审计追加能力不能为空");
        Long tenantId = scope.getTenantId();
        String tenantCode = scope.getTenantCode();
        return capture(tenantId, tenantCode, () -> requireSameScope(scope.getTenantId(), scope.getTenantCode(),
            tenantId, tenantCode));
    }

    HomeIdentityFacts capture(TenantTableRouteService.PrintManageScope scope,
        org.mybatis.spring.SqlSessionTemplate sessions) {
        Objects.requireNonNull(scope, "打印模板审计能力不能为空");
        scope.checkCurrentAction();
        scope.requireSourceSession(sessions);
        Long tenantId = scope.getTenantId();
        String tenantCode = scope.getTenantCode();
        try {
            TenantMemberIdentityRow member = members.requireCurrentPrintHomeMember(sessions);
            TenantUserFactsRow user = users.requireCurrentPrintHomeUserFacts(sessions);
            TenantDirectoryRow tenant = sessions.getMapper(TenantDirectoryMapper.class).findDirectory(tenantCode);
            requireCurrentHomeFacts(tenantId, tenantCode, member, user, tenant);
            String clientIp = currentClientIp("打印模板审计缺少可信HTTP连接来源");
            return new HomeIdentityFacts(tenantId, tenantCode, tenant.getTenantName(),
                member.getUserId(), member.getUsername(), user.getRealName(), clientIp);
        } finally {
            scope.checkCurrentAction();
            scope.requireSourceSession(sessions);
            requireSameScope(scope.getTenantId(), scope.getTenantCode(), tenantId, tenantCode);
        }
    }

    HomeIdentityFacts capture(TenantTableRouteService.FailureAuditAppendScope scope) {
        Objects.requireNonNull(scope, "失败审计追加能力不能为空");
        Long tenantId = scope.getTenantId();
        String tenantCode = scope.getTenantCode();
        return capture(tenantId, tenantCode, () -> requireSameScope(scope.getTenantId(), scope.getTenantCode(),
            tenantId, tenantCode));
    }

    /** 管理成功事件使用原管理能力核实home／平台操作者及实际目标企业。 */
    ManagementIdentityFacts capture(TenantTableRouteService.ManagementAuditAppendScope scope) {
        Objects.requireNonNull(scope, "身份管理审计追加能力不能为空");
        Long tenantId = scope.getTenantId();
        String tenantCode = scope.getTenantCode();
        Long operatorUserId = scope.getOperatorUserId();
        boolean platformActor = scope.isPlatformActor();
        scope.checkCurrentAction();
        try {
            if (tenantId == null || tenantId <= 0 || tenantCode == null || operatorUserId == null
                || operatorUserId <= 0) throw new IllegalStateException("身份管理审计scope身份无效");
            TenantDirectoryRow tenant = directory.findDirectory(tenantCode);
            if (tenant == null) throw new IllegalStateException("身份管理审计目标企业目录缺失");
            tenant.requireConsistent();
            if (!tenantId.equals(tenant.getId()) || !tenantCode.equals(tenant.getTenantCode())
                || !TenantStatus.enabled.name().equals(tenant.getStatus())) {
                throw new IllegalStateException("身份管理审计目标企业事实不一致");
            }
            String clientIp = currentClientIp("身份管理审计缺少可信HTTP连接来源");
            if (platformActor) {
                PlatformIdentityAuthorizationReader.PlatformManagementActor actor =
                    platformActors.requireCurrentManagementActor(scope);
                if (!operatorUserId.equals(actor.userId())) {
                    throw new IllegalStateException("身份管理审计平台操作者与原scope不一致");
                }
                if (!clientIp.equals(actor.clientIp())) {
                    throw new IllegalStateException("身份管理审计平台连接来源不一致");
                }
                return new ManagementIdentityFacts(tenantId, tenantCode, tenant.getTenantName(),
                    "PLATFORM_USER", actor.userId(), actor.username(), actor.realName(), clientIp);
            }
            HomeRows rows = readCurrentHomeRows(tenantId, tenantCode);
            if (!operatorUserId.equals(rows.member().getUserId())) {
                throw new IllegalStateException("身份管理审计home操作者与原scope不一致");
            }
            return new ManagementIdentityFacts(tenantId, tenantCode, tenant.getTenantName(), "USER",
                rows.member().getUserId(), rows.member().getUsername(), rows.user().getRealName(), clientIp);
        } finally {
            scope.checkCurrentAction();
        }
    }

    /** 模块13关系事件分别核owner目录与操作者home，不从owner替代switch操作者归属。 */
    CrossAuthorizationIdentityFacts capture(TenantTableRouteService.CrossAuthorizationAuditAppendScope scope) {
        Objects.requireNonNull(scope, "模块13审计追加能力不能为空");
        Long ownerId = scope.getTenantId();
        String ownerCode = scope.getTenantCode();
        String ownerName = scope.getTenantName();
        if (scope.isPlatformActor()) {
            PlatformIdentityAuthorizationReader.PlatformManagementActor actor = scope.getPlatformActor();
            return new CrossAuthorizationIdentityFacts(ownerId, ownerCode, ownerName, "PLATFORM_USER",
                actor.userId(), actor.username(), actor.realName(), actor.clientIp());
        }
        String homeCode = scope.getActorHomeTenantCode();
        scope.getTenantId();
        try {
            TenantMemberIdentityRow member = members.requireCurrentHomeMember();
            TenantUserFactsRow user = users.requireCurrentHomeUserFacts();
            TenantDirectoryRow home = directory.findDirectory(homeCode);
            if (home == null) throw new IllegalStateException("模块13操作者home目录缺失");
            home.requireConsistent();
            requireCurrentHomeFacts(home.getId(), homeCode, member, user, home);
            String clientIp = currentClientIp("模块13用户审计缺少可信HTTP连接来源");
            scope.getTenantId();
            return new CrossAuthorizationIdentityFacts(ownerId, ownerCode, ownerName, "USER",
                member.getUserId(), member.getUsername(), user.getRealName(), clientIp);
        } finally {
            scope.getTenantId();
        }
    }

    /** 回滚后只重核当前home身份、成员与目录，不重新取代事件时刻IP快照。 */
    void recheck(TenantTableRouteService.FailureAuditAppendScope scope) {
        Objects.requireNonNull(scope, "失败审计追加能力不能为空");
        Long tenantId = scope.getTenantId();
        String tenantCode = scope.getTenantCode();
        Runnable recheckScope = () -> requireSameScope(scope.getTenantId(), scope.getTenantCode(),
            tenantId, tenantCode);
        recheckScope.run();
        try {
            readCurrentHomeRows(tenantId, tenantCode);
        } finally {
            recheckScope.run();
        }
    }

    private HomeIdentityFacts capture(Long expectedTenantId, String expectedTenantCode,
        Runnable recheckScope) {
        recheckScope.run();
        try {
            HomeRows rows = readCurrentHomeRows(expectedTenantId, expectedTenantCode);
            ServletRequestAttributes attributes =
                (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
            if (attributes == null || attributes.getRequest() == null) {
                throw new IllegalStateException("普通企业审计缺少可信HTTP连接来源");
            }
            String clientIp = attributes.getRequest().getRemoteAddr();
            if (clientIp == null || clientIp.isBlank()) {
                throw new IllegalStateException("普通企业审计缺少可信HTTP连接来源");
            }
            return new HomeIdentityFacts(expectedTenantId, expectedTenantCode, rows.tenant().getTenantName(),
                rows.member().getUserId(), rows.member().getUsername(), rows.user().getRealName(), clientIp);
        } finally {
            recheckScope.run();
        }
    }

    private HomeRows readCurrentHomeRows(Long expectedTenantId, String expectedTenantCode) {
        TenantMemberIdentityRow member = members.requireCurrentHomeMember();
        TenantUserFactsRow user = users.requireCurrentHomeUserFacts();
        TenantDirectoryRow tenant = directory.findDirectory(expectedTenantCode);
        requireCurrentHomeFacts(expectedTenantId, expectedTenantCode, member, user, tenant);
        return new HomeRows(member, user, tenant);
    }

    private static String currentClientIp(String failureMessage) {
        ServletRequestAttributes attributes = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attributes == null || attributes.getRequest() == null) {
            throw new IllegalStateException(failureMessage);
        }
        String clientIp = attributes.getRequest().getRemoteAddr();
        if (clientIp == null || clientIp.isBlank()) throw new IllegalStateException(failureMessage);
        return clientIp;
    }

    private static void requireSameScope(Long currentTenantId, String currentTenantCode,
        Long expectedTenantId, String expectedTenantCode) {
        if (!Objects.equals(currentTenantId, expectedTenantId)
            || !Objects.equals(currentTenantCode, expectedTenantCode)) {
            throw new IllegalStateException("普通企业审计追加能力在主体捕获期间已失效");
        }
    }

    private static void requireCurrentHomeFacts(Long expectedTenantId, String expectedTenantCode,
        TenantMemberIdentityRow member, TenantUserFactsRow user, TenantDirectoryRow tenant) {
        if (member == null || user == null || tenant == null
            || expectedTenantId == null || expectedTenantId <= 0
            || expectedTenantCode == null || expectedTenantCode.isBlank()
            || !expectedTenantId.equals(member.getTenantId())
            || !Objects.equals(member.getUserId(), user.getUserId())
            || !Objects.equals(member.getUsername(), user.getUsername())
            || !Integer.valueOf(1).equals(member.getEnabled())
            || !Integer.valueOf(0).equals(member.getDeleted())
            || !Integer.valueOf(1).equals(user.getEnabled())
            || !Integer.valueOf(0).equals(user.getDeleted())
            || !expectedTenantId.equals(tenant.getId())
            || !expectedTenantCode.equals(tenant.getTenantCode())
            || !TenantStatus.enabled.name().equals(tenant.getStatus())
            || user.getRealName() == null || user.getRealName().isBlank()) {
            throw new IllegalStateException("普通企业审计主体、成员或目录事实不一致");
        }
    }

    /** 仅由既有可信读取器、公共目录和Servlet连接端点形成；字符串表示不回显事实。 */
    record HomeIdentityFacts(Long tenantId, String tenantCode, String tenantName,
        Long operatorUserId, String operatorUsername, String operatorRealName, String clientIp) {
        public HomeIdentityFacts {
            Objects.requireNonNull(tenantId);
            Objects.requireNonNull(tenantCode);
            Objects.requireNonNull(tenantName);
            Objects.requireNonNull(operatorUserId);
            Objects.requireNonNull(operatorUsername);
            Objects.requireNonNull(operatorRealName);
            Objects.requireNonNull(clientIp);
        }

        @Override public String toString() { return "普通home审计主体事实（个人与企业资料不回显）"; }
    }

    record ManagementIdentityFacts(Long tenantId, String tenantCode, String tenantName, String actorKind,
        Long operatorUserId, String operatorUsername, String operatorRealName, String clientIp) {
        ManagementIdentityFacts {
            Objects.requireNonNull(tenantId);
            Objects.requireNonNull(tenantCode);
            Objects.requireNonNull(tenantName);
            Objects.requireNonNull(actorKind);
            Objects.requireNonNull(operatorUserId);
            Objects.requireNonNull(operatorUsername);
            Objects.requireNonNull(clientIp);
            if (!"USER".equals(actorKind) && !"PLATFORM_USER".equals(actorKind)) {
                throw new IllegalArgumentException("身份管理审计主体类型无效");
            }
            if ("USER".equals(actorKind) && (operatorRealName == null || operatorRealName.isBlank())) {
                throw new IllegalArgumentException("home身份管理审计缺少操作者姓名");
            }
        }

        @Override public String toString() { return "身份管理审计主体事实（个人与企业资料不回显）"; }
    }

    record CrossAuthorizationIdentityFacts(Long tenantId, String tenantCode, String tenantName, String actorKind,
        Long operatorUserId, String operatorUsername, String operatorRealName, String clientIp) {
        CrossAuthorizationIdentityFacts {
            Objects.requireNonNull(tenantId);
            Objects.requireNonNull(tenantCode);
            Objects.requireNonNull(tenantName);
            Objects.requireNonNull(actorKind);
            Objects.requireNonNull(operatorUserId);
            Objects.requireNonNull(operatorUsername);
            Objects.requireNonNull(clientIp);
            if (!"USER".equals(actorKind) && !"PLATFORM_USER".equals(actorKind)) {
                throw new IllegalArgumentException("模块13审计主体类型无效");
            }
            if ("USER".equals(actorKind) && (operatorRealName == null || operatorRealName.isBlank())) {
                throw new IllegalArgumentException("模块13用户审计缺少操作者姓名");
            }
        }
        @Override public String toString() { return "模块13审计主体事实（个人与企业资料不回显）"; }
    }

    private record HomeRows(TenantMemberIdentityRow member, TenantUserFactsRow user, TenantDirectoryRow tenant) {
        @Override public String toString() { return "当前home身份读取结果（个人与企业资料不回显）"; }
    }
}
