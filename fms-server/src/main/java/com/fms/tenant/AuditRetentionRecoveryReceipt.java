package com.fms.tenant;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/** DB-12与BE-08共用同批隔离恢复收据的事实校验。 */
final class AuditRetentionRecoveryReceipt {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final HexFormat HEX = HexFormat.of();
    private static final String RECEIPT_FAILURE = "归档隔离恢复收据不完整或与当前批次不一致";

    private AuditRetentionRecoveryReceipt() { }

    record Endpoint(String environmentId, String instanceId, String databaseId, String databaseVersion,
        String buildSha256, String structureSha256) {
        Endpoint {
            requireText(environmentId, instanceId, databaseId, databaseVersion);
            buildSha256 = canonicalHash(buildSha256);
            structureSha256 = canonicalHash(structureSha256);
        }
    }

    /** 由固定调用方从独立可信事实建立，包含已核实的隔离、只读实查和恢复权限证据。 */
    record ExpectedRun(String runId, String requestKey, String approvalId, String approvalSha256,
        String recoveryPoint, Endpoint source, Endpoint target, String producerIdentity, String executorIdentity,
        String isolationEvidenceSha256, String permissionEvidenceSha256, Instant startedAt, Instant completedAt,
        String result, String evidenceSha256) {
        ExpectedRun {
            requireText(runId, requestKey, approvalId, recoveryPoint, producerIdentity, executorIdentity);
            approvalSha256 = canonicalHash(approvalSha256);
            isolationEvidenceSha256 = canonicalHash(isolationEvidenceSha256);
            permissionEvidenceSha256 = canonicalHash(permissionEvidenceSha256);
            evidenceSha256 = canonicalHash(evidenceSha256);
            if (source == null || target == null || source.instanceId().equalsIgnoreCase(target.instanceId())
                || !source.databaseVersion().equals(target.databaseVersion())
                || !source.buildSha256().equals(target.buildSha256())
                || !source.structureSha256().equals(target.structureSha256())
                || startedAt == null || completedAt == null || completedAt.isBefore(startedAt)
                || !("SUCCESS".equals(result) || "FAILED".equals(result))) throw refused();
        }
    }

    record ExecutionTimes(Instant startedAt, Instant completedAt) { }

    enum FailureStage { TARGET_TX_ROLLED_BACK, TARGET_READBACK_REJECTED }

    /** 只选择后续校验路径；可信结果须核对受保护原字节和完整重建的收据。 */
    static FailureStage failedStage(byte[] protectedReceipt) {
        return failedStage(readDocument(protectedReceipt));
    }

    private static FailureStage failedStage(JsonNode document) {
        if (!document.path("formatVersion").isInt() || document.path("formatVersion").intValue() != 1) throw refused();
        String result = document.path("result").textValue();
        if ("SUCCESS".equals(result) && !document.has("failureStage") && document.path("readback").isObject()) return null;
        if (!"FAILED".equals(result) || !document.path("readback").isNull()) throw refused();
        String stage = document.path("failureStage").textValue();
        for (var candidate : FailureStage.values()) {
            if (candidate.name().equals(stage)) return candidate;
        }
        throw refused();
    }

    /** 从已钉住的发布收据恢复原时刻，其余事实由调用方从批准记录和两库重新取得。 */
    static ExecutionTimes executionTimes(byte[] protectedReceipt) {
        return executionTimes(readDocument(protectedReceipt));
    }

    private static ExecutionTimes executionTimes(JsonNode document) {
        if (!document.isObject()) throw refused();
        String started = document.path("startedAt").textValue();
        String completed = document.path("completedAt").textValue();
        if (started == null || completed == null) throw refused();
        try {
            return new ExecutionTimes(Instant.parse(started), Instant.parse(completed));
        } catch (java.time.format.DateTimeParseException failure) {
            throw refused();
        }
    }

    static final class Verified {
        private final ExpectedRun run;
        private final String receiptSha256;
        private final byte[] batchSnapshot;

        private Verified(ExpectedRun run, String receiptSha256, byte[] batchSnapshot) {
            requireSuccess(run);
            this.run = run;
            this.receiptSha256 = receiptSha256;
            this.batchSnapshot = batchSnapshot;
        }

