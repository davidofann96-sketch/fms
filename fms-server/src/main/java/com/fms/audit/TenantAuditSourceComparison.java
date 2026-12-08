package com.fms.audit;

import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.tenant.TenantTableRouteService.AuditSourceColumns;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/** 在来源所属企业的审计锚内核对同源事件。 */
public final class TenantAuditSourceComparison {
    private static final int PAGE_SIZE = 128;

    static final String EVENT_COLUMNS = """
        event_id AS eventId,event_schema_version AS eventSchemaVersion,tenant_code AS tenantCode,
               tenant_name AS tenantName,actor_kind AS actorKind,operator_user_id AS operatorUserId,
               operator_username AS operatorUsername,operator_real_name AS operatorRealName,client_ip AS clientIp,
               module_code AS moduleCode,action_type AS actionType,target_type AS targetType,target_code AS targetCode,
               change_summary AS changeSummary,CAST(before_snapshot AS CHAR) AS beforeSnapshot,
               CAST(after_snapshot AS CHAR) AS afterSnapshot,cross_tenant AS crossTenant,
               source_tenant_code AS sourceTenantCode,occurred_at_iso AS occurredAtIso,
               source_namespace AS sourceNamespace,source_event_key AS sourceEventKey,
               source_subevent_present AS sourceSubeventPresent,source_subevent_key AS sourceSubeventKey,
               source_identity_hash AS sourceIdentityHash,create_time AS createTime
        """;

    public static final String ONLINE_SQL = """
        <bind name="source" value="checked.sourceColumns"/>
        SELECT
        """ + EVENT_COLUMNS + """
        FROM `${eventTable}` WHERE source_identity_hash=#{source.identityHash,jdbcType=BINARY}
        <if test="afterEventId != null">AND event_id &gt; #{afterEventId,jdbcType=BIGINT}</if>
        ORDER BY event_id LIMIT
        """ + PAGE_SIZE;

    public static final String ARCHIVE_SQL = """
        <bind name="source" value="checked.sourceColumns"/>
        SELECT object_id AS objectId,object_ordinal AS objectOrdinal,event_id AS eventId,
               source_domain AS sourceDomain,owner_id AS ownerId,source_table AS sourceTable,
               source_namespace AS sourceNamespace,source_event_key AS sourceEventKey,
               source_subevent_present AS sourceSubeventPresent,source_subevent_key AS sourceSubeventKey,
               source_identity_hash AS sourceIdentityHash
        FROM `${checked.auditArchiveIndexTable}`
        WHERE source_identity_hash=#{source.identityHash,jdbcType=BINARY}
        <if test="cursor != null">
          AND (object_id &gt; #{cursor.objectId,jdbcType=BIGINT}
               OR (object_id=#{cursor.objectId,jdbcType=BIGINT} AND object_ordinal &gt; #{cursor.objectOrdinal,jdbcType=BIGINT}))
        </if>
        ORDER BY object_id,object_ordinal LIMIT
        """ + PAGE_SIZE;

    private TenantAuditSourceComparison() {}

    public record ArchiveCandidate(Long objectId, Long objectOrdinal, Long eventId, String sourceDomain, Long ownerId,
        String sourceTable, byte[] sourceNamespace, byte[] sourceEventKey, Integer sourceSubeventPresent,
        byte[] sourceSubeventKey, byte[] sourceIdentityHash) {
        @Override public String toString() { return "ArchiveCandidate[审计来源不回显]"; }
    }

    public static Long findReusableEvent(TenantAuditEventRow proposed, AuditSourceColumns source,
        Function<ArchiveCandidate, List<ArchiveCandidate>> loadArchivePage,
        Function<Long, List<TenantAuditEventRow.StoredEvent>> loadPage) {
        Long tenantId = source.tenantOwnerId();
        byte[] identityHash = source.identityHash();
        byte[] namespace = source.namespace();
        byte[] eventKey = source.eventKey();
        byte[] subeventKey = source.subeventKey();
        var expected = new SourceKey(namespace, eventKey, source.subeventPresent(), subeventKey);
        if (tenantId == null || tenantId <= 0 || identityHash == null || identityHash.length != 32
            || !matchesHash("TENANT", tenantId.toString(), identityHash, namespace, eventKey, source.subeventPresent(), subeventKey)) {
            throw new IllegalStateException("企业审计拟追加的来源身份不可核");
        }
        String owner = tenantId.toString();
        requireNoArchivedMatch("TENANT", tenantId, "TENANT_EVENT", identityHash, expected, loadArchivePage);
        Long afterEventId = null;
        Long found = null;
        while (true) {
            var page = loadPage.apply(afterEventId);
            if (page == null || page.size() > PAGE_SIZE) {
                throw new IllegalStateException("企业审计候选分页不可核");
            }
            for (var candidate : page) {
                if (candidate == null || candidate.eventId() == null || candidate.eventId() <= 0
                    || afterEventId != null && candidate.eventId() <= afterEventId
                    || !Arrays.equals(identityHash, candidate.sourceIdentityHash())
                    || !Objects.equals(proposed.tenantCode(), candidate.tenantCode())
                    || !matchesHash("TENANT", owner, identityHash, candidate.sourceNamespace(), candidate.sourceEventKey(),
                        candidate.sourceSubeventPresent(), candidate.sourceSubeventKey())) {
                    throw new IllegalStateException("企业审计候选身份不可核");
                }
                afterEventId = candidate.eventId();
                if (!expected.matches(candidate.sourceNamespace(), candidate.sourceEventKey(),
                    candidate.sourceSubeventPresent(), candidate.sourceSubeventKey())) continue;
                if (found != null || !candidate.sameFacts(proposed)) {
                    throw new IllegalStateException("企业审计同源身份或事实冲突");
                }
                found = candidate.eventId();
            }
            if (page.size() < PAGE_SIZE) return found;
        }
    }

