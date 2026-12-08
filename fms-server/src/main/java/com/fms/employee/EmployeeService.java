package com.fms.employee;

import com.fms.auxiliary.AuxiliaryRepository;
import com.fms.auxiliary.AuxiliaryService;
import com.fms.auxiliary.AuxiliaryValueRecord;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantTableRouteService;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;

/** 员工主档与 EMPLOYEE 辅助核算值的最小协调服务。 */
@Service
public class EmployeeService {
    private final EmployeeRepository repository;
    private final AuxiliaryRepository auxiliaryRepository;
    private final AuxiliaryService auxiliaryService;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final EmployeeSynchronizationWriter synchronizationWriter;
    private final EmployeeSynchronizationAuditWriter synchronizationAudit;
    private final EmployeeReadService employeeReads;

    @Autowired
    public EmployeeService(
        EmployeeRepository repository,
        AuxiliaryRepository auxiliaryRepository,
        AuxiliaryService auxiliaryService,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        EmployeeSynchronizationWriter synchronizationWriter,
        EmployeeSynchronizationAuditWriter synchronizationAudit,
        EmployeeReadService employeeReads
    ) {
        this.repository = repository;
        this.auxiliaryRepository = auxiliaryRepository;
        this.auxiliaryService = auxiliaryService;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.synchronizationWriter = synchronizationWriter;
        this.synchronizationAudit = synchronizationAudit;
        this.employeeReads = employeeReads;
    }

    /** 旧手工构造只供兼容调用；缺少固定列表读取能力时列表查询会拒绝。 */
    public EmployeeService(
        EmployeeRepository repository,
        AuxiliaryRepository auxiliaryRepository,
        AuxiliaryService auxiliaryService,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        EmployeeSynchronizationWriter synchronizationWriter,
        EmployeeSynchronizationAuditWriter synchronizationAudit
    ) {
        this(repository, auxiliaryRepository, auxiliaryService, lifecycleWriteGuard, synchronizationWriter,
            synchronizationAudit, null);
    }

    /** 旧手工构造保留同步入口；员工查询仍须使用已装配字段权限的正式读取服务。 */
    public EmployeeService(EmployeeRepository repository, AuxiliaryRepository auxiliaryRepository,
        AuxiliaryService auxiliaryService, TenantLifecycleWriteGuard lifecycleWriteGuard,
        EmployeeSynchronizationWriter synchronizationWriter, EmployeeSynchronizationAuditWriter synchronizationAudit,
        TenantTableRouteService tableRoutes, EmployeeSynchronizationMapper synchronizationMapper) {
        this(repository, auxiliaryRepository, auxiliaryService, lifecycleWriteGuard, synchronizationWriter,
            synchronizationAudit);
    }

