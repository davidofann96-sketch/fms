package com.fms.tenant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.audit.TenantAuditEventRow;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/** 固定审计来源的归档清单、索引及对象反读校验。 */
final class PlatformCreationArchiveVerification {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ZoneId RETENTION_ZONE = ZoneId.of("Asia/Shanghai");

    private PlatformCreationArchiveVerification() { }

    record FrozenEventRange(String sourceRange, long recordCount, byte[] orderedSha256) {
        FrozenEventRange { orderedSha256 = orderedSha256.clone(); }
        @Override public byte[] orderedSha256() { return orderedSha256.clone(); }
    }

    /** 将已在可信短事务中读取的精确事件集合编码为批次范围。 */
    static FrozenEventRange freezeEventRange(PlatformCreationArchivePrefetcher.SourceTable table, long ownerId,
        String tenantCode, Instant snapshotAt, List<PlatformAuditIdentityComparison.Event> events) {
        if (table == null || ownerId <= 0 || snapshotAt == null || snapshotAt.toString().length() != 20
            || events == null || events.isEmpty()) throw invalid();
        boolean tenant = table == PlatformCreationArchivePrefetcher.SourceTable.TENANT_EVENT;
        if (tenant) {
            TenantCodeValidator.requireValid(tenantCode);
            if ("system".equalsIgnoreCase(tenantCode)) throw invalid();
        } else if (ownerId != 1 || tenantCode != null) throw invalid();
        var range = JSON.createObjectNode().put("formatVersion", 1).put("sourceDomain", table.auditDomain())
            .put("ownerId", Long.toString(ownerId)).put("sourceTable", table.code()).put("snapshotAt", snapshotAt.toString());
        var eventIds = range.putArray("eventIds");
        MessageDigest ordered = digest();
        MessageDigest facts = digest();
        var seen = new HashSet<Long>();
        PlatformAuditIdentityComparison.Event previous = null;
        for (var event : events) {
            if (event == null || event.createTime() == null || (event.schemaVersion() != null && event.schemaVersion() > 1)
                || !table.auditDomain().equals(event.identity().auditDomain()) || event.identity().ownerId() != ownerId
                || (tenant && (event.tenantFacts() == null || !tenantCode.equals(event.tenantFacts().tenantCode())))
                || (event.identityFacts() != null) != (table == PlatformCreationArchivePrefetcher.SourceTable.IDENTITY)
                || !retentionEligible(event.occurredAtIso(), snapshotAt)
                || !seen.add(event.eventId()) || previous != null && !PlatformAuditIdentityComparison.isAfter(event, previous))
                throw invalid();
            eventIds.add(Long.toString(event.eventId()));
            orderedParts(ordered, table, ownerId, event.eventId());
            pendingEventSnapshot(facts, event);
            previous = event;
        }
        range.put("eventsSha256", HexFormat.of().formatHex(facts.digest()));
        return new FrozenEventRange(range.toString(), eventIds.size(), ordered.digest());
    }

    static boolean retentionEligible(String occurredAtIso, Instant snapshotAt) {
        var eligibleAt = Instant.parse(occurredAtIso).atZone(RETENTION_ZONE).plusMonths(6).toInstant();
        return !eligibleAt.isAfter(snapshotAt);
    }

    static Instant minimumRetentionUntil(Instant firstConfirmedAt) {
        return firstConfirmedAt.atZone(RETENTION_ZONE).plusYears(3).toInstant();
    }