    public static void requireUnusedPlatformBusinessArchiveIdentity(AuditSourceColumns source,
        Function<ArchiveCandidate, List<ArchiveCandidate>> loadPage) {
        requireNoArchivedMatch("PLATFORM", 1L, "PLATFORM_BUSINESS", source.identityHash(),
            new SourceKey(source.namespace(), source.eventKey(), source.subeventPresent(), source.subeventKey()), loadPage);
    }

    private static void requireNoArchivedMatch(String domain, Long ownerId, String sourceTable, byte[] identityHash, SourceKey expected,
        Function<ArchiveCandidate, List<ArchiveCandidate>> loadPage) {
        String owner = ownerId.toString();
        ArchiveCandidate cursor = null;
        while (true) {
            List<ArchiveCandidate> page = loadPage.apply(cursor);
            if (page == null || page.size() > PAGE_SIZE) throw new IllegalStateException("审计归档候选分页不可核");
            for (ArchiveCandidate candidate : page) {
                if (candidate == null || candidate.objectId() == null || candidate.objectId() <= 0
                    || candidate.objectOrdinal() == null || candidate.objectOrdinal() < 0
                    || candidate.eventId() == null || candidate.eventId() <= 0
                    || cursor != null && (candidate.objectId() < cursor.objectId()
                        || candidate.objectId().equals(cursor.objectId()) && candidate.objectOrdinal() <= cursor.objectOrdinal())
                    || !domain.equals(candidate.sourceDomain()) || !ownerId.equals(candidate.ownerId())
                    || !sourceTable.equals(candidate.sourceTable()) || !Arrays.equals(identityHash, candidate.sourceIdentityHash())
                    || !matchesHash(domain, owner, identityHash, candidate.sourceNamespace(), candidate.sourceEventKey(),
                        candidate.sourceSubeventPresent(), candidate.sourceSubeventKey())) {
                    throw new IllegalStateException("审计归档候选身份不可核");
                }
                if (expected.matches(candidate.sourceNamespace(), candidate.sourceEventKey(),
                    candidate.sourceSubeventPresent(), candidate.sourceSubeventKey())) {
                    // 当前事务没有锁外取得的归档原件，不能凭索引复用事件或追加新事件。
                    throw new IllegalStateException("审计归档候选尚未核实");
                }
                cursor = candidate;
            }
            if (page.size() < PAGE_SIZE) return;
        }
    }

    private record SourceKey(byte[] namespace, byte[] eventKey, Integer subeventPresent, byte[] subeventKey) {
        boolean matches(byte[] candidateNamespace, byte[] candidateEventKey, Integer candidateSubeventPresent,
            byte[] candidateSubeventKey) {
            return Arrays.equals(namespace, candidateNamespace) && Arrays.equals(eventKey, candidateEventKey)
                && Objects.equals(subeventPresent, candidateSubeventPresent) && Arrays.equals(subeventKey, candidateSubeventKey);
        }
    }

    private static boolean matchesHash(String domain, String owner, byte[] expectedHash, byte[] namespace, byte[] eventKey,
        Integer subeventPresent, byte[] subeventKey) {
        if (namespace == null || namespace.length == 0 || namespace.length > 128 || eventKey == null) return false;
        for (byte value : namespace) {
            if (value < 0) return false;
        }
        return Integer.valueOf(subeventKey == null ? 0 : 1).equals(subeventPresent)
            && MessageDigest.isEqual(expectedHash, AuditEventIdentity.candidateHash(domain, owner, namespace, eventKey, subeventKey));
    }
}
