package com.fms.employee;

import java.util.List;
import java.util.Optional;

public interface EmployeeRepository {
    EmployeeRecord save(EmployeeRecord employee);

    Optional<EmployeeRecord> findById(String tenantCode, long employeeId);

    Optional<EmployeeRecord> findByWxUserId(String tenantCode, String wxUserId);

    List<EmployeeRecord> findByTenant(String tenantCode);

    long nextId();

    void clear();
}