    static Instant retentionSnapshotAt(PlatformCreationArchiveMapper.Batch batch) {
        try {
            JsonNode stamp = JSON.readTree(batch.sourceRange()).path("snapshotAt");
            if (stamp.isMissingNode()) return null;
            String value = stamp.textValue();
            if (value != null && value.length() == 20) {
                Instant parsed = Instant.parse(value);
                if (parsed.toString().equals(value)) return parsed;
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException | java.time.format.DateTimeParseException failure) {
            throw invalid();
        }
        throw invalid();
    }

    static byte[] frozenEventsSha256(PlatformCreationArchiveMapper.Batch batch) {
        try {
            JsonNode digest = JSON.readTree(batch.sourceRange()).path("eventsSha256");
            if (digest.isMissingNode()) return null;
            String value = digest.textValue();
            if (value != null && value.matches("[0-9a-f]{64}")) return HexFormat.of().parseHex(value);
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) { throw invalid(); }
        throw invalid();
    }

    record VerifiedBatchCopy(long batchId, String sourceDomain, long ownerId, String sourceTable,
        byte[] snapshotId, String rangeDigest, byte[] orderedSha256, String stage, int attempt, long fence, long revision,
        long recordCount, long objectCount, long byteCount, byte[] objectsSha256) {
        VerifiedBatchCopy {
            snapshotId = snapshotId.clone();
            orderedSha256 = orderedSha256.clone();
            objectsSha256 = objectsSha256.clone();
        }
        @Override public byte[] snapshotId() { return snapshotId.clone(); }
        @Override public byte[] orderedSha256() { return orderedSha256.clone(); }
        @Override public byte[] objectsSha256() { return objectsSha256.clone(); }
    }

    /** 对已反读的全部对象核对冻结事实，精确绑定后续写入所用的批次前序。 */
    static VerifiedBatchCopy verifyBatchCopy(PlatformCreationArchiveMapper.Batch batch,
        PlatformCreationArchivePrefetcher.SourceTable table, long ownerId,
        List<PlatformAuditIdentityComparison.ArchiveObjectCopy> copies) {
        requirePendingBatch(batch, table, ownerId);
        boolean alreadyVerified = "VERIFIED".equals(batch.stage());
        if ((!alreadyVerified && !"COPYING".equals(batch.stage())) || copies == null || copies.isEmpty()) throw invalid();
        var snapshotAt = retentionSnapshotAt(batch);
        byte[] expectedFacts = frozenEventsSha256(batch);
        if (snapshotAt == null || expectedFacts == null) throw invalid();
        JsonNode eventIds;
        try { eventIds = JSON.readTree(batch.sourceRange()).path("eventIds"); }
        catch (com.fasterxml.jackson.core.JsonProcessingException failure) { throw invalid(); }
        if (!eventIds.isArray() || eventIds.size() != batch.recordCount()) throw invalid();

        MessageDigest ordered = digest();
        MessageDigest facts = digest();
        MessageDigest objects = digest();
        var seenObjects = new HashSet<Long>();
        var seenEvents = new HashSet<Long>();
        PlatformAuditIdentityComparison.Event previous = null;
        long bytes = 0;
        int rows = 0;
        for (int position = 0; position < copies.size(); position++) {
            var copy = copies.get(position);
            var object = copy.object();
            requireObject(object);
            if (!copy.matchesSource(table, ownerId) || !batch.batchId().equals(object.batchId()) || object.batchObjectOrdinal() != position
                || !seenObjects.add(object.objectId()) || copy.events().isEmpty()
                || copy.events().size() != object.recordCount()) throw invalid();
            for (var event : copy.events()) {
                if (rows >= eventIds.size() || !Long.toString(event.eventId()).equals(eventIds.path(rows).textValue())
                    || !retentionEligible(event.occurredAtIso(), snapshotAt)
                    || !seenEvents.add(event.eventId()) || previous != null && !PlatformAuditIdentityComparison.isAfter(event, previous))
                    throw invalid();
                orderedParts(ordered, table, ownerId, event.eventId());
                pendingEventSnapshot(facts, event);
                previous = event;
                rows++;
            }
            objectParts(objects, object);
            bytes = Math.addExact(bytes, object.objectSize());
        }
        byte[] objectsSha256 = objects.digest();
        long objectCount = copies.size();
        if (rows != eventIds.size() || !MessageDigest.isEqual(ordered.digest(), batch.orderedSha256())
            || !MessageDigest.isEqual(facts.digest(), expectedFacts)
            || alreadyVerified && (!Long.valueOf(objectCount).equals(batch.objectCount()) || !Long.valueOf(bytes).equals(batch.byteCount())
                || !MessageDigest.isEqual(objectsSha256, batch.objectsSha256()))) throw invalid();
        return new VerifiedBatchCopy(batch.batchId(), batch.sourceDomain(), batch.ownerId(), batch.sourceTable(), batch.snapshotId(),
            batch.rangeDigest(), batch.orderedSha256(), batch.stage(), batch.attempt(), batch.fence(), batch.revision(), rows, objectCount, bytes,
            objectsSha256);
    }

    static PlatformAuditIdentityComparison.Event readCandidate(PlatformCreationArchiveMapper.Batch batch,
        PlatformCreationArchiveMapper.ArchiveObject object, PlatformCreationArchiveMapper.IndexRow candidate,
        PlatformCreationArchivePrefetcher.SourceTable table, String tenantCode,
        java.io.InputStream input) {
        if (batch == null || object == null || candidate == null || input == null) throw invalid();
        MessageDigest indexDigest = digest();
        PlatformAuditIdentityComparison.Event[] selected = new PlatformAuditIdentityComparison.Event[1];
        PlatformAuditIdentityComparison.readVerifiedObject(input, batch.batchId(), object.objectId(), object.recordCount(),
            object.objectSize(), object.objectSha256(), table, batch.ownerId(), (ordinal, event) -> {
            if (event.tenantFacts() != null && !event.tenantFacts().tenantCode().equals(tenantCode)) throw invalid();
            var index = indexRow(table, batch.ownerId(), batch.batchId(), object.objectId(), object.batchObjectOrdinal(),
                object.objectVersion(), ordinal, event);
            indexParts(indexDigest, index);
            if (event.eventId() == candidate.eventId()) {
                if (selected[0] != null) throw invalid();
                requireMatchingIndex(batch.batchId(), object, candidate, event, ordinal);
                selected[0] = event;
            }
        });
        if (selected[0] == null || !MessageDigest.isEqual(indexDigest.digest(), object.indexSha256())) throw invalid();
        assert selected[0].eventId() == candidate.eventId() : "候选对象事件身份不一致";
        return selected[0];
    }

    static PlatformCreationArchiveMapper.IndexRow indexRow(PlatformCreationArchivePrefetcher.SourceTable table,
        long ownerId, long batchId, long objectId, long batchObjectOrdinal, byte[] objectVersion, long ordinal,
        PlatformAuditIdentityComparison.Event event) {
        var identity = event.identity();
        return new PlatformCreationArchiveMapper.IndexRow(table.auditDomain(), ownerId, table.code(),
            event.eventId(), batchId, objectId, objectVersion.clone(), ordinal,
            event.occurredAtIso(), event.moduleCode(), event.actionType(), event.operatorUserId(),
            identity.namespace(), identity.eventKey(), identity.subeventPresent(), identity.subeventKey(), identity.hash(),
            0L, 1, 1, batchObjectOrdinal);
    }

    static void requireBatch(PlatformCreationArchiveMapper.Batch batch, PlatformCreationArchivePrefetcher.SourceTable table, long ownerId) {
        if (batch == null || batch.batchId() == null || batch.batchId() <= 0 || batch.snapshotId() == null
            || batch.snapshotId().length == 0 || !Integer.valueOf(1).equals(batch.schemaVersion())
            || !confirmedBatch(batch) || batch.attempt() == null || batch.attempt() <= 0
            || batch.fence() == null || batch.fence() < 0 || batch.recordCount() == null || batch.recordCount() < 0
            || batch.objectCount() == null || batch.objectCount() < 0 || batch.byteCount() == null || batch.byteCount() < 0
            || !hash(batch.orderedSha256()) || !hash(batch.objectsSha256()) || batch.firstConfirmedAt() == null
            || batch.revision() == null || batch.revision() < 0) throw invalid();
        requireRangeHeader(batch, table, ownerId);
        requireVerifiedReference(batch, table, ownerId);
    }

    static void requirePendingBatch(PlatformCreationArchiveMapper.Batch batch, PlatformCreationArchivePrefetcher.SourceTable table, long ownerId) {
        if (batch == null || batch.batchId() == null || batch.batchId() <= 0 || batch.snapshotId() == null
            || batch.snapshotId().length == 0 || !Integer.valueOf(1).equals(batch.schemaVersion())
            || batch.attempt() == null || batch.attempt() <= 0 || batch.fence() == null || batch.fence() < 0
            || batch.recordCount() == null || batch.recordCount() < 0 || !hash(batch.orderedSha256())
            || batch.firstConfirmedAt() != null || batch.revision() == null || batch.revision() < 0
            || !("PREPARING".equals(batch.stage()) || "COPYING".equals(batch.stage()) || "VERIFIED".equals(batch.stage())
                || "FAILED".equals(batch.stage()) || "UNKNOWN".equals(batch.stage()))) throw invalid();
        requireRangeHeader(batch, table, ownerId);
    }

    private static void requireRangeHeader(PlatformCreationArchiveMapper.Batch batch, PlatformCreationArchivePrefetcher.SourceTable table,
        long ownerId) {
        if (!table.auditDomain().equals(batch.sourceDomain()) || !Long.valueOf(ownerId).equals(batch.ownerId())
            || !table.code().equals(batch.sourceTable()) || batch.rangeCount() == null
            || !batch.rangeCount().equals(batch.recordCount()) || batch.rangeDigest() == null
            || !batch.rangeDigest().matches("[0-9A-Fa-f]{64}")) throw invalid();
        requireNonemptyObject(batch.sourceRange());
        try {
            JsonNode range = JSON.readTree(batch.sourceRange());
            if (!range.path("formatVersion").isInt() || range.path("formatVersion").intValue() != 1
                || !table.auditDomain().equals(range.path("sourceDomain").textValue())
                || !Long.toString(ownerId).equals(range.path("ownerId").textValue())
                || !table.code().equals(range.path("sourceTable").textValue())) throw invalid();
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) { throw invalid(); }
    }

    private static void requireVerifiedReference(PlatformCreationArchiveMapper.Batch batch, PlatformCreationArchivePrefetcher.SourceTable table,
        long ownerId) {
        if (batch.referenceDigest() == null || !batch.referenceDigest().matches("[0-9A-Fa-f]{64}")) throw invalid();
        requireNonemptyObject(batch.verificationReference());
        try {
            Instant firstConfirmedAt = LocalDateTime.parse(batch.firstConfirmedAt()).toInstant(ZoneOffset.UTC);
            JsonNode ref = JSON.readTree(batch.verificationReference());
            var snapshotAt = retentionSnapshotAt(batch);
            if (snapshotAt != null && (firstConfirmedAt.isBefore(snapshotAt) || firstConfirmedAt.getNano() != 0
                || !minimumRetentionUntil(firstConfirmedAt).toString().equals(ref.path("minimumRetentionUntil").textValue()))) throw invalid();
            String confirmedRevision = ref.path("confirmedRevision").textValue();
            if (confirmedRevision == null || !confirmedRevision.matches("0|[1-9][0-9]*")
                || Long.parseLong(confirmedRevision) > batch.revision()) throw invalid();
            if (!ref.path("formatVersion").isInt() || ref.path("formatVersion").intValue() != 1
                || !table.auditDomain().equals(ref.path("sourceDomain").textValue())
                || !Long.toString(ownerId).equals(ref.path("ownerId").textValue())
                || !table.code().equals(ref.path("sourceTable").textValue())
                || !batch.batchId().toString().equals(ref.path("batchId").textValue())
                || !Base64.getEncoder().encodeToString(batch.snapshotId()).equals(ref.path("snapshotId").textValue())
                || !Base64.getEncoder().encodeToString(batch.orderedSha256()).equals(ref.path("orderedSha256").textValue())
                || !Base64.getEncoder().encodeToString(batch.objectsSha256()).equals(ref.path("objectsSha256").textValue())
                || !batch.recordCount().toString().equals(ref.path("recordCount").textValue())
                || !batch.objectCount().toString().equals(ref.path("objectCount").textValue())
                || !batch.byteCount().toString().equals(ref.path("byteCount").textValue())
                || !ref.path("evidenceReference").isTextual() || ref.path("evidenceReference").textValue().isBlank()) {
                throw invalid();
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException | java.time.format.DateTimeParseException | NumberFormatException failure) {
            throw invalid();
        }
    }

    static void requireObject(PlatformCreationArchiveMapper.ArchiveObject object) {
        if (object == null || object.objectId() == null || object.objectId() <= 0 || object.batchId() == null
            || object.batchId() <= 0 || object.batchObjectOrdinal() == null || object.batchObjectOrdinal() < 0
            || object.objectSize() == null || object.objectSize() < 0 || object.recordCount() == null
            || object.recordCount() < 0 || !hash(object.objectSha256()) || !hash(object.indexSha256())
            || !knownStage(object.status()) || object.revision() == null || object.revision() < 0
            || object.deleteEpoch() == null || object.deleteEpoch() < 0
            || !(Integer.valueOf(0).equals(object.acceptingPins()) || Integer.valueOf(1).equals(object.acceptingPins()))) {
            throw invalid();
        }
        byte[] expectedVersion = ascii("sha256:" + HexFormat.of().formatHex(object.objectSha256()));
        if (!Arrays.equals(expectedVersion, object.objectVersion())) throw invalid();
    }

    static void requireReadableObject(PlatformCreationArchiveMapper.ArchiveObject object) {
        requireObject(object);
        if (!confirmedStage(object.status()) || !Integer.valueOf(1).equals(object.acceptingPins())) throw invalid();
    }

    static void requireMatchingIndex(long batchId,
        PlatformCreationArchiveMapper.ArchiveObject object, PlatformCreationArchiveMapper.IndexRow index,
        PlatformAuditIdentityComparison.Event event, long ordinal) {
        var identity = event.identity();
        if (!Long.valueOf(batchId).equals(index.batchId()) || !Objects.equals(index.objectId(), object.objectId())
            || !Arrays.equals(index.objectVersion(), object.objectVersion()) || index.objectOrdinal() != ordinal
            || index.eventId() != event.eventId() || !Objects.equals(index.occurredAtIso(), event.occurredAtIso())
            || !Objects.equals(index.moduleCode(), event.moduleCode()) || !Objects.equals(index.actionType(), event.actionType())
            || !Objects.equals(index.operatorUserId(), event.operatorUserId())
            || !Arrays.equals(index.sourceNamespace(), identity.namespace())
            || !Arrays.equals(index.sourceEventKey(), identity.eventKey())
            || !Objects.equals(index.sourceSubeventPresent(), identity.subeventPresent())
            || !Arrays.equals(index.sourceSubeventKey(), identity.subeventKey())
            || !Arrays.equals(index.sourceIdentityHash(), identity.hash())) throw invalid();
    }

    static void objectParts(MessageDigest digest, PlatformCreationArchiveMapper.ArchiveObject object) {
        part(digest, decimal(object.objectId()));
        part(digest, decimal(object.batchObjectOrdinal()));
        part(digest, object.objectVersion());
        part(digest, decimal(object.objectSize()));
        part(digest, object.objectSha256());
        part(digest, decimal(object.recordCount()));
        part(digest, object.indexSha256());
    }

    static void indexParts(MessageDigest digest, PlatformCreationArchiveMapper.IndexRow index) {
        part(digest, utf8(index.sourceDomain()));
        part(digest, decimal(index.ownerId()));
        part(digest, utf8(index.sourceTable()));
        part(digest, decimal(index.eventId()));
        part(digest, decimal(index.objectOrdinal()));
        part(digest, utf8(index.occurredAtIso()));
        part(digest, utf8(index.moduleCode()));
        part(digest, utf8(index.actionType()));
        part(digest, decimal(index.operatorUserId()));
        part(digest, index.sourceNamespace());
        part(digest, index.sourceEventKey());
        part(digest, decimal(index.sourceSubeventPresent()));
        part(digest, index.sourceSubeventKey());
        part(digest, index.sourceIdentityHash());
    }

    static void orderedParts(MessageDigest digest, PlatformCreationArchivePrefetcher.SourceTable table, long ownerId, long eventId) {
        part(digest, ascii(table.auditDomain()));
        part(digest, decimal(ownerId));
        part(digest, ascii(table.code()));
        part(digest, decimal(eventId));
    }

    static void batchSnapshot(MessageDigest digest, PlatformCreationArchiveMapper.Batch b) {
        part(digest, ascii("batch"));
        part(digest, decimal(b.batchId())); part(digest, utf8(b.sourceDomain())); part(digest, decimal(b.ownerId()));
        part(digest, utf8(b.sourceTable())); part(digest, b.snapshotId()); part(digest, utf8(b.sourceRange()));
        part(digest, decimal(b.schemaVersion())); part(digest, utf8(b.stage())); part(digest, decimal(b.attempt()));
        part(digest, decimal(b.fence())); part(digest, decimal(b.recordCount())); part(digest, decimal(b.objectCount()));
        part(digest, decimal(b.byteCount())); part(digest, b.orderedSha256()); part(digest, b.objectsSha256());
        part(digest, utf8(b.verificationReference())); part(digest, utf8(b.firstConfirmedAt())); part(digest, decimal(b.revision()));
        part(digest, decimal(b.rangeCount())); part(digest, utf8(b.rangeDigest())); part(digest, utf8(b.referenceDigest()));
    }

    static void objectSnapshot(MessageDigest digest, PlatformCreationArchiveMapper.ArchiveObject o) {
        part(digest, ascii("object"));
        part(digest, decimal(o.objectId())); part(digest, decimal(o.batchId())); part(digest, decimal(o.batchObjectOrdinal()));
        part(digest, o.objectVersion()); part(digest, decimal(o.objectSize())); part(digest, o.objectSha256());
        part(digest, decimal(o.recordCount())); part(digest, o.indexSha256()); part(digest, utf8(o.status()));
        part(digest, decimal(o.revision())); part(digest, decimal(o.deleteEpoch())); part(digest, decimal(o.acceptingPins()));
    }

    static void indexSnapshot(MessageDigest digest, PlatformCreationArchiveMapper.IndexRow i) {
        part(digest, ascii("index"));
        indexParts(digest, i);
        part(digest, decimal(i.batchId())); part(digest, decimal(i.objectId())); part(digest, i.objectVersion());
        part(digest, decimal(i.revision())); part(digest, decimal(i.inRange())); part(digest, decimal(i.matchesOnline()));
        part(digest, decimal(i.batchObjectOrdinal()));
    }

    static void pendingEventSnapshot(MessageDigest digest, PlatformAuditIdentityComparison.Event e) {
        part(digest, ascii("online"));
        part(digest, decimal(e.eventId())); part(digest, decimal(e.schemaVersion())); part(digest, utf8(e.actorKind()));
        part(digest, decimal(e.operatorUserId())); part(digest, e.operatorUsername()); part(digest, utf8(e.operatorRealName()));
        part(digest, utf8(e.clientIp())); part(digest, utf8(e.moduleCode())); part(digest, utf8(e.actionType()));
        part(digest, utf8(e.targetType())); part(digest, e.targetCode()); part(digest, utf8(e.resultCode()));
        part(digest, utf8(e.changeSummary())); part(digest, utf8(e.beforeState().toString()));
        part(digest, utf8(e.afterState().toString())); part(digest, e.traceId()); part(digest, utf8(e.occurredAtIso()));
        part(digest, utf8(e.createTime() == null ? null : e.createTime().toString()));
        part(digest, e.identity().namespace()); part(digest, e.identity().eventKey());
        part(digest, decimal(e.identity().subeventPresent())); part(digest, e.identity().subeventKey());
        part(digest, e.identity().hash());
        if (e.identityFacts() != null) {
            part(digest, decimal(e.identityFacts().subjectUserId()));
            part(digest, e.identityFacts().subjectUsername());
            part(digest, e.identityFacts().attemptedUsername());
        }
        if (e.tenantFacts() != null) {
            part(digest, utf8(e.tenantFacts().tenantCode())); part(digest, utf8(e.tenantFacts().tenantName()));
            part(digest, decimal(e.tenantFacts().crossTenant())); part(digest, utf8(e.tenantFacts().sourceTenantCode()));
        }
    }

    static MessageDigest digest() {
        MessageDigest digest = PlatformAuditIdentityComparison.sha256();
        digest.update((byte) 1);
        return digest;
    }

    private static void part(MessageDigest digest, byte[] value) { PlatformAuditIdentityComparison.part(digest, value); }
    private static byte[] decimal(Number value) { return value == null ? null : ascii(value.toString()); }
    private static byte[] ascii(String value) { return value.getBytes(StandardCharsets.US_ASCII); }
    private static byte[] utf8(String value) {
        if (value == null) return null;
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(value)) throw invalid();
        return value.getBytes(StandardCharsets.UTF_8);
    }
    private static boolean hash(byte[] value) { return value != null && value.length == 32; }
    private static boolean confirmedStage(String value) {
        return "CONFIRMED".equals(value) || "CLEANING".equals(value) || "COMPLETE".equals(value);
    }
    private static boolean knownStage(String value) {
        return confirmedStage(value) || "PREPARING".equals(value) || "COPYING".equals(value)
            || "VERIFIED".equals(value) || "FAILED".equals(value) || "UNKNOWN".equals(value);
    }
    static boolean confirmedBatch(PlatformCreationArchiveMapper.Batch batch) {
        return batch != null && batch.firstConfirmedAt() != null
            && (confirmedStage(batch.stage()) || "FAILED".equals(batch.stage()) || "UNKNOWN".equals(batch.stage()));
    }

    private static void requireNonemptyObject(String value) {
        try {
            TenantAuditEventRow.requireJsonObject(value);
        } catch (IllegalArgumentException failure) {
            throw new InvalidArchiveEvidence(failure.getMessage());
        }
        try {
            JsonNode node = JSON.readTree(value);
            if (node == null || node.isEmpty()) throw invalid();
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) { throw invalid(); }
    }

    private static InvalidArchiveEvidence invalid() {
        return new InvalidArchiveEvidence("审计归档清单、索引或对象不可核实");
    }

    static final class InvalidArchiveEvidence extends IllegalStateException {
        private InvalidArchiveEvidence(String message) { super(message); }
    }
}
