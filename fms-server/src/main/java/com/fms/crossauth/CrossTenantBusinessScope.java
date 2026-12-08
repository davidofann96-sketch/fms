package com.fms.crossauth;

import com.fasterxml.jackson.annotation.JsonIgnoreType;
import com.fms.audit.CrossTenantBusinessReadAuditService.Proof;
import com.fms.auth.CrossTenantActionCode;
import com.fms.auth.CurrentActionAvailabilityReader.Availability;
import com.fms.auth.PrimaryTransactionContexts.CurrentTransaction;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantModuleAvailability;
import com.fms.tenant.TenantResponse;
import com.fms.tenant.TenantService;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.http.HttpStatus;

/** 原13权限包的兼容判断，以及同一业务事务内的跨企业目标读取范围。 */
@JsonIgnoreType
public final class CrossTenantBusinessScope {
    private static final Map<CrossTenantPermission, List<Module>> REQUIRED_MODULES = requirements();

    private final Proof proof;
    private final CrossTenantCurrentGrantReader.VersionedGrant grant;
    private final CurrentTransaction transaction;
    private final SqlSessionTemplate sessions;
    private final TenantModuleAvailability module;
    private final Availability relationshipPublication;
    private final Availability assignmentPublication;

    private CrossTenantBusinessScope(Proof proof, CrossTenantCurrentGrantReader.VersionedGrant grant,
            CurrentTransaction transaction, SqlSessionTemplate sessions, TenantModuleAvailability module,
            Availability relationshipPublication, Availability assignmentPublication) {
        this.proof = proof;
        this.grant = grant;
        this.transaction = transaction;
        this.sessions = sessions;
        this.module = module;
        this.relationshipPublication = relationshipPublication;
        this.assignmentPublication = assignmentPublication;
    }

    /** 当前只签发15已经登记的审计列表/详情范围，查询条件和可见字段沿用15的固定投影。 */
    public static CrossTenantBusinessScope requireCurrentAction(Proof proof,
            CrossTenantCurrentGrantReader.VersionedGrant grant, CurrentTransaction transaction,
            SqlSessionTemplate sessions, TenantModuleAvailability module, Availability relationshipPublication,
            Availability assignmentPublication) {
        var scope = new CrossTenantBusinessScope(proof, grant, transaction, sessions, module,
            relationshipPublication, assignmentPublication);
        scope.requireAuditRead(proof);
        return scope;
    }

