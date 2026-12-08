package com.fms.employee;

import com.fms.auth.CurrentTenantEffectivePermissionsReader.RoleGrant;
import com.fms.auth.CurrentTenantFieldPermissionReader;
import com.fms.auth.CurrentTenantFieldPermissionReader.CurrentHomeFieldFacts;
import com.fms.auth.RoleFieldPermissionPolicy;
import com.fms.auxiliary.AuxiliaryManagementAccessService.Access;
import com.fms.common.exception.BusinessException;
import com.fms.role.DataScope;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.EmployeeListReadScope;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EmployeeReadService {
    private static final int NAME_QUERY_BATCH_SIZE = 500;
    private final TenantTableRouteService routes;
    private final EmployeeSynchronizationMapper employees;
    private final CurrentTenantFieldPermissionReader fields;
    private final SqlSessionTemplate sqlSession;

    public EmployeeReadService(TenantTableRouteService routes, EmployeeSynchronizationMapper employees,
        CurrentTenantFieldPermissionReader fields, SqlSessionTemplate sqlSession) {
        this.routes = routes;
        this.employees = employees;
        this.fields = fields;
        this.sqlSession = sqlSession;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<EmployeeRecord> list(String tenantCode) {
        try (var scope = routes.currentEmployeeListRead(tenantCode)) {
            var rows = readRows(scope, () -> employees.selectCurrentEmployees(scope));
            var access = currentAccess(scope);
            return rows.stream().filter(row -> access.includes(row.employeeId(), row.userId())).map(row -> new EmployeeRecord(
                row.employeeId(), scope.getTenantCode(), row.wxUserId(), access.plainName(row.employeeId(), row.userId(), row.realName()),
                row.phone(), row.email(), row.departmentId(), row.departmentName(), row.positionName(), row.userId(),
                row.status() == 1, LocalDateTime.parse(row.originalLastSyncAtIso()))).toList();
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Map<String, String> auxiliaryRealNames(Access auxiliaryAccess, Set<String> valueCodes) {
        String tenantCode = auxiliaryAccess.employeeNameProjectionTenant();
        if (valueCodes.isEmpty()) return Map.of();
        try {
            // 未获员工动作时，此可选字段直接省略，不发起员工数据查询。
            var grant = fields.readCurrentEmployeeRealNameFacts(sqlSession);
            if (grant.rules().stream().noneMatch(rule -> rule.accessLevel().canReadPlain())) return Map.of();
            try (var scope = routes.currentEmployeeListRead(tenantCode)) {
                var codes = List.copyOf(valueCodes);
                var rows = new ArrayList<EmployeeSynchronizationMapper.EmployeeAuxiliaryNameRow>();
                for (int start = 0; start < codes.size(); start += NAME_QUERY_BATCH_SIZE) {
                    var batch = codes.subList(start, Math.min(start + NAME_QUERY_BATCH_SIZE, codes.size()));
                    rows.addAll(readRows(scope, () -> employees.selectVerifiedAuxiliaryEmployees(scope, batch)));
                }
                var access = currentAccess(scope);
                Set<String> seen = new HashSet<>();
                Set<String> ambiguous = new HashSet<>();
                Map<String, String> names = new HashMap<>();
                for (var row : rows) {
                    if (!valueCodes.contains(row.valueCode())) throw new TenantLifecycleFenceException("员工辅助值查询范围不一致");
                    if (!seen.add(row.valueCode())) ambiguous.add(row.valueCode());
                    if (row.employeeId() == null || row.employeeId() <= 0
                        || !row.valueCode().equals(String.format(Locale.ROOT, "EMP-%06d", row.employeeId()))) {
                        ambiguous.add(row.valueCode());
                        continue;
                    }
                    String name = access.plainName(row.employeeId(), row.userId(), row.realName());
                    if (name != null) names.put(row.valueCode(), name);
                }
                ambiguous.forEach(names::remove);
                auxiliaryAccess.employeeNameProjectionTenant();
                return Map.copyOf(names);
            }
        } catch (BusinessException denied) {
            if (denied.code() == 3001 && denied.status() == HttpStatus.FORBIDDEN) return Map.of();
            throw denied;
        }
    }

    private EmployeeAccess currentAccess(EmployeeListReadScope scope) {
        var ownEmployeeIds = readRows(scope, () -> employees.selectOwnEmployeeIds(scope));
        Long ownEmployeeId = ownEmployeeIds.size() == 1 ? ownEmployeeIds.getFirst() : null;
        var facts = fields.readCurrentEmployeeRealNameFacts(sqlSession);
        scope.checkCurrentAction();
        Set<Long> allRoles = facts.grant().grantingRoles().stream().filter(role -> role.dataScope() == DataScope.ALL)
            .map(RoleGrant::roleId).collect(Collectors.toSet());
        Set<Long> ownRoles = facts.grant().grantingRoles().stream().map(RoleGrant::roleId).collect(Collectors.toSet());
        return new EmployeeAccess(scope.getActorUserId(), ownEmployeeId, !allRoles.isEmpty(), readsName(allRoles, facts),
            readsName(ownRoles, facts));
    }

    private static boolean readsName(Set<Long> roleIds, CurrentHomeFieldFacts facts) {
        if (roleIds.isEmpty()) return false;
        try {
            return RoleFieldPermissionPolicy.resolve("employee", roleIds, Set.of("real_name"), facts.rules())
                .access("real_name").canReadPlain();
        } catch (RoleFieldPermissionPolicy.MissingFieldRuleException missing) {
            return false;
        }
    }

    private static <T> List<T> readRows(EmployeeListReadScope scope, Supplier<List<T>> read) {
        scope.beforeSql();
        var rows = read.get();
        scope.afterSql();
        if (rows == null) throw new TenantLifecycleFenceException("员工固定读取未返回结果");
        return rows;
    }

    private record EmployeeAccess(long actorId, Long ownEmployeeId, boolean all, boolean namesForAll, boolean namesForSelf) {
        private boolean isOwn(Long employeeId, Long linkedUserId) {
            return ownEmployeeId != null && ownEmployeeId.equals(employeeId) && Objects.equals(linkedUserId, actorId);
        }

        private boolean includes(Long employeeId, Long linkedUserId) { return all || isOwn(employeeId, linkedUserId); }

        private String plainName(Long employeeId, Long linkedUserId, String realName) {
            return (isOwn(employeeId, linkedUserId) ? namesForSelf : all && namesForAll) ? realName : null;
        }
    }
}
