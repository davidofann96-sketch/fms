package com.fms.role;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!test")
public class InMemoryRoleRepository implements RoleRepository {
    private final AtomicLong idSequence = new AtomicLong(2000);
    private final ConcurrentHashMap<Long, RoleRecord> rolesById = new ConcurrentHashMap<>();

    @Override
    public long nextId() {
        return idSequence.incrementAndGet();
    }

    @Override
    public RoleRecord save(RoleRecord role) {
        idSequence.accumulateAndGet(role.roleId(), Math::max);
        rolesById.put(role.roleId(), role);
        return role;
    }

    @Override
    public Optional<RoleRecord> findByTenantAndCode(String tenantCode, String roleCode) {
        return rolesById.values().stream()
            .filter(role -> role.tenantCode().equals(tenantCode) && role.roleCode().equals(roleCode))
            .findFirst();
    }

    @Override
    public Optional<RoleRecord> findById(long roleId) {
        return Optional.ofNullable(rolesById.get(roleId));
    }

    @Override
    public List<RoleRecord> findByTenant(String tenantCode) {
        return rolesById.values().stream()
            .filter(role -> role.tenantCode().equals(tenantCode))
            .sorted((left, right) -> Long.compare(left.roleId(), right.roleId()))
            .toList();
    }

    @Override
    public void delete(long roleId) {
        rolesById.remove(roleId);
    }

    @Override
    public void clear() {
        rolesById.clear();
        idSequence.set(2000);
    }
}