        ExpectedRun run() { return run; }
        String runId() { return run.runId(); }
        String receiptSha256() { return receiptSha256; }
        String evidenceSha256() { return run.evidenceSha256(); }
        Instant completedAt() { return run.completedAt(); }

        /** 确认事务还须复核介质句柄、逐对象清单和当前操作权限。 */
        void requireCurrent(PlatformCreationArchiveMapper.Batch current) {
            if (!MessageDigest.isEqual(batchSnapshot, snapshot(current))) throw refused();
        }
    }

    /** receiptBytes、摘要及介质发布人来自同一个已核句柄，两个批次及副本分别来自实际源库和恢复目标。 */
    static Verified verify(byte[] receiptBytes, String receiptSha256, String publisherIdentity, ExpectedRun run,
        PlatformCreationArchiveMapper.Batch batch, PlatformCreationArchiveMapper.Batch restoredBatch,
        PlatformCreationArchivePrefetcher.SourceTable source, long ownerId,
        List<PlatformAuditIdentityComparison.ArchiveObjectCopy> sourceCopies,
        List<PlatformAuditIdentityComparison.ArchiveObjectCopy> restoredCopies) {
        requireSuccess(run);
        String receiptHash = canonicalHash(receiptSha256);
        var document = verifiedDocument(receiptBytes, receiptHash);
        var checked = checkReceipt(publisherIdentity, run, batch, restoredBatch, source, ownerId, sourceCopies, restoredCopies);
        if (!checked.document().equals(document)) throw refused();
        return new Verified(run, receiptHash, checked.batchSnapshot());
    }

    /** 失败事实仅供失败审计；入账前重核原收据和仍待确认的源批次。 */
    static final class VerifiedRestoreFailure extends IllegalStateException {
        private final ExpectedRun run;
        private final FailureStage failureStage;
        private final String receiptSha256;
        private final byte[] batchSnapshot;

        private VerifiedRestoreFailure(ExpectedRun run, FailureStage failureStage, String receiptSha256, byte[] batchSnapshot) {
            super("已核实同批归档隔离恢复失败收据");
            this.run = run;
            this.failureStage = failureStage;
            this.receiptSha256 = receiptSha256;
            this.batchSnapshot = batchSnapshot;
        }

        ExpectedRun run() { return run; }
        FailureStage failureStage() { return failureStage; }
        String receiptSha256() { return receiptSha256; }

        void requireCurrent(PlatformCreationArchiveMapper.Batch current) {
            if (!MessageDigest.isEqual(batchSnapshot, snapshot(current))) throw refused();
        }

        void requireCurrent(AuditRetentionProtectedRecords.RecordHandle handle) {
            if (handle == null) throw refused();
            handle.verifyCurrent();
            if (!run.producerIdentity().equals(handle.publisherSid())
                || !MessageDigest.isEqual(HEX.parseHex(receiptSha256), PlatformAuditIdentityComparison.sha256().digest(handle.bytes())))
                throw refused();
        }
    }

