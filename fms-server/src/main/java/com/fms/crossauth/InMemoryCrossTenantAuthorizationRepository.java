package com.fms.crossauth;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Repository;
import org.springframework.context.annotation.Profile;

@Repository
@Profile("!test")
public class InMemoryCrossTenantAuthorizationRepository implements CrossTenantAuthorizationRepository {
    private final AtomicLong idSequence = new AtomicLong();
    private final ConcurrentHashMap<Long, CrossTenantAuthorization> authorizations = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Set<CrossTenantPermission>> userPermissions = new ConcurrentHashMap<>();

    @Override
    public CrossTenantAuthorization saveNew(CrossTenantAuthorizationDraft authorization) {
        return save(authorization.withId(nextId()));
    }

    @Override
    public CrossTenantAuthorization save(CrossTenantAuthorization authorization) {
        authorizations.put(authorization.id(), authorization);
        idSequence.accumulateAndGet(authorization.id(), Math::max);
        return authorization;
    }

    @Override
    public List<CrossTenantAuthorization> findBySourceAndTarget(String sourceTenantCode, String targetTenantCode) {
        return authorizations.values().stream()
            .filter(item -> item.sourceTenantCode().equals(sourceTenantCode))
            .filter(item -> item.targetTenantCode().equals(targetTenantCode))
            .toList();
    }

    @Override
    public List<CrossTenantAuthorization> findBySource(String sourceTenantCode) {
        return authorizations.values().stream()
            .filter(item -> item.sourceTenantCode().equals(sourceTenantCode))
            .toList();
    }

    @Override
    public List<CrossTenantAuthorization> findByTarget(String targetTenantCode) {
        return authorizations.values().stream()
            .filter(item -> item.targetTenantCode().equals(targetTenantCode))
            .toList();
    }

    @Override
    public List<CrossTenantAuthorization> findAll() {
        return authorizations.values().stream().toList();
    }

    @Override
    public Optional<CrossTenantAuthorization> findById(long authorizationId) {
        return Optional.ofNullable(authorizations.get(authorizationId));
    }

    @Override
    public void replaceUserPermissions(long authorizationId, long userId, Set<CrossTenantPermission> permissions) {
        userPermissions.put(assignmentKey(authorizationId, userId), Set.copyOf(permissions));
    }

    @Override
    public void removeUserPermissions(long authorizationId, long userId) {
        userPermissions.remove(assignmentKey(authorizationId, userId));
    }

    @Override
    public Set<CrossTenantPermission> findUserPermissions(long authorizationId, long userId) {
        return userPermissions.getOrDefault(assignmentKey(authorizationId, userId), Set.of());
    }

    @Override
    public Map<Long, Set<CrossTenantPermission>> findUserPermissions(long authorizationId) {
        String prefix = authorizationId + ":";
        return userPermissions.entrySet().stream()
            .filter(entry -> entry.getKey().startsWith(prefix))
            .collect(java.util.stream.Collectors.toUnmodifiableMap(
                entry -> Long.parseLong(entry.getKey().substring(prefix.length())),
                Map.Entry::getValue
            ));
    }

    @Override
    public void clearUserPermissions(long authorizationId) {
        userPermissions.keySet().removeIf(key -> key.startsWith(authorizationId + ":"));
    }

    long nextId() {
        return idSequence.incrementAndGet();
    }

    private String assignmentKey(long authorizationId, long userId) {
        return authorizationId + ":" + userId;
    }
}
