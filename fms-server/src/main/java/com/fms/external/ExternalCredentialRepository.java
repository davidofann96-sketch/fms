package com.fms.external;

import java.util.List;
import java.util.Optional;

interface ExternalCredentialRepository {
    long nextId();
    ExternalCredential save(ExternalCredential credential);
    Optional<ExternalCredential> findById(long credentialId);
    List<ExternalCredential> findByTenant(String tenantCode);
    List<ExternalCredential> findByTokenHash(String tokenHash);
    void delete(long credentialId);
}