    /** 首次确认重读源批次；隔离恢复结果由固定 DB-12 发布句柄见证。 */
    static Verified verifyPublished(String runId, AuditRetentionProtectedRecords.RecordHandle handle, Endpoint actualSource,
        PlatformCreationArchiveMapper.Batch batch, PlatformCreationArchivePrefetcher.SourceTable source, long ownerId,
        List<PlatformAuditIdentityComparison.ArchiveObjectCopy> sourceCopies) {
        if (handle == null || source == null || ownerId <= 0 || sourceCopies == null)
            throw new IllegalStateException(RECEIPT_FAILURE);
        handle.verifyCurrent();
        byte[] bytes = handle.bytes();
        JsonNode document = readDocument(bytes);
        FailureStage stage = failedStage(document);
        byte[] batchSnapshot = snapshot(batch);
        var copies = List.copyOf(sourceCopies);
        var original = PlatformCreationArchiveVerification.verifyBatchCopy(batch, source, ownerId, copies);
        var times = executionTimes(document);
        var target = document.path("target");
        var recoveredAt = new Endpoint(target.path("environmentId").textValue(), target.path("instanceId").textValue(),
            target.path("databaseId").textValue(), target.path("databaseVersion").textValue(),
            target.path("buildSha256").textValue(), target.path("structureSha256").textValue());
        String requestKey = document.path("requestKey").textValue();
        String approvalId = document.path("approvalId").textValue();
        if (requestKey == null || !requestKey.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")
            || approvalId == null || !approvalId.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")) throw refused();
        var run = new ExpectedRun(runId, requestKey, approvalId, document.path("approvalSha256").textValue(),
            recoveryPoint(original), actualSource, recoveredAt, handle.publisherSid(), document.path("executorIdentity").textValue(),
            document.path("isolationEvidenceSha256").textValue(), document.path("permissionEvidenceSha256").textValue(),
            times.startedAt(), times.completedAt(), document.path("result").textValue(), document.path("evidenceSha256").textValue());
        ObjectNode currentArchive = archive(original, copies);
        ObjectNode expected = stage == null ? receiptDocument(run, batch, original, currentArchive, currentArchive)
            : failedDocument(run, stage, batch, original, currentArchive);
        if (!expected.equals(document)) throw refused();
        String receiptHash = HEX.formatHex(PlatformAuditIdentityComparison.sha256().digest(bytes));
        if (stage != null) throw new VerifiedRestoreFailure(run, stage, receiptHash, batchSnapshot);
        return new Verified(run, receiptHash, batchSnapshot);
    }

    private static JsonNode verifiedDocument(byte[] receiptBytes, String receiptHash) {
        if (receiptBytes == null || receiptBytes.length == 0) throw refused();
        byte[] bytes = receiptBytes.clone();
        if (!MessageDigest.isEqual(HEX.parseHex(receiptHash), PlatformAuditIdentityComparison.sha256().digest(bytes)))
            throw refused();
        return readDocument(bytes);
    }

    private static JsonNode readDocument(byte[] bytes) {
        if (bytes == null || bytes.length == 0) throw refused();
        try {
            String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            JsonNode document = JSON.readTree(json);
            if (document == null) throw refused();
            return document;
        } catch (IOException failure) {
            throw refused();
        }
    }

    /** 固定恢复入口取得独立授权和实际两库反读后，生成版本1成功收据的UTF-8原字节。 */
    static byte[] encodeSuccessful(String publisherIdentity, ExpectedRun run,
        PlatformCreationArchiveMapper.Batch sourceBatch, PlatformCreationArchiveMapper.Batch restoredBatch,
        PlatformCreationArchivePrefetcher.SourceTable source, long ownerId,
        List<PlatformAuditIdentityComparison.ArchiveObjectCopy> sourceCopies,
        List<PlatformAuditIdentityComparison.ArchiveObjectCopy> restoredCopies) {
        requireSuccess(run);
        var checked = checkReceipt(publisherIdentity, run, sourceBatch, restoredBatch, source, ownerId, sourceCopies, restoredCopies);
        return encode(checked.document());
    }

    static byte[] encodeFailed(String publisherIdentity, ExpectedRun run, FailureStage failureStage,
        PlatformCreationArchiveMapper.Batch sourceBatch, PlatformCreationArchivePrefetcher.SourceTable source,
        long ownerId, List<PlatformAuditIdentityComparison.ArchiveObjectCopy> sourceCopies) {
        return encode(failedDocument(publisherIdentity, run, failureStage, sourceBatch, source, ownerId, sourceCopies));
    }

    static void verifyFailed(byte[] receiptBytes, String receiptSha256, String publisherIdentity, ExpectedRun run,
        FailureStage failureStage, PlatformCreationArchiveMapper.Batch sourceBatch,
        PlatformCreationArchivePrefetcher.SourceTable source, long ownerId,
        List<PlatformAuditIdentityComparison.ArchiveObjectCopy> sourceCopies) {
        var document = verifiedDocument(receiptBytes, canonicalHash(receiptSha256));
        var expected = failedDocument(publisherIdentity, run, failureStage, sourceBatch, source, ownerId, sourceCopies);
        if (!expected.equals(document)) throw refused();
    }

    private static ObjectNode failedDocument(String publisherIdentity, ExpectedRun run, FailureStage failureStage,
        PlatformCreationArchiveMapper.Batch sourceBatch, PlatformCreationArchivePrefetcher.SourceTable source,
        long ownerId, List<PlatformAuditIdentityComparison.ArchiveObjectCopy> sourceCopies) {
        if (run == null || !"FAILED".equals(run.result()) || failureStage == null || source == null || ownerId <= 0
            || sourceCopies == null || !run.producerIdentity().equals(publisherIdentity)) throw refused();
        requireVerifiedBatch(sourceBatch);
        var copies = List.copyOf(sourceCopies);
        var original = PlatformCreationArchiveVerification.verifyBatchCopy(sourceBatch, source, ownerId, copies);
        if (!run.recoveryPoint().equals(recoveryPoint(original))) throw refused();
        return failedDocument(run, failureStage, sourceBatch, original, archive(original, copies));
    }

    private static ObjectNode failedDocument(ExpectedRun run, FailureStage failureStage,
        PlatformCreationArchiveMapper.Batch sourceBatch, PlatformCreationArchiveVerification.VerifiedBatchCopy original,
        ObjectNode currentArchive) {
        return receiptDocument(run, sourceBatch, original, currentArchive, null)
            .put("failureStage", failureStage.name());
    }

    private static byte[] encode(ObjectNode document) {
        try {
            return JSON.writeValueAsBytes(document);
        } catch (IOException failure) {
            throw new IllegalStateException(RECEIPT_FAILURE);
        }
    }

    private record CheckedReceipt(ObjectNode document, byte[] batchSnapshot) { }

    private static CheckedReceipt checkReceipt(String publisherIdentity, ExpectedRun run,
        PlatformCreationArchiveMapper.Batch sourceBatch, PlatformCreationArchiveMapper.Batch restoredBatch,
        PlatformCreationArchivePrefetcher.SourceTable source, long ownerId,
        List<PlatformAuditIdentityComparison.ArchiveObjectCopy> sourceCopies,
        List<PlatformAuditIdentityComparison.ArchiveObjectCopy> restoredCopies) {
        requireSuccess(run);
        if (source == null || ownerId <= 0 || sourceCopies == null || restoredCopies == null
            || !run.producerIdentity().equals(publisherIdentity)) throw refused();
        byte[] sourceSnapshot = snapshot(sourceBatch);
        if (sourceBatch == restoredBatch || sourceCopies == restoredCopies
            || !MessageDigest.isEqual(sourceSnapshot, snapshot(restoredBatch))) throw refused();
        var originalObjects = List.copyOf(sourceCopies);
        var restoredObjects = List.copyOf(restoredCopies);
        var original = PlatformCreationArchiveVerification.verifyBatchCopy(sourceBatch, source, ownerId, originalObjects);
        var restored = PlatformCreationArchiveVerification.verifyBatchCopy(restoredBatch, source, ownerId, restoredObjects);
        for (int position = 0; position < originalObjects.size(); position++) {
            if (originalObjects.get(position) == restoredObjects.get(position)) throw refused();
        }

        return new CheckedReceipt(receiptDocument(run, sourceBatch, original,
            archive(original, originalObjects), archive(restored, restoredObjects)), sourceSnapshot);
    }

    private static ObjectNode receiptDocument(ExpectedRun run, PlatformCreationArchiveMapper.Batch batch,
        PlatformCreationArchiveVerification.VerifiedBatchCopy original, ObjectNode archive, ObjectNode readback) {
        Instant snapshotAt = PlatformCreationArchiveVerification.retentionSnapshotAt(batch);
        byte[] frozenEvents = PlatformCreationArchiveVerification.frozenEventsSha256(batch);
        if (snapshotAt == null || frozenEvents == null || run.startedAt().isBefore(snapshotAt)) throw refused();
        ObjectNode expected = JSON.createObjectNode();
        expected.put("formatVersion", 1);
        expected.put("runId", run.runId());
        expected.put("requestKey", run.requestKey());
        expected.put("approvalId", run.approvalId());
        expected.put("approvalSha256", run.approvalSha256());
        expected.put("recoveryPoint", run.recoveryPoint());
        expected.set("source", endpoint(run.source()));
        expected.set("target", endpoint(run.target()));
        expected.put("producerIdentity", run.producerIdentity());
        expected.put("executorIdentity", run.executorIdentity());
        expected.put("isolationEvidenceSha256", run.isolationEvidenceSha256());
        expected.put("permissionEvidenceSha256", run.permissionEvidenceSha256());
        expected.put("startedAt", run.startedAt().toString());
        expected.put("completedAt", run.completedAt().toString());
        expected.put("result", run.result());
        expected.put("evidenceSha256", run.evidenceSha256());
        expected.put("sourceDomain", original.sourceDomain());
        expected.put("ownerId", Long.toString(original.ownerId()));
        expected.put("sourceTable", original.sourceTable());
        expected.put("batchId", Long.toString(original.batchId()));
        expected.put("snapshotId", Base64.getEncoder().encodeToString(original.snapshotId()));
        expected.put("snapshotAt", snapshotAt.toString());
        expected.put("attempt", original.attempt());
        expected.put("fence", Long.toString(original.fence()));
        expected.put("revision", Long.toString(original.revision()));
        expected.put("rangeSha256", canonicalHash(original.rangeDigest()));
        expected.put("frozenEventsSha256", HEX.formatHex(frozenEvents));
        expected.set("archive", archive);
        expected.set("readback", readback);
        return expected;
    }

    private static ObjectNode endpoint(Endpoint value) {
        return JSON.createObjectNode()
            .put("environmentId", value.environmentId())
            .put("instanceId", value.instanceId())
            .put("databaseId", value.databaseId())
            .put("databaseVersion", value.databaseVersion())
            .put("buildSha256", value.buildSha256())
            .put("structureSha256", value.structureSha256());
    }

    private static ObjectNode archive(PlatformCreationArchiveVerification.VerifiedBatchCopy proof,
        List<PlatformAuditIdentityComparison.ArchiveObjectCopy> copies) {
        ObjectNode value = JSON.createObjectNode()
            .put("orderedSha256", HEX.formatHex(proof.orderedSha256()))
            .put("objectsSha256", HEX.formatHex(proof.objectsSha256()))
            .put("recordCount", Long.toString(proof.recordCount()))
            .put("objectCount", Long.toString(proof.objectCount()))
            .put("byteCount", Long.toString(proof.byteCount()));
        var objects = value.putArray("objects");
        for (var copy : copies) {
            var object = copy.object();
            objects.addObject()
                .put("objectId", object.objectId().toString())
                .put("ordinal", object.batchObjectOrdinal().toString())
                .put("objectVersion", new String(object.objectVersion(), StandardCharsets.US_ASCII))
                .put("objectSize", object.objectSize().toString())
                .put("objectSha256", HEX.formatHex(object.objectSha256()))
                .put("recordCount", object.recordCount().toString())
                .put("indexSha256", HEX.formatHex(object.indexSha256()));
        }
        return value;
    }

    private static void requireSuccess(ExpectedRun run) {
        if (run == null || !"SUCCESS".equals(run.result())) throw refused();
    }

    private static String recoveryPoint(PlatformCreationArchiveVerification.VerifiedBatchCopy original) {
        return "audit-archive:" + original.batchId() + "/" + Base64.getEncoder().encodeToString(original.snapshotId());
    }

    private static void requireVerifiedBatch(PlatformCreationArchiveMapper.Batch batch) {
        if (batch == null || !"VERIFIED".equals(batch.stage()) || batch.firstConfirmedAt() != null
            || batch.verificationReference() != null || batch.referenceDigest() != null) throw refused();
    }

    private static byte[] snapshot(PlatformCreationArchiveMapper.Batch batch) {
        requireVerifiedBatch(batch);
        var digest = PlatformCreationArchiveVerification.digest();
        PlatformCreationArchiveVerification.batchSnapshot(digest, batch);
        return digest.digest();
    }

    private static void requireText(String... values) {
        for (String value : values) {
            if (value == null || value.isBlank() || !value.strip().equals(value)
                || value.chars().anyMatch(Character::isISOControl)) throw refused();
        }
    }

    private static String canonicalHash(String value) {
        if (value == null || !value.matches("[0-9A-Fa-f]{64}")) throw refused();
        return value.toLowerCase(Locale.ROOT);
    }

    private static InvalidReceipt refused() {
        return new InvalidReceipt();
    }

    static final class InvalidReceipt extends IllegalStateException {
        private InvalidReceipt() { super(RECEIPT_FAILURE); }
    }
}
