package com.fms.tenant;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fms.audit.TenantAuditEventRow;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** 固定留存维护审计，使用已持有审计锚的维护事务。 */
final class AuditRetentionConfirmationAudit {
    private static final String MODULE = "15";
    private static final String ACTION = "AUDIT_RETENTION_CONFIRM";
    private static final String RESTORE_ACTION = "AUDIT_RETENTION_RESTORE";
    private static final String TARGET = "audit_archive_batch";
    private static final String SUMMARY = "审计归档首次确认";
    private static final String EXECUTOR = "SYSTEM_TASK";
    private static final byte[] NAMESPACE = "audit.retention.confirmation.v1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ROLLBACK_NAMESPACE = "audit.retention.rollback.v1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] FAILURE_NAMESPACE = "audit.retention.failure.v1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] DELETION_NAMESPACE =
        "tenant.lifecycle.deletion-authorization.v1".getBytes(StandardCharsets.US_ASCII);
    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .build();

    private AuditRetentionConfirmationAudit() { }

    enum FailureReason { TX_ROLLED_BACK, ARCHIVE_READBACK_REJECTED, RECOVERY_RECEIPT_REJECTED }

    private record Event(String action, String batchId, String result, String summary, String time,
        String before, String after, byte[] namespace, byte[] key, byte[] hash) { }

    static final class FailureAudit {
        private final PlatformCreationArchivePrefetcher.SourceTable source;
        private final String tenantCode;
        private final long ownerId;
        private final long batchId;
        private final AuditRetentionApproval.Action action;
        private final String approvalSha256;
        private final Event event;

        private FailureAudit(PlatformCreationArchivePrefetcher.SourceTable source, String tenantCode, long ownerId,
            long batchId, AuditRetentionApproval.Action action, String approvalSha256, Event event) {
            this.source = source;
            this.tenantCode = tenantCode;
            this.ownerId = ownerId;
            this.batchId = batchId;
            this.action = action;
            this.approvalSha256 = approvalSha256;
            this.event = event;
        }

        byte[] namespace() { return event.namespace().clone(); }
        byte[] key() { return event.key().clone(); }
        byte[] hash() { return event.hash().clone(); }

        private boolean tenant() {
            return source == PlatformCreationArchivePrefetcher.SourceTable.TENANT_EVENT;
        }

        private void requireApproval(AuditRetentionApproval approval) {
            approval.requireScope(batchId, source.auditDomain(), ownerId, source.code(), tenantCode);
            approval.requireAction(action);
        }

        void requireArchived(PlatformAuditIdentityComparison.Event archived) throws Exception {
            requireStoredEvent(source, ownerId, tenantCode, event, archived);
        }
    }

    static void append(Connection writer, PlatformCreationArchivePrefetcher.SourceTable source, String prefix,
        String tenantCode, AuditRetentionApproval approval, PlatformCreationArchiveMapper.Batch batch,
        String beforeState, String afterState, Instant occurredAt, String archivedTenantName) throws Exception {
        if (writer.getAutoCommit() || writer.isReadOnly() || source == null || batch == null || batch.ownerId() == null
            || occurredAt == null || occurredAt.getNano() != 0 || occurredAt.toString().length() != 20) throw refused();
        long owner = batch.ownerId();
        PlatformCreationArchiveVerification.requirePendingBatch(batch, source, owner);
        if (!"VERIFIED".equals(batch.stage())) throw refused();
        approval.requireScope(batch.batchId(), source.auditDomain(), owner, source.code(), tenantCode);
        approval.requireAction(AuditRetentionApproval.Action.CONFIRM);

        boolean tenant = source == PlatformCreationArchivePrefetcher.SourceTable.TENANT_EVENT;
        String targetTable = targetTable(tenant, prefix, owner, tenantCode, archivedTenantName);

        String ownerId = Long.toString(owner);
        String batchId = batch.batchId().toString();
        String time = occurredAt.toString();
        var before = JSON.createObjectNode().put("stage", "VERIFIED").put("revision", batch.revision().toString());
        var actualAfter = JSON.readTree(afterState);
        if (actualAfter == null || !actualAfter.isObject()) throw refused();
        String runId = actualAfter.path("recoveryRunId").textValue();
        var after = JSON.createObjectNode().put("stage", "CONFIRMED")
            .put("revision", Long.toString(Math.incrementExact(batch.revision())))
            .put("sourceDomain", source.auditDomain()).put("sourceTable", source.code()).put("ownerId", ownerId)
            .put("batchId", batchId).put("firstConfirmedAt", time).put("minimumRetentionUntil",
                PlatformCreationArchiveVerification.minimumRetentionUntil(occurredAt).toString())
            .put("operatorId", approval.operatorId()).put("executorKind", EXECUTOR).put("recoveryRunId", runId);
        if (runId == null || runId.isBlank() || !before.equals(JSON.readTree(beforeState)) || !after.equals(actualAfter))
            throw refused();

        String eventKey = source.code() + ":" + ownerId + ":" + batchId;
        byte[] key = eventKey.getBytes(StandardCharsets.US_ASCII);
        byte[] hash = AuditEventIdentity.candidateHash(source.auditDomain(), ownerId, NAMESPACE, key, null);
        var event = new Event(ACTION, batchId, "SUCCESS", SUMMARY, time, beforeState, afterState, NAMESPACE, key, hash);
        String name = tenant ? resolveTenantName(writer, targetTable, owner, tenantCode, archivedTenantName) : null;
        appendEvent(writer, targetTable, prefix, source, owner, tenantCode, name, event);
    }

    static FailureAudit prepareFailure(PlatformCreationArchivePrefetcher.SourceTable source, String tenantCode,
        AuditRetentionApproval approval, long ownerId, long batchId, String snapshotId,
        AuditRetentionApproval.Action action, FailureReason reason, Instant occurredAt) throws Exception {
        if (source == null || approval == null || batchId <= 0 || action == null || reason == null
            || occurredAt == null || occurredAt.getNano() != 0 || occurredAt.toString().length() != 20) throw refused();
        String phase = switch (action) {
            case FREEZE, COPY, VERIFY, CONFIRM -> action.name();
            default -> throw refused();
        };
        String summary = switch (reason) {
            case TX_ROLLED_BACK -> "审计归档维护事务已回滚";
            case ARCHIVE_READBACK_REJECTED -> {
                if (action != AuditRetentionApproval.Action.VERIFY && action != AuditRetentionApproval.Action.CONFIRM)
                    throw refused();
                yield "审计归档反读核验未通过";
            }
            case RECOVERY_RECEIPT_REJECTED -> {
                if (action != AuditRetentionApproval.Action.CONFIRM) throw refused();
                yield "审计归档恢复收据核验未通过";
            }
        };
        approval.requireScope(batchId, source.auditDomain(), ownerId, source.code(), tenantCode);
        approval.requireAction(action);
        byte[] snapshot = AuditRetentionApproval.decodeSnapshot(snapshotId);

        String owner = Long.toString(ownerId);
        String batch = Long.toString(batchId);
        String snapshotSha256 = HexFormat.of().withUpperCase().formatHex(PlatformAuditIdentityComparison.sha256().digest(snapshot));
        var before = JSON.createObjectNode().put("sourceDomain", source.auditDomain()).put("sourceTable", source.code())
            .put("ownerId", owner).put("batchId", batch).put("snapshotIdSha256", snapshotSha256).put("phase", phase)
            .put("approvalId", approval.approvalId()).put("operatorId", approval.operatorId()).put("executorKind", EXECUTOR);
        var after = before.deepCopy().put("result", "FAILED").put("reason", reason.name());
        String approvalSha256 = approval.approvalSha256();
        String eventKey = source.code() + ":" + owner + ":" + batch + ":" + phase + ":" + approvalSha256;
        boolean rollback = reason == FailureReason.TX_ROLLED_BACK;
        byte[] namespace = rollback ? ROLLBACK_NAMESPACE : FAILURE_NAMESPACE;
        if (!rollback) eventKey += ":" + reason.name();
        byte[] key = eventKey.getBytes(StandardCharsets.US_ASCII);
        byte[] hash = AuditEventIdentity.candidateHash(source.auditDomain(), owner, namespace, key, null);
        var event = new Event("AUDIT_RETENTION_" + phase, batch, "FAILED", summary,
            occurredAt.toString(), before.toString(), after.toString(), namespace, key, hash);
        return new FailureAudit(source, tenantCode, ownerId, batchId, action, approvalSha256, event);
    }

    static FailureAudit prepareRestoreFailure(PlatformCreationArchivePrefetcher.SourceTable source, String tenantCode,
        AuditRetentionApproval consumer, long ownerId, long batchId, String snapshotId,
        AuditRetentionRecoveryReceipt.VerifiedRestoreFailure failure) throws Exception {
        if (source == null || consumer == null || batchId <= 0 || failure == null) throw refused();
        consumer.requireScope(batchId, source.auditDomain(), ownerId, source.code(), tenantCode);
        consumer.requireAction(AuditRetentionApproval.Action.CONFIRM);

        var event = prepareRestoreEvent(source, ownerId, batchId, AuditRetentionApproval.decodeSnapshot(snapshotId),
            failure.run(), failure.receiptSha256(), failure.failureStage());
        return new FailureAudit(source, tenantCode, ownerId, batchId, AuditRetentionApproval.Action.CONFIRM,
            consumer.approvalSha256(), event);
    }

    static void appendRestoreSuccess(Connection writer, PlatformCreationArchivePrefetcher.SourceTable source, String prefix,
        String tenantCode, AuditRetentionApproval consumer, PlatformCreationArchiveMapper.Batch batch,
        AuditRetentionRecoveryReceipt.Verified receipt, String archivedTenantName) throws Exception {
        if (writer.getAutoCommit() || writer.isReadOnly() || source == null || consumer == null || batch == null
            || batch.ownerId() == null || receipt == null) throw refused();
        long owner = batch.ownerId();
        PlatformCreationArchiveVerification.requirePendingBatch(batch, source, owner);
        if (!"VERIFIED".equals(batch.stage())) throw refused();
        consumer.requireResumeBatch(batch, tenantCode);
        consumer.requireAction(AuditRetentionApproval.Action.CONFIRM);
        receipt.requireCurrent(batch);

        var event = prepareRestoreEvent(source, owner, batch.batchId(), batch.snapshotId(), receipt.run(),
            receipt.receiptSha256(), null);
        boolean tenant = source == PlatformCreationArchivePrefetcher.SourceTable.TENANT_EVENT;
        String table = targetTable(tenant, prefix, owner, tenantCode, archivedTenantName);
        var online = readRecordedEvent(writer, table, source, owner, tenantCode, event, null);
        if (online != null) {
            consumer.requireAction(AuditRetentionApproval.Action.CONFIRM);
            return;
        }
        String name = tenant ? resolveTenantName(writer, table, owner, tenantCode, archivedTenantName) : null;
        consumer.requireAction(AuditRetentionApproval.Action.CONFIRM);
        appendEvent(writer, table, prefix, source, owner, tenantCode, name, event);
    }

    private static Event prepareRestoreEvent(PlatformCreationArchivePrefetcher.SourceTable source, long ownerId,
        long batchId, byte[] snapshot, AuditRetentionRecoveryReceipt.ExpectedRun run, String receiptSha256,
        AuditRetentionRecoveryReceipt.FailureStage failureStage) throws SQLException {
        String result = failureStage == null ? "SUCCESS" : "FAILED";
        if (!result.equals(run.result())) throw refused();
        String time = run.completedAt().truncatedTo(ChronoUnit.SECONDS).toString();
        if (!utcSecond(time)) throw refused();
        String owner = Long.toString(ownerId);
        String batch = Long.toString(batchId);
        String snapshotSha256 = HexFormat.of().withUpperCase().formatHex(PlatformAuditIdentityComparison.sha256().digest(snapshot));
        var before = JSON.createObjectNode().put("sourceDomain", source.auditDomain()).put("sourceTable", source.code())
            .put("ownerId", owner).put("batchId", batch).put("snapshotIdSha256", snapshotSha256).put("phase", "RESTORE")
            .put("requestKey", run.requestKey()).put("recoveryRunId", run.runId()).put("approvalId", run.approvalId())
            .put("approvalSha256", run.approvalSha256()).put("executorKind", EXECUTOR)
            .put("executorIdentity", run.executorIdentity()).put("recoveryReceiptSha256", receiptSha256)
            .put("recoveryEvidenceSha256", run.evidenceSha256());
        var after = before.deepCopy().put("result", result);
        if (failureStage != null) after.put("reason", failureStage.name());

        String eventKey = source.code() + ":" + owner + ":" + batch + ":RESTORE:" + run.runId() + ":" + run.approvalSha256();
        byte[] key = eventKey.getBytes(StandardCharsets.US_ASCII);
        byte[] hash = AuditEventIdentity.candidateHash(source.auditDomain(), owner, FAILURE_NAMESPACE, key, null);
        String summary = failureStage == null ? "审计归档隔离恢复成功" : "审计归档隔离恢复失败";
        return new Event(RESTORE_ACTION, batch, result, summary, time,
            before.toString(), after.toString(), FAILURE_NAMESPACE, key, hash);
    }

    static void appendFailure(Connection writer, String prefix, AuditRetentionApproval approval, FailureAudit expected,
        String archivedTenantName, PlatformAuditIdentityComparison.Event archived) throws Exception {
        if (writer.getAutoCommit() || writer.isReadOnly() || expected == null || approval == null
            || !expected.approvalSha256.equals(approval.approvalSha256())
            || archived != null && archivedTenantName != null) throw refused();
        expected.requireApproval(approval);
        String table = targetTable(expected.tenant(), prefix, expected.ownerId, expected.tenantCode, archivedTenantName);
        if (archived != null) expected.requireArchived(archived);
        var online = readRecordedEvent(writer, table, expected.source, expected.ownerId, expected.tenantCode,
            expected.event, archived);
        if (archived != null || online != null) {
            if (archived != null && online != null && !archived.sameStoredReplica(online)) throw refused();
            expected.requireApproval(approval);
            return;
        }
        String name = expected.tenant()
            ? resolveTenantName(writer, table, expected.ownerId, expected.tenantCode, archivedTenantName) : null;
        expected.requireApproval(approval);
        appendEvent(writer, table, prefix, expected.source, expected.ownerId, expected.tenantCode, name, expected.event);
    }

    private static String targetTable(boolean tenant, String prefix, long owner, String tenantCode, String archivedTenantName)
        throws SQLException {
        if (tenant) {
            requireTenantScope(prefix, owner, tenantCode);
            return "`" + prefix + "audit_event`";
        }
        if (owner != 1 || tenantCode != null || !"platform_".equals(prefix) || archivedTenantName != null) throw refused();
        return "`platform_business_audit_event`";
    }

    private static String resolveTenantName(Connection writer, String targetTable, long owner, String tenantCode,
        String archivedTenantName) throws Exception {
        String name = tenantName(writer, targetTable, owner, tenantCode);
        if (name != null && archivedTenantName != null && !name.equals(archivedTenantName)) throw refused();
        // 只有已核实退休且原删除审计已离开在线表时，才使用调用方在锁内重核的归档证据。
        return checkedName(name == null ? archivedTenantName : name);
    }

    private static void appendEvent(Connection writer, String targetTable, String prefix,
        PlatformCreationArchivePrefetcher.SourceTable source, long owner, String tenantCode, String name, Event event)
        throws SQLException {
        long eventId = allocateEventId(writer);
        boolean tenant = tenantCode != null;
        requireUnusedIdentity(writer, targetTable, prefix, source.auditDomain(), owner,
            tenant ? source.code() : PlatformCreationArchivePrefetcher.SourceTable.BUSINESS.code(), eventId, event);
        if (tenant) {
            var row = new TenantAuditEventRow(eventId, tenantCode, name, EXECUTOR, null, "system", null, null,
                MODULE, event.action(), TARGET, event.batchId(), event.summary(), event.before(), event.after(), 0, null, event.time());
            try (var statement = writer.prepareStatement("INSERT INTO " + targetTable + " " + """
                (event_id,event_schema_version,tenant_code,tenant_name,actor_kind,operator_user_id,operator_username,
                 operator_real_name,client_ip,module_code,action_type,target_type,target_code,change_summary,
                 before_snapshot,after_snapshot,cross_tenant,source_tenant_code,occurred_at_iso,
                 source_namespace,source_event_key,source_subevent_present,source_subevent_key,source_identity_hash)
                VALUES (?,1,?,?,'SYSTEM_TASK',NULL,'system',NULL,NULL,?,?,?,?,?,CAST(? AS JSON),CAST(? AS JSON),
                        0,NULL,?,?,?,0,NULL,?)
                """)) {
                statement.setLong(1, row.eventId());
                statement.setString(2, row.tenantCode());
                statement.setString(3, row.tenantName());
                statement.setString(4, row.moduleCode());
                statement.setString(5, row.actionType());
                statement.setString(6, row.targetType());
                statement.setString(7, row.targetCode());
                statement.setString(8, row.changeSummary());
                statement.setString(9, row.beforeSnapshot());
                statement.setString(10, row.afterSnapshot());
                statement.setString(11, row.occurredAtIso());
                statement.setBytes(12, event.namespace());
                statement.setBytes(13, event.key());
                statement.setBytes(14, event.hash());
                if (statement.executeUpdate() != 1 || statement.getWarnings() != null) throw refused();
            }
        } else {
            try (var statement = writer.prepareStatement("""
                INSERT INTO platform_business_audit_event
                (event_id,event_schema_version,actor_kind,operator_user_id,operator_username,operator_real_name,client_ip,
                 module_code,action_type,target_type,target_code,result_code,change_summary,before_state,after_state,
                 occurred_at_iso,source_namespace,source_event_key,source_subevent_present,source_subevent_key,source_identity_hash)
                VALUES (?,1,'SYSTEM_TASK',NULL,NULL,NULL,NULL,?,?,?,?,?,?,CAST(? AS JSON),CAST(? AS JSON),?,?,?,0,NULL,?)
                """)) {
                statement.setLong(1, eventId);
                statement.setString(2, MODULE);
                statement.setString(3, event.action());
                statement.setString(4, TARGET);
                statement.setBytes(5, event.batchId().getBytes(StandardCharsets.US_ASCII));
                statement.setString(6, event.result());
                statement.setString(7, event.summary());
                statement.setString(8, event.before());
                statement.setString(9, event.after());
                statement.setString(10, event.time());
                statement.setBytes(11, event.namespace());
                statement.setBytes(12, event.key());
                statement.setBytes(13, event.hash());
                if (statement.executeUpdate() != 1 || statement.getWarnings() != null) throw refused();
            }
        }
    }

    private static long allocateEventId(Connection writer) throws SQLException {
        try (var statement = writer.prepareStatement("SELECT UUID_SHORT()"); var rows = statement.executeQuery()) {
            if (!rows.next()) throw refused();
            var allocated = rows.getBigDecimal(1);
            if (allocated == null || allocated.signum() <= 0 || allocated.toBigIntegerExact().bitLength() > 63
                || rows.next() || rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
            return allocated.longValueExact();
        }
    }

    private static PlatformAuditIdentityComparison.Event readRecordedEvent(Connection writer, String targetTable,
        PlatformCreationArchivePrefetcher.SourceTable source, long ownerId, String tenantCode, Event event,
        PlatformAuditIdentityComparison.Event archived) throws Exception {
        String archivedMatch = archived == null ? "" : " OR event_id=?";
        long eventId;
        try (var statement = writer.prepareStatement("SELECT event_id FROM " + targetTable
            + " WHERE (source_identity_hash=? AND source_namespace=? AND source_event_key=?)" + archivedMatch + " LIMIT 2")) {
            statement.setBytes(1, event.hash());
            statement.setBytes(2, event.namespace());
            statement.setBytes(3, event.key());
            if (archived != null) statement.setLong(4, archived.eventId());
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) {
                    if (rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
                    return null;
                }
                eventId = rows.getLong(1);
                if (eventId <= 0 || rows.next() || rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
            }
        }
        var jdbc = new JdbcTemplate(new SingleConnectionDataSource(writer, true));
        jdbc.setIgnoreWarnings(false);
        var auditSource = source == PlatformCreationArchivePrefetcher.SourceTable.TENANT_EVENT
            ? source : PlatformCreationArchivePrefetcher.SourceTable.BUSINESS;
        var online = AuditHistoryArchiveReader.retentionOriginals(jdbc, ownerId, tenantCode,
            auditSource, List.of(eventId)).get(eventId);
        requireStoredEvent(source, ownerId, tenantCode, event, online);
        return online;
    }

    private static void requireStoredEvent(PlatformCreationArchivePrefetcher.SourceTable source, long ownerId,
        String tenantCode, Event event, PlatformAuditIdentityComparison.Event stored) throws Exception {
        var identity = new PlatformAuditIdentityComparison.Identity(event.namespace(), event.key(), 0, null,
            event.hash(), source.auditDomain(), ownerId);
        if (stored == null || !identity.sameStoredIdentity(stored.identity())
            || !Integer.valueOf(1).equals(stored.schemaVersion()) || stored.identityFacts() != null
            || !EXECUTOR.equals(stored.actorKind()) || stored.operatorUserId() != null
            || stored.operatorRealName() != null || stored.clientIp() != null || stored.traceId() != null
            || !MODULE.equals(stored.moduleCode()) || !event.action().equals(stored.actionType())
            || !TARGET.equals(stored.targetType())
            || !Arrays.equals(event.batchId().getBytes(StandardCharsets.US_ASCII), stored.targetCode())
            || !event.summary().equals(stored.changeSummary())
            || !JSON.readTree(event.before()).equals(stored.beforeState())
            || !JSON.readTree(event.after()).equals(stored.afterState())
            || !utcSecond(stored.occurredAtIso()) || stored.createTime() == null) throw refused();
        if (RESTORE_ACTION.equals(event.action()) && !event.time().equals(stored.occurredAtIso())) throw refused();
        // 原事件发生时间和企业名称随已存副本保留，重试时刻与当前名称只用于首次写入。
        var facts = stored.tenantFacts();
        if (source == PlatformCreationArchivePrefetcher.SourceTable.TENANT_EVENT) {
            if (facts == null || !tenantCode.equals(facts.tenantCode()) || !Integer.valueOf(0).equals(facts.crossTenant())
                || facts.sourceTenantCode() != null || stored.resultCode() != null
                || !Arrays.equals("system".getBytes(StandardCharsets.US_ASCII), stored.operatorUsername())) throw refused();
            checkedName(facts.tenantName());
        } else if (facts != null || !event.result().equals(stored.resultCode()) || stored.operatorUsername() != null) {
            throw refused();
        }
    }

    private static boolean utcSecond(String value) {
        try {
            return value != null && value.length() == 20 && Instant.parse(value).toString().equals(value);
        } catch (DateTimeParseException ignored) {
            return false;
        }
    }

    private static void requireUnusedIdentity(Connection writer, String targetTable, String prefix, String domain, long owner,
        String sourceTable, long eventId, Event event) throws SQLException {
        String match = "source_identity_hash=? AND source_namespace=? AND source_event_key=?";
        try (var statement = writer.prepareStatement("SELECT 1 FROM " + targetTable + " WHERE " + match
            + " UNION ALL SELECT 1 FROM `" + prefix + "audit_archive_index` WHERE BINARY source_domain=BINARY ?"
            + " AND owner_id=? AND ((BINARY source_table=BINARY ? AND event_id=?) OR (" + match + ")) LIMIT 1")) {
            statement.setBytes(1, event.hash());
            statement.setBytes(2, event.namespace());
            statement.setBytes(3, event.key());
            statement.setString(4, domain);
            statement.setLong(5, owner);
            statement.setString(6, sourceTable);
            statement.setLong(7, eventId);
            statement.setBytes(8, event.hash());
            statement.setBytes(9, event.namespace());
            statement.setBytes(10, event.key());
            try (var rows = statement.executeQuery()) {
                // 仅有归档索引无法核实完整事件，不据此回读成功或再次追加。
                if (rows.next() || rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
            }
        }
    }

    static boolean needsArchivedTenantName(Connection reader, String prefix, long owner, String tenantCode) throws Exception {
        requireTenantScope(prefix, owner, tenantCode);
        return tenantName(reader, "`" + prefix + "audit_event`", owner, tenantCode) == null;
    }

    static byte[] deletionNamespace() {
        return DELETION_NAMESPACE.clone();
    }

    static String archivedTenantName(PlatformAuditIdentityComparison.Event event, long owner, String tenantCode) throws Exception {
        TenantCodeValidator.requireValid(tenantCode);
        if (owner <= 0 || "system".equalsIgnoreCase(tenantCode) || event == null) throw refused();
        var tenant = event.tenantFacts();
        var identity = event.identity();
        if (!Integer.valueOf(1).equals(event.schemaVersion()) || !"01".equals(event.moduleCode())
            || !"TENANT_DELETE".equals(event.actionType()) || !"TENANT".equals(event.targetType())
            || !"PLATFORM_USER".equals(event.actorKind()) || event.operatorUserId() == null || event.operatorUserId() <= 0
            || tenant == null || !tenantCode.equals(tenant.tenantCode()) || !Integer.valueOf(0).equals(tenant.crossTenant())
            || tenant.sourceTenantCode() != null || !Arrays.equals(event.targetCode(), tenantCode.getBytes(StandardCharsets.US_ASCII))
            || !"TENANT".equals(identity.auditDomain()) || identity.ownerId() != owner
            || !Arrays.equals(identity.namespace(), DELETION_NAMESPACE)
            || !Integer.valueOf(0).equals(identity.subeventPresent()) || identity.subeventKey() != null) throw refused();
        return deletionName(owner, tenantCode, tenant.tenantName(), identity.eventKey(), identity.hash(),
            event.beforeState(), event.afterState());
    }

    private static void requireTenantScope(String prefix, long owner, String tenantCode) throws SQLException {
        TenantCodeValidator.requireValid(tenantCode);
        if (owner <= 0 || "system".equalsIgnoreCase(tenantCode) || !(tenantCode.toLowerCase(Locale.ROOT) + "_").equals(prefix))
            throw refused();
    }

    private static String tenantName(Connection reader, String auditTable, long owner, String tenantCode) throws Exception {
        try (var statement = reader.prepareStatement("""
            SELECT r.retired_at IS NOT NULL retired, t.id, t.tenant_name, t.tenant_code FROM fms_tenant_identity_registry r
            LEFT JOIN tenant t ON t.id=r.tenant_id
            WHERE r.tenant_id=? AND BINARY r.tenant_code=BINARY ?
              AND NOT EXISTS (SELECT 1 FROM fms_tenant_identity_registry a WHERE a.tenant_id<>r.tenant_id
                AND a.tenant_code=r.tenant_code AND (r.retired_at IS NOT NULL OR a.retired_at IS NULL))
              AND NOT EXISTS (SELECT 1 FROM tenant a WHERE a.id<>r.tenant_id AND a.tenant_code=r.tenant_code)
            """)) {
            statement.setLong(1, owner);
            statement.setString(2, tenantCode);
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) throw refused();
                boolean retired = rows.getBoolean(1);
                Long currentId = rows.getObject(2, Long.class);
                String name = rows.getString(3);
                String currentCode = rows.getString(4);
                if (rows.next() || rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
                if (!retired && Long.valueOf(owner).equals(currentId) && tenantCode.equals(currentCode)) return checkedName(name);
                if (!retired || currentId != null) throw refused();
            }
        }
        // 删除成功审计保全了退出当前目录前核实的同一企业名称。
        try (var statement = reader.prepareStatement("""
            SELECT tenant_name, source_event_key, source_identity_hash, CAST(before_snapshot AS CHAR), CAST(after_snapshot AS CHAR),
                   (event_schema_version=1 AND BINARY tenant_code=BINARY ? AND BINARY target_code=BINARY ?
                    AND BINARY module_code='01' AND BINARY action_type='TENANT_DELETE' AND BINARY target_type='TENANT'
                    AND BINARY actor_kind='PLATFORM_USER' AND operator_user_id>0 AND cross_tenant=0 AND source_tenant_code IS NULL
                    AND source_namespace=? AND source_subevent_present=0 AND source_subevent_key IS NULL) original_deletion
            FROM %s
            WHERE action_type='TENANT_DELETE' OR (source_namespace=? AND BINARY action_type<>'TENANT_DATA_RESET') LIMIT 2
            """.formatted(auditTable))) {
            statement.setString(1, tenantCode);
            statement.setString(2, tenantCode);
            statement.setBytes(3, DELETION_NAMESPACE);
            statement.setBytes(4, DELETION_NAMESPACE);
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) {
                    if (rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
                    return null;
                }
                if (!rows.getBoolean(6)) throw refused();
                String name = deletionName(owner, tenantCode, rows.getString(1), rows.getBytes(2), rows.getBytes(3),
                    JSON.readTree(rows.getString(4)), JSON.readTree(rows.getString(5)));
                if (rows.next() || rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
                return name;
            }
        }
    }

    private static String deletionName(long owner, String tenantCode, String name, byte[] eventKey, byte[] hash,
        JsonNode before, JsonNode after) throws SQLException {
        String ownerId = Long.toString(owner);
        if (eventKey == null || eventKey.length == 0 || hash == null
            || !MessageDigest.isEqual(hash, AuditEventIdentity.candidateHash("TENANT", ownerId, DELETION_NAMESPACE, eventKey, null))
            || before == null || after == null
            || !ownerId.equals(before.path("tenantId").textValue()) || !ownerId.equals(after.path("tenantId").textValue())
            || !tenantCode.equals(before.path("tenantCode").textValue()) || !tenantCode.equals(after.path("tenantCode").textValue())
            || !"disabled".equals(before.path("status").textValue()) || !"DELETE".equals(after.path("operation").textValue())
            || !after.path("archiveConfirmed").booleanValue() || !after.path("ownerRetired").booleanValue()) throw refused();
        return checkedName(name);
    }

    private static String checkedName(String name) throws SQLException {
        if (name == null || name.isBlank() || name.codePointCount(0, name.length()) > 128
            || !StandardCharsets.UTF_8.newEncoder().canEncode(name)) throw refused();
        return name;
    }

    private static SQLException refused() {
        return new SQLException("归档维护审计的身份、范围或结果无法核实");
    }
}
