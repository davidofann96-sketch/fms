package com.fms.auth;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!test")
public class InMemoryAuthUserRepository implements AuthUserRepository {
    private final AtomicLong idSequence = new AtomicLong(1000);
    private final ConcurrentHashMap<Long, AuthUser> usersById = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> userIdsByUsername = new ConcurrentHashMap<>();

    @Override
    public AuthUser save(AuthUser user) {
        idSequence.accumulateAndGet(user.userId(), Math::max);
        usersById.put(user.userId(), user);
        userIdsByUsername.put(user.username(), user.userId());
        return user;
    }

    @Override
    public void delete(long userId) {
        AuthUser removed = usersById.remove(userId);
        if (removed != null) {
            userIdsByUsername.remove(removed.username(), userId);
        }
    }

    @Override
    public Optional<AuthUser> findByUsername(String username) {
        Long userId = userIdsByUsername.get(username);
        return userId == null ? Optional.empty() : findById(userId);
    }

    @Override
    public Optional<AuthUser> findById(long userId) {
        return Optional.ofNullable(usersById.get(userId));
    }

    @Override
    public List<AuthUser> findAll() {
        return List.copyOf(usersById.values());
    }

    @Override
    public List<AuthUser> findByTenant(String tenantCode) {
        return usersById.values().stream()
            .filter(user -> user.tenantCodes().contains(tenantCode))
            .filter(user -> !user.deleted())
            .sorted((left, right) -> Long.compare(left.userId(), right.userId()))
            .toList();
    }

    @Override
    public long nextId() {
        return idSequence.incrementAndGet();
    }

    @Override
    public void clear() {
        usersById.clear();
        userIdsByUsername.clear();
        idSequence.set(1000);
    }
}
