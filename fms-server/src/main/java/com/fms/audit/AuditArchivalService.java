package com.fms.audit;

import com.fms.tenant.AuditHistoryArchiveReader;
import com.fms.common.exception.BusinessException;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** 读取已确认的历史事件。在线日期不决定事件是否另有归档副本。 */
@Service
class AuditArchivalService {
    private final TenantAuditEventQueryMapper queryMapper;
    private AuditHistoryArchiveReader reader;

    AuditArchivalService(TenantAuditEventQueryMapper queryMapper) { this.queryMapper = queryMapper; }
    @Autowired void setReader(AuditHistoryArchiveReader reader) { this.reader = reader; }

    <T> T read(Supplier<T> operation) { return reader == null ? operation.get() : reader.read(operation); }

    List<AuditEvent> findArchived(AuditService.QueryProof proof, TenantAuditEventQueryMapper.Criteria criteria) {
        return findArchived(proof,criteria,queryMapper);
    }
    List<AuditEvent> findArchived(AuditService.QueryProof proof, TenantAuditEventQueryMapper.Criteria criteria,
        TenantAuditEventQueryMapper mapper) {
        if (reader == null) throw unavailable();
        Long restricted = proof.getRestrictedUserId();
        return reader.home(proof, range(criteria)).stream().filter(e -> restricted == null || !e.crossTenant() && "USER".equals(e.readFacts().actorKind()) && restricted.equals(e.readFacts().userId()))
            .filter(criteria::matches).toList();
    }
    List<AuditEvent> findArchivedCross(CrossTenantBusinessReadAuditService.Proof proof, TenantAuditEventQueryMapper.Criteria criteria) {
        return findArchivedCross(proof,criteria,queryMapper);
    }
    List<AuditEvent> findArchivedCross(CrossTenantBusinessReadAuditService.Proof proof, TenantAuditEventQueryMapper.Criteria criteria,
        TenantAuditEventQueryMapper mapper) {
        if (reader == null) throw unavailable();
        return reader.cross(proof, range(criteria)).stream().filter(criteria::matches).toList();
    }
    List<AuditEvent> homeIdentity(AuditService.QueryProof proof, TenantAuditEventQueryMapper.Criteria criteria) {
        if (reader == null) throw unavailable();
        return reader.homeIdentity(proof, range(criteria)).stream().filter(criteria::matches).toList();
    }
    List<AuditEvent> platform(AuditService.PlatformReadProof proof, boolean identity,
        TenantAuditEventQueryMapper.Criteria criteria) {
        if (reader == null) throw unavailable();
        return reader.platform(proof, identity, range(criteria)).stream().filter(criteria::matches).toList();
    }

    private static AuditHistoryArchiveReader.Range range(TenantAuditEventQueryMapper.Criteria criteria) {
        return new AuditHistoryArchiveReader.Range(criteria.fromIso(), criteria.toIso(), criteria.eventId());
    }

    private static BusinessException unavailable() {
        return new BusinessException(90150005,"审计归档读取不可用",HttpStatus.SERVICE_UNAVAILABLE);
    }
}