    public void requireAuditRead(Proof consumer) {
        var action = CrossTenantActionCode.AUDIT_VIEW;
        if (consumer != proof || !proof.permitsModuleAction(action)) throw new IllegalStateException("跨企业审计读取用途不一致");
        proof.requireModuleSource(grant, transaction, sessions);
        if (!grant.allowsPackageAction(action, java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")))
            || !module.enabledFor(grant.sourceTenantId(), proof.getAuditTenantCode(), action.moduleCode(),
                transaction, sessions.getConnection())) throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        var relationship = relationshipPublication.requireOpenFor(action, module, grant.relationshipVersion(), transaction);
        var assignment = assignmentPublication.requireOpenFor(action, module, grant.assignmentVersion(), transaction);
        if (!relationship.releaseId().equals(assignment.releaseId())
                || !relationship.directoryRevision().equals(assignment.directoryRevision())) {
            throw new IllegalStateException("跨企业审计动作发布版本与目录修订不一致");
        }
    }

    static void requireAvailable(
        TenantService tenantService, String sourceTenantCode, Set<CrossTenantPermission> permissions
    ) {
        Set<CrossTenantPermission> unavailable = unavailable(tenantService, sourceTenantCode, permissions);
        if (unavailable.isEmpty()) {
            return;
        }
        throw new com.fms.common.exception.BusinessException(
            4418,
            "授权方企业未启用所需模块：" + missingModuleNames(tenantService, sourceTenantCode, unavailable)
                + "，无法分配权限包：" + permissionNames(unavailable),
            org.springframework.http.HttpStatus.BAD_REQUEST
        );
    }

    static Set<CrossTenantPermission> filterAvailable(
        TenantService tenantService, String sourceTenantCode, Set<CrossTenantPermission> permissions
    ) {
        if (tenantService == null || permissions == null || permissions.isEmpty()) {
            return permissions == null ? Set.of() : Set.copyOf(permissions);
        }
        Set<CrossTenantPermission> unavailable = unavailable(tenantService, sourceTenantCode, permissions);
        return permissions.stream()
            .filter(permission -> !unavailable.contains(permission))
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private static Set<CrossTenantPermission> unavailable(
        TenantService tenantService, String sourceTenantCode, Set<CrossTenantPermission> permissions
    ) {
        if (tenantService == null || permissions == null || permissions.isEmpty()) {
            return Set.of();
        }
        Set<CrossTenantPermission> businessPermissions = permissions.stream()
            .filter(permission -> permission != CrossTenantPermission.APPROVE)
            .collect(java.util.stream.Collectors.toCollection(() -> new LinkedHashSet<>()));
        if (businessPermissions.isEmpty()) {
            return Set.of();
        }

        TenantResponse source;
        try {
            source = tenantService.detail(sourceTenantCode);
        } catch (RuntimeException ignored) {
            // The real Spring path must fail closed if the source tenant cannot be inspected.
            return Set.copyOf(businessPermissions);
        }
        if (source == null) {
            return Set.copyOf(businessPermissions);
        }
        return businessPermissions.stream()
            .filter(permission -> !isEnabled(source, permission))
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private static boolean isEnabled(TenantResponse source, CrossTenantPermission permission) {
        Object rawModules = source.config() == null ? null : source.config().get("modules");
        if (!(rawModules instanceof Map<?, ?> modules)) {
            return false;
        }
        return REQUIRED_MODULES.getOrDefault(permission, List.of()).stream()
            .allMatch(module -> Boolean.TRUE.equals(modules.get(module.code())));
    }

    private static String missingModuleNames(
        TenantService tenantService, String sourceTenantCode, Set<CrossTenantPermission> permissions
    ) {
        if (tenantService == null) {
            return "企业模块信息";
        }
        TenantResponse source;
        try {
            source = tenantService.detail(sourceTenantCode);
        } catch (RuntimeException ignored) {
            return "企业模块信息";
        }
        if (source == null) {
            return "企业模块信息";
        }
        Object rawModules = source.config() == null ? null : source.config().get("modules");
        if (!(rawModules instanceof Map<?, ?> modules)) {
            return "企业模块信息";
        }
        LinkedHashSet<String> names = new LinkedHashSet<>();
        permissions.forEach(permission -> REQUIRED_MODULES.getOrDefault(permission, List.of()).stream()
            .filter(module -> !Boolean.TRUE.equals(modules.get(module.code())))
            .map(Module::name)
            .forEach(names::add));
        return names.isEmpty() ? "企业模块信息" : String.join("、", names);
    }

    private static String permissionNames(Set<CrossTenantPermission> permissions) {
        return permissions.stream().map(permission -> switch (permission) {
            case QUERY -> "查询";
            case REVIEW -> "复核";
            case APPROVE -> "审批";
            case AUDIT -> "审计";
        }).sorted().toList().stream().reduce((left, right) -> left + "、" + right).orElse("未知");
    }

    private static Map<CrossTenantPermission, List<Module>> requirements() {
        Map<CrossTenantPermission, List<Module>> requirements = new EnumMap<>(CrossTenantPermission.class);
        requirements.put(CrossTenantPermission.QUERY, List.of(
            new Module("generalLedger", "总账"), new Module("financialReport", "财务报表")
        ));
        requirements.put(CrossTenantPermission.REVIEW, List.of(new Module("generalLedger", "总账")));
        requirements.put(CrossTenantPermission.AUDIT, List.of(new Module("auditLog", "审计日志")));
        return Map.copyOf(requirements);
    }

    private record Module(String code, String name) { }
}
