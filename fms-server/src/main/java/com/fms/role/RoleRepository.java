package com.fms.role;

import java.util.List;
import java.util.Optional;

public interface RoleRepository {
    long nextId();

    RoleRecord save(RoleRecord role);

    Optional<RoleRecord> findByTenantAndCode(String tenantCode, String roleCode);

    Optional<RoleRecord> findById(long roleId);

    List<RoleRecord> findByTenant(String tenantCode);

    void delete(long roleId);

    void clear();
}
