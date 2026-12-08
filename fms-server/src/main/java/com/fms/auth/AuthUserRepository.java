package com.fms.auth;

import java.util.List;
import java.util.Optional;

public interface AuthUserRepository {
    AuthUser save(AuthUser user);

    void delete(long userId);

    Optional<AuthUser> findByUsername(String username);

    Optional<AuthUser> findById(long userId);

    List<AuthUser> findAll();

    List<AuthUser> findByTenant(String tenantCode);

    long nextId();

    void clear();
}