    /** 普通本企业同步的主事务入口；全员、首次登录及旧HTTP调用链尚未切换。 */
    @Transactional(propagation = Propagation.REQUIRED, isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public EmployeeRow synchronizeOrdinaryProfile(String wxUserId, String realName, String phone, String email,
        long departmentId, String departmentName, String positionName, LocalDateTime synchronizedAt, Instant checkedAt) {
        var result = synchronizationWriter.synchronize(new EmployeeSynchronizationWriter.Profile(
            wxUserId, realName, phone, email, departmentId, departmentName, positionName), synchronizedAt, checkedAt);
        synchronizationAudit.append(result);
        result.requireAuditAccess();
        return result.after();
    }

    public Optional<EmployeeRecord> findById(String tenantCode, long employeeId) {
        return repository.findById(tenantCode, employeeId);
    }

    public Optional<EmployeeRecord> findByWxUserId(String tenantCode, String wxUserId) {
        return repository.findByWxUserId(tenantCode, wxUserId);
    }

    public List<EmployeeRecord> findByTenant(String tenantCode) {
        if (employeeReads == null) {
            throw new TenantLifecycleFenceException("员工列表可信读取能力不可用");
        }
        return employeeReads.list(tenantCode);
    }

    /** 企业微信组织同步：按 wx_user_id 更新既有主档，保持员工 ID 和辅助值引用不变。 */
    @Transactional
    public EmployeeRecord upsertFromWecom(
        String tenantCode,
        String wxUserId,
        String realName,
        String phone,
        String email,
        long departmentId,
        String departmentName,
        String positionName
    ) {
        lockForEnabledTenant(tenantCode);
        EmployeeRecord employee = repository.findByWxUserId(tenantCode, wxUserId)
            .map(current -> current.withWecomProfile(
                wxUserId, realName, phone, email, departmentId, departmentName, positionName
            ))
            .orElseGet(() -> new EmployeeRecord(
                repository.nextId(), tenantCode, wxUserId, realName, phone, email,
                departmentId, departmentName, positionName, null, true, null
            ));
        EmployeeRecord saved = repository.save(employee);
        ensureAuxiliaryValue(saved);
        return saved;
    }

    /** 外部 AUTO_CREATE：只建立员工主档，不创建或授予登录账号。 */
    @Transactional
    public EmployeeRecord createFromExternal(
        String tenantCode,
        String wxUserId,
        String realName,
        String phone,
        String email
    ) {
        lockForEnabledTenant(tenantCode);
        Optional<EmployeeRecord> existing = repository.findByWxUserId(tenantCode, wxUserId);
        if (existing.isPresent()) {
            EmployeeRecord current = existing.get();
            EmployeeRecord updated = current.withWecomProfile(
                wxUserId,
                realName == null || realName.isBlank() ? current.realName() : realName,
                phone == null || phone.isBlank() ? current.phone() : phone,
                email == null || email.isBlank() ? current.email() : email,
                current.departmentId(),
                current.departmentName(),
                current.positionName()
            );
            EmployeeRecord saved = repository.save(updated);
            ensureAuxiliaryValue(saved);
            return saved;
        }
        EmployeeRecord saved = repository.save(new EmployeeRecord(
            repository.nextId(), tenantCode, wxUserId, realName, phone, email,
            0, "", "", null, true, null
        ));
        ensureAuxiliaryValue(saved);
        return saved;
    }

    @Transactional
    public EmployeeRecord bindUser(EmployeeRecord employee, long userId) {
        lockForEnabledTenant(employee.tenantCode());
        return repository.save(employee.withUserId(userId));
    }

    /** 确保主档对应的 EMPLOYEE 维度值存在，保留已有核算名称和稳定编码。 */
    @Transactional
    public AuxiliaryValueRecord ensureAuxiliaryValue(EmployeeRecord employee) {
        lockForEnabledTenant(employee.tenantCode());
        auxiliaryService.initializeTenant(employee.tenantCode());
        var type = auxiliaryRepository.findType(employee.tenantCode(), "EMPLOYEE")
            .orElseThrow(() -> new BusinessException(2401, "员工辅助核算维度不存在", HttpStatus.BAD_REQUEST));
        if (!type.enabled()) {
            throw new BusinessException(2402, "员工辅助核算维度已停用", HttpStatus.BAD_REQUEST);
        }
        String code = employee.auxiliaryValueCode();
        AuxiliaryValueRecord current = auxiliaryRepository.findValueByCode(employee.tenantCode(), "EMPLOYEE", code)
            .orElse(null);
        if (current == null) {
            return auxiliaryRepository.saveValue(new AuxiliaryValueRecord(
                employee.tenantCode(),
                "EMPLOYEE",
                code,
                employee.realName(),
                null,
                employee.enabled(),
                "employeeId=" + employee.employeeId(),
                List.of()
            ));
        }
        if (!("employeeId=" + employee.employeeId()).equals(current.remark())) {
            return auxiliaryRepository.saveValue(current.withDetails(
                current.valueName(), current.parentGroupId(), "employeeId=" + employee.employeeId()
            ));
        }
        return current;
    }

    private void lockForEnabledTenant(String tenantCode) {
        lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
    }
}
