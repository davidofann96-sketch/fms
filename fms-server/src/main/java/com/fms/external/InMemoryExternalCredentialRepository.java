package com.fms.external;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("external-in-memory")
class InMemoryExternalCredentialRepository implements ExternalCredentialRepository {
    private final AtomicLong idSequence = new AtomicLong();
    private final ConcurrentHashMap<Long, ExternalCredential> credentials = new ConcurrentHashMap<>();

    @Override
    public long nextId() {
        return idSequence.incrementAndGet();
    }

    @Override
    public ExternalCredential save(ExternalCredential credential) {
        credentials.put(credential.credentialId(), credential);
        idSequence.accumulateAndGet(credential.credentialId(), Math::max);
        return credential;
    }

    @Override
    public Optional<ExternalCredential> findById(long credentialId) {
        return Optional.ofNullable(credentials.get(credentialId));
    }

    @Override
    public List<ExternalCredential> findByTenant(String tenantCode) {
        return credentials.values().stream().filter(item -> item.tenantCode().equals(tenantCode)).toList();
    }

    @Override
    public List<ExternalCredential> findByTokenHash(String tokenHash) {
        return credentials.values().stream().filter(item -> item.tokenHash().equals(tokenHash)).toList();
    }

    @Override
    public void delete(long credentialId) {
        credentials.remove(credentialId);
    }
}
