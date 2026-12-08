package com.fms.tenant;

import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 固定审计归档读取；物理表仅由封闭来源证明确定。 */
@Mapper
interface PlatformCreationArchiveMapper {
    record History(Integer installedRank, String version, String type, String script, Integer checksum, Boolean success) { }
    record Batch(Long batchId, String sourceDomain, Long ownerId, String sourceTable,
        byte[] snapshotId, String sourceRange, Integer schemaVersion, String stage,
        Integer attempt, Long fence, Long recordCount, Long objectCount, Long byteCount, byte[] orderedSha256,
        byte[] objectsSha256, String verificationReference, String firstConfirmedAt, Long revision,
        Long rangeCount, String rangeDigest, String referenceDigest) { }
    record ArchiveObject(Long objectId, Long batchId, Long batchObjectOrdinal, byte[] objectVersion,
        Long objectSize, byte[] objectSha256, Long recordCount, byte[] indexSha256, String status,
        Long revision, Long deleteEpoch, Integer acceptingPins) { }
    record IndexRow(String sourceDomain, Long ownerId, String sourceTable, Long eventId, Long batchId,
        Long objectId, byte[] objectVersion, Long objectOrdinal, String occurredAtIso, String moduleCode,
        String actionType, Long operatorUserId, byte[] sourceNamespace, byte[] sourceEventKey,
        Integer sourceSubeventPresent, byte[] sourceSubeventKey, byte[] sourceIdentityHash, Long revision,
        Integer inRange, Integer matchesOnline, Long batchObjectOrdinal) { }
    record RangeEntry(Long ordinal, String eventId) { }
    record Pin(byte[] objectVersion, Long deleteEpoch, byte[] queryKey, Long revision) { }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.tenant.PlatformCreationArchivePrefetcher$Scope@requireGuardLock(scope)\"/>"
        + " SELECT guard_id FROM `${checked.auditGuardTable}` ORDER BY guard_id FOR UPDATE</script>")
    List<Integer> lockIdentity(@Param("scope") PlatformCreationArchivePrefetcher.Scope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.PlatformCreationArchivePrefetcher$Scope@requireSnapshot(scope)"/>
        SELECT installed_rank AS installedRank,version,type,script,checksum,success
        FROM flyway_schema_history WHERE version IN
        <foreach collection="checked.migrationVersions" item="version" open="(" separator="," close=")">
          #{version,jdbcType=VARCHAR}
        </foreach>
        ORDER BY installed_rank
        </script>
        """)
    List<History> installationHistory(@Param("scope") PlatformCreationArchivePrefetcher.Scope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.PlatformCreationArchivePrefetcher$Scope@requireTenantVersionRead(scope)"/>
        SELECT template_sha256 FROM `${checked.tenantVersionTable}`
        WHERE template_code='V1_1_5__audit_archive.sql'
          AND BINARY template_code=BINARY 'V1_1_5__audit_archive.sql'
        </script>
        """)
    List<String> tenantArchiveVersion(@Param("scope") PlatformCreationArchivePrefetcher.Scope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.PlatformCreationArchivePrefetcher$Scope@requireSnapshot(scope)"/>
        SELECT event_id FROM `${checked.onlineTable}`
        WHERE source_identity_hash=#{checked.targetIdentityHash,jdbcType=BINARY}
          AND source_namespace=#{checked.targetNamespace,jdbcType=VARBINARY}
          AND source_event_key=#{checked.targetEventKey,jdbcType=LONGVARBINARY}
          AND source_subevent_present=#{checked.targetSubeventPresent,jdbcType=TINYINT}
          AND source_subevent_key &lt;=&gt; #{checked.targetSubeventKey,jdbcType=LONGVARBINARY}
        ORDER BY event_id LIMIT 2
        </script>
        """)
    List<Long> targetOnlineIds(@Param("scope") PlatformCreationArchivePrefetcher.Scope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.PlatformCreationArchivePrefetcher$Scope@requireSnapshot(scope)"/>
        SELECT EXISTS(SELECT 1 FROM `${checked.archiveIndexTable}`
          WHERE BINARY source_domain=BINARY #{checked.auditDomain,jdbcType=VARCHAR} AND owner_id=#{checked.ownerId,jdbcType=BIGINT}
            AND BINARY source_table&lt;&gt;BINARY #{checked.sourceTable,jdbcType=VARCHAR}
            AND source_identity_hash=#{checked.targetIdentityHash,jdbcType=BINARY}
            AND ((source_namespace=#{checked.targetNamespace,jdbcType=VARBINARY}
                  AND source_event_key=#{checked.targetEventKey,jdbcType=LONGVARBINARY}
                  AND source_subevent_present=#{checked.targetSubeventPresent,jdbcType=TINYINT}
                  AND source_subevent_key &lt;=&gt; #{checked.targetSubeventKey,jdbcType=LONGVARBINARY})
              OR
        """ + PlatformTenantBusinessAuditMapper.INVALID_SOURCE_PARTS_SQL + "))</script>")
    Integer otherTableCandidate(@Param("scope") PlatformCreationArchivePrefetcher.Scope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.PlatformCreationArchivePrefetcher$Scope@requireSnapshot(scope)"/>
        SELECT batch_id AS batchId,source_domain AS sourceDomain,owner_id AS ownerId,source_table AS sourceTable,
               snapshot_id AS snapshotId,
               JSON_MERGE_PATCH(JSON_OBJECT('formatVersion',JSON_EXTRACT(source_range,'$.formatVersion'),
                 'sourceDomain',CASE WHEN JSON_TYPE(JSON_EXTRACT(source_range,'$.sourceDomain'))='STRING'
                   THEN LEFT(JSON_UNQUOTE(JSON_EXTRACT(source_range,'$.sourceDomain')),129) END,
                 'ownerId',CASE WHEN JSON_TYPE(JSON_EXTRACT(source_range,'$.ownerId'))='STRING'
                   THEN LEFT(JSON_UNQUOTE(JSON_EXTRACT(source_range,'$.ownerId')),129) END,
                 'sourceTable',CASE WHEN JSON_TYPE(JSON_EXTRACT(source_range,'$.sourceTable'))='STRING'
                   THEN LEFT(JSON_UNQUOTE(JSON_EXTRACT(source_range,'$.sourceTable')),129) END),
                 CASE WHEN JSON_CONTAINS_PATH(source_range,'one','$.eventsSha256')=0 THEN JSON_OBJECT()
                   ELSE JSON_OBJECT('eventsSha256',CASE WHEN JSON_TYPE(JSON_EXTRACT(source_range,'$.eventsSha256'))='STRING'
                     THEN LEFT(JSON_UNQUOTE(JSON_EXTRACT(source_range,'$.eventsSha256')),65) ELSE '' END) END,
                 CASE WHEN JSON_CONTAINS_PATH(source_range,'one','$.snapshotAt')=0 THEN JSON_OBJECT()
                   ELSE JSON_OBJECT('snapshotAt',CASE WHEN JSON_TYPE(JSON_EXTRACT(source_range,'$.snapshotAt'))='STRING'
                     THEN LEFT(JSON_UNQUOTE(JSON_EXTRACT(source_range,'$.snapshotAt')),21) ELSE '' END) END) AS sourceRange,
               schema_version AS schemaVersion, stage, attempt, fence, record_count AS recordCount,
               object_count AS objectCount, byte_count AS byteCount, ordered_sha256 AS orderedSha256,
               objects_sha256 AS objectsSha256,
               CASE WHEN verification_reference IS NULL THEN NULL ELSE JSON_OBJECT(
                 'formatVersion',JSON_EXTRACT(verification_reference,'$.formatVersion'),
                 'sourceDomain',CASE WHEN JSON_TYPE(JSON_EXTRACT(verification_reference,'$.sourceDomain'))='STRING' THEN LEFT(JSON_UNQUOTE(JSON_EXTRACT(verification_reference,'$.sourceDomain')),129) END,
                 'ownerId',CASE WHEN JSON_TYPE(JSON_EXTRACT(verification_reference,'$.ownerId'))='STRING' THEN LEFT(JSON_UNQUOTE(JSON_EXTRACT(verification_reference,'$.ownerId')),129) END,
                 'sourceTable',CASE WHEN JSON_TYPE(JSON_EXTRACT(verification_reference,'$.sourceTable'))='STRING' THEN LEFT(JSON_UNQUOTE(JSON_EXTRACT(verification_reference,'$.sourceTable')),129) END,
                 'batchId',CASE WHEN JSON_TYPE(JSON_EXTRACT(verification_reference,'$.batchId'))='STRING' THEN LEFT(JSON_UNQUOTE(JSON_EXTRACT(verification_reference,'$.batchId')),129) END,
                 'snapshotId',CASE WHEN JSON_TYPE(JSON_EXTRACT(verification_reference,'$.snapshotId'))='STRING' THEN LEFT(JSON_UNQUOTE(JSON_EXTRACT(verification_reference,'$.snapshotId')),257) END,
                 'orderedSha256',CASE WHEN JSON_TYPE(JSON_EXTRACT(verification_reference,'$.orderedSha256'))='STRING' THEN LEFT(JSON_UNQUOTE(JSON_EXTRACT(verification_reference,'$.orderedSha256')),129) END,
                 'objectsSha256',CASE WHEN JSON_TYPE(JSON_EXTRACT(verification_reference,'$.objectsSha256'))='STRING' THEN LEFT(JSON_UNQUOTE(JSON_EXTRACT(verification_reference,'$.objectsSha256')),129) END,
                 'recordCount',CASE WHEN JSON_TYPE(JSON_EXTRACT(verification_reference,'$.recordCount'))='STRING' THEN LEFT(JSON_UNQUOTE(JSON_EXTRACT(verification_reference,'$.recordCount')),129) END,
                 'objectCount',CASE WHEN JSON_TYPE(JSON_EXTRACT(verification_reference,'$.objectCount'))='STRING' THEN LEFT(JSON_UNQUOTE(JSON_EXTRACT(verification_reference,'$.objectCount')),129) END,
                 'byteCount',CASE WHEN JSON_TYPE(JSON_EXTRACT(verification_reference,'$.byteCount'))='STRING' THEN LEFT(JSON_UNQUOTE(JSON_EXTRACT(verification_reference,'$.byteCount')),129) END,
                 'confirmedRevision',CASE WHEN JSON_TYPE(JSON_EXTRACT(verification_reference,'$.confirmedRevision'))='STRING' THEN LEFT(JSON_UNQUOTE(JSON_EXTRACT(verification_reference,'$.confirmedRevision')),129) END,
                 'minimumRetentionUntil',CASE WHEN JSON_TYPE(JSON_EXTRACT(verification_reference,'$.minimumRetentionUntil'))='STRING'
                   THEN LEFT(JSON_UNQUOTE(JSON_EXTRACT(verification_reference,'$.minimumRetentionUntil')),21) END,
                 'evidenceReference',CASE WHEN JSON_TYPE(JSON_EXTRACT(verification_reference,'$.evidenceReference'))='STRING'
                   THEN LEFT(JSON_UNQUOTE(JSON_EXTRACT(verification_reference,'$.evidenceReference')),512) END)
               END AS verificationReference,
               DATE_FORMAT(first_confirmed_at,'%Y-%m-%dT%H:%i:%s') AS firstConfirmedAt, revision,
               CASE WHEN JSON_TYPE(JSON_EXTRACT(source_range,'$.eventIds'))='ARRAY'
                 THEN JSON_LENGTH(source_range,'$.eventIds') END AS rangeCount,
               SHA2(CAST(source_range AS CHAR),256) AS rangeDigest,
               SHA2(CAST(verification_reference AS CHAR),256) AS referenceDigest
        FROM `${checked.archiveBatchTable}`
        WHERE (#{checked.auditDomain,jdbcType=VARCHAR}='TENANT'
           OR (BINARY source_domain=BINARY #{checked.auditDomain,jdbcType=VARCHAR}
               AND owner_id=#{checked.ownerId,jdbcType=BIGINT} AND BINARY source_table=BINARY #{checked.sourceTable,jdbcType=VARCHAR}))
          AND (#{after,jdbcType=BIGINT} IS NULL OR batch_id&gt;#{after,jdbcType=BIGINT})
        ORDER BY batch_id LIMIT 128
        </script>
        """)
    List<Batch> batches(@Param("scope") PlatformCreationArchivePrefetcher.Scope scope,@Param("after") Long after);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.PlatformCreationArchivePrefetcher$Scope@requireSnapshot(scope)"/>
        SELECT o.object_id AS objectId, o.batch_id AS batchId, o.batch_object_ordinal AS batchObjectOrdinal,
               o.object_version AS objectVersion, o.object_size AS objectSize, o.object_sha256 AS objectSha256,
               o.record_count AS recordCount, o.index_sha256 AS indexSha256, o.status,
               o.revision, o.delete_epoch AS deleteEpoch, o.accepting_pins AS acceptingPins
        FROM `${checked.archiveObjectTable}` o JOIN `${checked.archiveBatchTable}` b ON b.batch_id=o.batch_id
        WHERE BINARY b.source_domain=BINARY #{checked.auditDomain,jdbcType=VARCHAR} AND b.owner_id=#{checked.ownerId,jdbcType=BIGINT} AND BINARY b.source_table=BINARY #{checked.sourceTable,jdbcType=VARCHAR}
          AND b.batch_id=#{batchId,jdbcType=BIGINT}
          AND (#{after,jdbcType=BIGINT} IS NULL OR o.batch_object_ordinal&gt;#{after,jdbcType=BIGINT}
               OR (o.batch_object_ordinal=#{after,jdbcType=BIGINT} AND o.object_id&gt;#{afterId,jdbcType=BIGINT}))
        ORDER BY o.batch_object_ordinal,o.object_id LIMIT 128
        </script>
        """)
    List<ArchiveObject> objects(@Param("scope") PlatformCreationArchivePrefetcher.Scope scope,
        @Param("batchId") long batchId,@Param("after") Long after,@Param("afterId") Long afterId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.PlatformCreationArchivePrefetcher$Scope@requireSnapshot(scope)"/>
        SELECT i.source_domain AS sourceDomain, i.owner_id AS ownerId, i.source_table AS sourceTable,
               i.event_id AS eventId, i.batch_id AS batchId, i.object_id AS objectId, i.object_version AS objectVersion,
               i.object_ordinal AS objectOrdinal, i.occurred_at_iso AS occurredAtIso, i.module_code AS moduleCode,
               i.action_type AS actionType, i.operator_user_id AS operatorUserId, i.source_namespace AS sourceNamespace,
               i.source_event_key AS sourceEventKey, i.source_subevent_present AS sourceSubeventPresent,
               i.source_subevent_key AS sourceSubeventKey, i.source_identity_hash AS sourceIdentityHash, i.revision,
               1 AS inRange,1 AS matchesOnline,o.batch_object_ordinal AS batchObjectOrdinal
        FROM `${checked.archiveIndexTable}` i JOIN `${checked.archiveBatchTable}` b ON b.batch_id=i.batch_id
        JOIN `${checked.archiveObjectTable}` o ON o.object_id=i.object_id AND o.batch_id=i.batch_id
        WHERE BINARY b.source_domain=BINARY #{checked.auditDomain,jdbcType=VARCHAR} AND b.owner_id=#{checked.ownerId,jdbcType=BIGINT} AND BINARY b.source_table=BINARY #{checked.sourceTable,jdbcType=VARCHAR}
          AND i.batch_id=#{batchId,jdbcType=BIGINT}
          AND (#{afterObject,jdbcType=BIGINT} IS NULL OR o.batch_object_ordinal&gt;#{afterObject,jdbcType=BIGINT}
               OR (o.batch_object_ordinal=#{afterObject,jdbcType=BIGINT} AND (i.object_ordinal&gt;#{afterOrdinal,jdbcType=BIGINT}
                 OR (i.object_ordinal=#{afterOrdinal,jdbcType=BIGINT} AND i.event_id&gt;#{afterEvent,jdbcType=BIGINT}))))
        ORDER BY o.batch_object_ordinal,i.object_ordinal,i.event_id LIMIT 128
        </script>
        """)
    List<IndexRow> indices(@Param("scope") PlatformCreationArchivePrefetcher.Scope scope,
        @Param("batchId") long batchId,@Param("afterObject") Long afterObject,@Param("afterOrdinal") Long afterOrdinal,
        @Param("afterEvent") Long afterEvent);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.PlatformCreationArchivePrefetcher$Scope@requireSnapshot(scope)"/>
        SELECT j.ord AS ordinal,
               CASE WHEN JSON_TYPE(JSON_EXTRACT(b.source_range,CONCAT('$.eventIds[',j.ord-1,']')))='STRING'
                 THEN LEFT(JSON_UNQUOTE(JSON_EXTRACT(b.source_range,CONCAT('$.eventIds[',j.ord-1,']'))),20) END AS eventId
        FROM `${checked.archiveBatchTable}` b
        CROSS JOIN JSON_TABLE(b.source_range,'$.eventIds[*]' COLUMNS(ord FOR ORDINALITY)) j
        WHERE b.batch_id=#{batchId,jdbcType=BIGINT} AND j.ord&gt;#{after,jdbcType=BIGINT}
        ORDER BY j.ord LIMIT 128
        </script>
        """)
    List<RangeEntry> rangePage(@Param("scope") PlatformCreationArchivePrefetcher.Scope scope,
        @Param("batchId") long batchId,@Param("after") long after);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.PlatformCreationArchivePrefetcher$Scope@requireSnapshot(scope)"/>
        SELECT COUNT(DISTINCT BINARY JSON_UNQUOTE(JSON_EXTRACT(b.source_range,CONCAT('$.eventIds[',j.ord-1,']'))))
        FROM `${checked.archiveBatchTable}` b
        CROSS JOIN JSON_TABLE(b.source_range,'$.eventIds[*]' COLUMNS(ord FOR ORDINALITY)) j
        WHERE b.batch_id=#{batchId,jdbcType=BIGINT}
        </script>
        """)
    Long distinctRangeCount(@Param("scope") PlatformCreationArchivePrefetcher.Scope scope,@Param("batchId") long batchId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.PlatformCreationArchivePrefetcher$Scope@requireSnapshot(scope)"/>
        SELECT i.source_domain AS sourceDomain, i.owner_id AS ownerId, i.source_table AS sourceTable,
               i.event_id AS eventId, i.batch_id AS batchId, i.object_id AS objectId, i.object_version AS objectVersion,
               i.object_ordinal AS objectOrdinal, i.occurred_at_iso AS occurredAtIso, i.module_code AS moduleCode,
               i.action_type AS actionType, i.operator_user_id AS operatorUserId, i.source_namespace AS sourceNamespace,
               i.source_event_key AS sourceEventKey, i.source_subevent_present AS sourceSubeventPresent,
               i.source_subevent_key AS sourceSubeventKey, i.source_identity_hash AS sourceIdentityHash, i.revision,
               (r.event_id IS NOT NULL) AS inRange,
               (a.event_id IS NOT NULL AND (BINARY i.occurred_at_iso &lt;=&gt; BINARY a.occurred_at_iso)
                 AND (BINARY i.module_code &lt;=&gt; BINARY a.module_code) AND (BINARY i.action_type &lt;=&gt; BINARY a.action_type)
                 AND (i.operator_user_id &lt;=&gt; a.operator_user_id) AND (i.source_namespace &lt;=&gt; a.source_namespace)
                 AND (i.source_event_key &lt;=&gt; a.source_event_key) AND (i.source_subevent_present &lt;=&gt; a.source_subevent_present)
                 AND (i.source_subevent_key &lt;=&gt; a.source_subevent_key) AND (i.source_identity_hash &lt;=&gt; a.source_identity_hash)) AS matchesOnline,
               NULL AS batchObjectOrdinal
        FROM `${checked.archiveIndexTable}` i JOIN `${checked.archiveBatchTable}` b ON b.batch_id=i.batch_id
        LEFT JOIN JSON_TABLE(b.source_range,'$.eventIds[*]' COLUMNS(event_id VARCHAR(20) PATH '$')) r
          ON BINARY r.event_id=BINARY CAST(i.event_id AS CHAR)
        LEFT JOIN `${checked.onlineTable}` a ON a.event_id=i.event_id
        WHERE i.batch_id=#{batchId,jdbcType=BIGINT}
          AND (#{afterObject,jdbcType=BIGINT} IS NULL OR i.object_id&gt;#{afterObject,jdbcType=BIGINT}
               OR (i.object_id=#{afterObject,jdbcType=BIGINT} AND (i.object_ordinal&gt;#{afterOrdinal,jdbcType=BIGINT}
                 OR (i.object_ordinal=#{afterOrdinal,jdbcType=BIGINT} AND i.event_id&gt;#{afterEvent,jdbcType=BIGINT}))))
        ORDER BY i.object_id,i.object_ordinal,i.event_id LIMIT 128
        </script>
        """)
    List<IndexRow> pendingIndices(@Param("scope") PlatformCreationArchivePrefetcher.Scope scope,
        @Param("batchId") long batchId,@Param("afterObject") Long afterObject,@Param("afterOrdinal") Long afterOrdinal,
        @Param("afterEvent") Long afterEvent);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.PlatformCreationArchivePrefetcher$Scope@requireSnapshot(scope)"/>
        SELECT COUNT(*) FROM `${checked.archiveIndexTable}` i
        LEFT JOIN `${checked.archiveBatchTable}` b ON b.batch_id=i.batch_id
        LEFT JOIN `${checked.archiveObjectTable}` o ON o.object_id=i.object_id AND o.batch_id=i.batch_id
        WHERE (BINARY i.source_domain=BINARY #{checked.auditDomain,jdbcType=VARCHAR} AND i.owner_id=#{checked.ownerId,jdbcType=BIGINT} AND BINARY i.source_table=BINARY #{checked.sourceTable,jdbcType=VARCHAR}
              AND (b.batch_id IS NULL OR BINARY b.source_domain&lt;&gt;BINARY #{checked.auditDomain,jdbcType=VARCHAR} OR b.owner_id&lt;&gt;#{checked.ownerId,jdbcType=BIGINT}
                   OR BINARY b.source_table&lt;&gt;BINARY #{checked.sourceTable,jdbcType=VARCHAR}
                   OR (b.first_confirmed_at IS NOT NULL AND (o.object_id IS NULL OR i.object_version&lt;&gt;o.object_version))))
           OR (b.batch_id IS NOT NULL AND BINARY b.source_domain=BINARY #{checked.auditDomain,jdbcType=VARCHAR} AND b.owner_id=#{checked.ownerId,jdbcType=BIGINT}
              AND BINARY b.source_table=BINARY #{checked.sourceTable,jdbcType=VARCHAR}
              AND (BINARY i.source_domain&lt;&gt;BINARY #{checked.auditDomain,jdbcType=VARCHAR} OR i.owner_id&lt;&gt;#{checked.ownerId,jdbcType=BIGINT}
                   OR BINARY i.source_table&lt;&gt;BINARY #{checked.sourceTable,jdbcType=VARCHAR}))
           OR (#{checked.auditDomain,jdbcType=VARCHAR}='TENANT'
               AND (BINARY i.source_domain&lt;&gt;BINARY #{checked.auditDomain,jdbcType=VARCHAR}
                    OR i.owner_id&lt;&gt;#{checked.ownerId,jdbcType=BIGINT}
                    OR BINARY i.source_table&lt;&gt;BINARY #{checked.sourceTable,jdbcType=VARCHAR}))
        </script>
        """)
    Long orphanedIndices(@Param("scope") PlatformCreationArchivePrefetcher.Scope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.PlatformCreationArchivePrefetcher$Scope@requireSnapshot(scope)"/>
        SELECT COUNT(*) FROM `${checked.archiveObjectTable}` o
        LEFT JOIN `${checked.archiveBatchTable}` b ON b.batch_id=o.batch_id WHERE b.batch_id IS NULL
        </script>
        """)
    Long orphanedObjects(@Param("scope") PlatformCreationArchivePrefetcher.Scope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.tenant.PlatformCreationArchivePrefetcher$Scope@requireBusinessSnapshotEvents(scope,eventIds)\"/>"
        + " SELECT " + PlatformTenantBusinessAuditMapper.EVENT_COLUMNS
        + " FROM platform_business_audit_event WHERE event_id IN "
        + "<foreach collection=\"eventIds\" item=\"id\" open=\"(\" separator=\",\" close=\")\">#{id,jdbcType=BIGINT}</foreach>"
        + " ORDER BY event_id</script>")
    List<PlatformTenantBusinessAuditMapper.StoredRow> onlineEventsForSnapshot(@Param("scope") PlatformCreationArchivePrefetcher.Scope scope,
        @Param("eventIds") List<Long> eventIds);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.tenant.PlatformCreationArchivePrefetcher$Scope@requireIdentitySnapshotEvents(scope,eventIds)\"/>"
        + " SELECT " + PlatformIdentityAuditMapper.EVENT_COLUMNS
        + " FROM platform_identity_audit WHERE event_id IN "
        + "<foreach collection=\"eventIds\" item=\"id\" open=\"(\" separator=\",\" close=\")\">#{id,jdbcType=BIGINT}</foreach>"
        + " ORDER BY event_id</script>")
    List<PlatformIdentityAuditMapper.RecoveryCandidate> onlineIdentityEventsForSnapshot(
        @Param("scope") PlatformCreationArchivePrefetcher.Scope scope, @Param("eventIds") List<Long> eventIds);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.PlatformCreationArchivePrefetcher$Scope@requireObjectPinLock(scope,object)"/>
        SELECT object_id FROM `${checked.archiveObjectTable}`
        WHERE object_id=#{object.objectId,jdbcType=BIGINT} AND object_version=#{object.objectVersion,jdbcType=VARBINARY}
          AND delete_epoch=#{object.deleteEpoch,jdbcType=BIGINT} AND revision=#{object.revision,jdbcType=BIGINT}
          AND status IN ('CONFIRMED','CLEANING','COMPLETE') AND accepting_pins=1 FOR UPDATE
        </script>
        """)
    List<Long> lockObjectForPin(@Param("scope") PlatformCreationArchivePrefetcher.Scope scope,
        @Param("object") ArchiveObject object);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.PlatformCreationArchivePrefetcher$Scope@requirePin(scope,object,pinId,queryKey)"/>
        INSERT INTO `${checked.archivePinTable}`
          (object_id,pin_id,object_version,delete_epoch,query_key,expires_at,revision,completed_at)
        SELECT object_id,#{pinId,jdbcType=VARBINARY},object_version,delete_epoch,#{queryKey,jdbcType=VARBINARY},
               TIMESTAMPADD(MINUTE,15,UTC_TIMESTAMP()),0,NULL
        FROM `${checked.archiveObjectTable}`
        WHERE object_id=#{object.objectId,jdbcType=BIGINT} AND object_version=#{object.objectVersion,jdbcType=VARBINARY}
          AND delete_epoch=#{object.deleteEpoch,jdbcType=BIGINT} AND revision=#{object.revision,jdbcType=BIGINT}
          AND status IN ('CONFIRMED','CLEANING','COMPLETE') AND accepting_pins=1
        </script>
        """)
    int insertPin(@Param("scope") PlatformCreationArchivePrefetcher.Scope scope,
        @Param("object") ArchiveObject object, @Param("pinId") byte[] pinId, @Param("queryKey") byte[] queryKey);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.PlatformCreationArchivePrefetcher$Scope@requireObjectChunk(scope,object,position)"/>
        SELECT SUBSTRING(o.object_payload,#{position,jdbcType=BIGINT},1048576)
        FROM `${checked.archiveObjectTable}` o
        WHERE o.object_id=#{object.objectId,jdbcType=BIGINT}
          AND o.object_version=#{object.objectVersion,jdbcType=VARBINARY}
          AND o.revision=#{object.revision,jdbcType=BIGINT} AND o.delete_epoch=#{object.deleteEpoch,jdbcType=BIGINT}
          AND OCTET_LENGTH(o.object_payload)=#{object.objectSize,jdbcType=BIGINT}
          AND o.status IN ('CONFIRMED','CLEANING','COMPLETE')
          AND EXISTS (
              SELECT 1 FROM `${checked.archivePinTable}` p
              WHERE p.object_id=o.object_id AND p.object_version=o.object_version AND p.delete_epoch=o.delete_epoch
                AND p.pin_id=#{checked.objectReadPinId,jdbcType=VARBINARY}
                AND p.query_key=#{checked.objectReadQueryKey,jdbcType=VARBINARY}
                AND p.revision=0 AND p.completed_at IS NULL AND p.expires_at&gt;UTC_TIMESTAMP()
          )
        </script>
        """)
    byte[] readObjectChunk(@Param("scope") PlatformCreationArchivePrefetcher.Scope scope,
        @Param("object") ArchiveObject object,@Param("position") long position);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.PlatformCreationArchivePrefetcher$Scope@requirePinCheck(scope,object,pinId)"/>
        SELECT object_version AS objectVersion, delete_epoch AS deleteEpoch, query_key AS queryKey, revision
        FROM `${checked.archivePinTable}` WHERE object_id=#{object.objectId,jdbcType=BIGINT}
          AND pin_id=#{pinId,jdbcType=VARBINARY} AND completed_at IS NULL AND expires_at&gt;UTC_TIMESTAMP()
        </script>
        """)
    List<Pin> activePin(@Param("scope") PlatformCreationArchivePrefetcher.Scope scope,
        @Param("object") ArchiveObject object, @Param("pinId") byte[] pinId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.PlatformCreationArchivePrefetcher$Scope@requirePinCompletion(scope,object,pinId)"/>
        UPDATE `${checked.archivePinTable}` SET completed_at=UTC_TIMESTAMP(),revision=revision+1
        WHERE object_id=#{object.objectId,jdbcType=BIGINT} AND pin_id=#{pinId,jdbcType=VARBINARY}
          AND object_version=#{object.objectVersion,jdbcType=VARBINARY} AND delete_epoch=#{object.deleteEpoch,jdbcType=BIGINT}
          AND revision=0 AND completed_at IS NULL AND expires_at&gt;UTC_TIMESTAMP()
        </script>
        """)
    int completePin(@Param("scope") PlatformCreationArchivePrefetcher.Scope scope,
        @Param("object") ArchiveObject object, @Param("pinId") byte[] pinId);
}
