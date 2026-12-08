package com.fms.crossauth;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public interface CrossTenantAuthorizationRepository {
    CrossTenantAuthorization saveNew(CrossTenantAuthorizationDraft authorization);

    CrossTenantAuthorization save(CrossTenantAuthorization authorization);

    List<CrossTenantAuthorization> findBySourceAndTarget(String sourceTenantCode, String targetTenantCode);

    List<CrossTenantAuthorization> findBySource(String sourceTenantCode);

    List<CrossTenantAuthorization> findByTarget(String targetTenantCode);

    List<CrossTenantAuthorization> findAll();

    Optional<CrossTenantAuthorization> findById(long authorizationId);

    /** 持久化仓储须核对两端当前企业身份；无目录的内存仓储沿用按编号读取。 */
    default Optional<CrossTenantAuthorization> findCurrentById(long authorizationId) {
        return findById(authorizationId);
    }

    void replaceUserPermissions(long authorizationId, long userId, Set<CrossTenantPermission> permissions);

    void removeUserPermissions(long authorizationId, long userId);

    Set<CrossTenantPermission> findUserPermissions(long authorizationId, long userId);

    Map<Long, Set<CrossTenantPermission>> findUserPermissions(long authorizationId);

    void clearUserPermissions(long authorizationId);
}

record CrossTenantAuthorizationDraft(
    String sourceTenantCode,
    String targetTenantCode,
    Set<CrossTenantPermission> permissions,
    LocalDate validFrom,
    LocalDate validUntil,
    String description,
    CrossTenantAuthorizationStatus status,
    LocalDateTime createTime,
    LocalDateTime updateTime
) {
    CrossTenantAuthorization withId(long id) {
        return new CrossTenantAuthorization(
            id, sourceTenantCode, targetTenantCode, permissions, validFrom, validUntil, description,
            status, createTime, updateTime
        );
    }
}
