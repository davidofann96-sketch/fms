package com.fms.tenant;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 固定归档入口从受控记录取得的数据范围和执行资格。 */
final class AuditRetentionApproval implements AutoCloseable {
    enum Action {
        FREEZE, COPY, VERIFY, CONFIRM, RESTORE,
        HOLD_CREATE, HOLD_EXPAND, HOLD_RELEASE, CLEAN_ONLINE_COPY, RETIRE_ARCHIVE_COPY, RETIRE_LAST_COPY
    }

    /** 批准记录中的预期目标；实际连接、权限与隔离状态由恢复执行端核实。 */
    record RestoreTarget(String jdbcUrl, TenantFieldInstallInspector.Database database, String writerAccount,
        String readerAccount, String isolationEvidenceSha256) { }

    record Invocation(String mode, String approvalId, String environment, TenantFieldInstallInspector.Database database,
        String planSha256, String buildSha256, String toolSha256, PlatformCreationArchivePrefetcher.SourceTable source,
        long ownerId, String tenantCode, long batchId, RestoreTarget restoreTarget) {
        Invocation(String mode, String approvalId, String environment, TenantFieldInstallInspector.Database database,
            String planSha256, String buildSha256, String toolSha256, PlatformCreationArchivePrefetcher.SourceTable source,
            long ownerId, String tenantCode, long batchId) {
            this(mode, approvalId, environment, database, planSha256, buildSha256, toolSha256, source, ownerId,
                tenantCode, batchId, null);
        }
    }

    private record Scope(String sourceDomain, String sourceTable, long ownerId, String tenantCode, Long batchId,
        List<Long> eventIds) { }

    private record Resume(String snapshotId, int attempt, long fence, long revision) { }

    private record Approval(int formatVersion, String approvalId, String mode, String approvedBy, String approvalReference,
        String approvedAt, String expiresAt, String publisherSid, String operatorSid, String operatorId, String environment,
        TenantFieldInstallInspector.Database database, String planSha256, String buildSha256, String toolSha256,
        List<Action> actions, Scope scope, Resume resume, RestoreTarget restoreTarget) { }

    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
            DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS, DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
        .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
        .build();
    private static final String APPROVAL_ID = "[A-Za-z0-9][A-Za-z0-9_-]{0,63}";
    private static final String RESTORE_MODE = "RestoreAuditRetention";
    private static final Set<Action> ARCHIVE_ACTIONS = Set.of(Action.FREEZE, Action.COPY, Action.VERIFY, Action.CONFIRM, Action.RESTORE);
    private static final String SERVER_UUID = "[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}";
    private static final Set<String> RESTORE_CONNECTION_OPTIONS = Set.of(
        "useSSL=true", "useSSL=false", "allowPublicKeyRetrieval=true", "allowPublicKeyRetrieval=false",
        "allowMultiQueries=false", "sslMode=REQUIRED", "sslMode=VERIFY_CA", "sslMode=VERIFY_IDENTITY");
    private static final String PERSONAL_SID = "S-1-(?:5-21|12-1)(?:-[0-9]{1,10}){4}";

    private final AuditRetentionProtectedRecords.RecordHandle handle;
    private final Approval approval;
    private final String digest;
    private final Instant approvedAt;
    private final Instant expiresAt;
    private final Set<Action> actions;
    private final Set<Long> allowedEvents;
    private final byte[] resumeSnapshot;

    private AuditRetentionApproval(AuditRetentionProtectedRecords.RecordHandle handle, Approval approval, byte[] bytes) {
        this.handle = handle;
        this.approval = approval;
        this.digest = HexFormat.of().withUpperCase().formatHex(PlatformAuditIdentityComparison.sha256().digest(bytes));
        this.approvedAt = utcSecond(approval.approvedAt());
        this.expiresAt = utcSecond(approval.expiresAt());
        this.actions = Set.copyOf(approval.actions());
        this.allowedEvents = Set.copyOf(approval.scope().eventIds());
        this.resumeSnapshot = approval.resume() == null ? null : decodeSnapshot(approval.resume().snapshotId());
        if (actions.size() != approval.actions().size() || allowedEvents.size() != approval.scope().eventIds().size()
            || allowedEvents.isEmpty() && !isMaintenanceMode(approval.mode())
            || allowedEvents.stream().anyMatch(id -> id <= 0) || !approvedAt.isBefore(expiresAt)) throw refused();
    }

    static AuditRetentionApproval open(Invocation invocation) {
        return openChecked(invocation, null);
    }

    static boolean isMaintenanceMode(String mode) {
        return !maintenanceActions(mode).isEmpty();
    }

    private static Set<Action> maintenanceActions(String mode) {
        if (mode == null) return Set.of();
        return switch (mode) {
            case "ApplyAuditRetentionHold" -> Set.of(Action.HOLD_CREATE, Action.HOLD_EXPAND);
            case "ReleaseAuditRetentionHold" -> Set.of(Action.HOLD_RELEASE);
            case "ApplyAuditRetentionCleanup", "ResumeAuditRetentionCleanup" ->
                Set.of(Action.CLEAN_ONLINE_COPY, Action.RETIRE_ARCHIVE_COPY, Action.RETIRE_LAST_COPY);
            default -> Set.of();
        };
    }

    /** 只核当前授权和本次完整目标；后续写入仍须核实际保全、对象版本及原请求。 */
    static void verifyMaintenance(Invocation invocation, Action action, List<Long> eventIds) {
        if (action == null || eventIds == null) throw refused();
        try (var checked = openChecked(invocation, action)) {
            if (checked.allowedEvents.size() != eventIds.size()) throw refused();
            if (!eventIds.isEmpty()) checked.requireFrozenEvents(eventIds);
            else if (invocation.batchId() == 0 || action == Action.CLEAN_ONLINE_COPY) throw refused();
            checked.requireActive();
        }
    }

    private static AuditRetentionApproval openChecked(Invocation invocation, Action maintenanceAction) {
        requireInvocation(invocation, maintenanceAction);
        var handle = AuditRetentionProtectedRecords.openApproval(invocation.approvalId());
        try {
            byte[] bytes = handle.bytes();
            Approval document = read(bytes);
            requireMatches(document, invocation, handle.operatorSid(), handle.publisherSid(), maintenanceAction);
            var checked = new AuditRetentionApproval(handle, document, bytes);
            checked.requireActive();
            return checked;
        } catch (RuntimeException | Error failure) {
            try { handle.close(); }
            catch (RuntimeException closeFailure) { failure.addSuppressed(closeFailure); }
            throw failure;
        }
    }

    String approvalId() { return approval.approvalId(); }
    String approvalSha256() { return digest; }
    String operatorId() { return approval.operatorId(); }

    RestoreTarget restoreTarget() {
        requireAction(Action.RESTORE);
        return approval.restoreTarget();
    }

    /** 首次冻结、分段复制及推进状态前分别检查同一授权仍有效。 */
    void requireAction(Action action) {
        if (action == null || !actions.contains(action)) throw refused();
        requireActive();
    }

    void requireDatabase(TenantFieldInstallInspector.Database actual) {
        if (!approval.database().equals(actual)) throw refused();
    }

    void requireFrozenEvents(List<Long> eventIds) {
        if (eventIds == null || eventIds.isEmpty()) throw refused();
        var seen = new HashSet<Long>();
        for (var id : eventIds) {
            if (id == null || !allowedEvents.contains(id) || !seen.add(id)) throw refused();
        }
    }

    void requireScope(long batchId, String sourceDomain, long ownerId, String sourceTable, String tenantCode) {
        var scope = approval.scope();
        if (scope.batchId() != batchId || !scope.sourceDomain().equals(sourceDomain) || !scope.sourceTable().equals(sourceTable)
            || scope.ownerId() != ownerId || !Objects.equals(scope.tenantCode(), tenantCode)) throw refused();
    }

    /** 接续按实际锁定的批次、快照、围栏和当前修订核原范围。 */
    void requireResumeBatch(PlatformCreationArchiveMapper.Batch batch, String tenantCode) {
        if (approval.resume() == null || batch == null) throw refused();
        requireBatch(batch.batchId(), batch.sourceDomain(), batch.ownerId(), batch.sourceTable(), tenantCode, batch.snapshotId(),
            batch.attempt(), batch.fence(), batch.revision(), batch.recordCount(), batch.sourceRange());
    }

    void requireBatch(long batchId, String sourceDomain, long ownerId, String sourceTable, String tenantCode, byte[] snapshotId,
        int attempt, long fence, long revision, long recordCount, String sourceRange) {
        requireScope(batchId, sourceDomain, ownerId, sourceTable, tenantCode);
        var resume = approval.resume();
        if (snapshotId == null || snapshotId.length == 0 || attempt <= 0 || fence < 0 || revision < 0
            || resume != null && (!MessageDigest.isEqual(resumeSnapshot, snapshotId) || resume.attempt() != attempt
                || resume.fence() != fence || resume.revision() != revision)) throw refused();
        try {
            JsonNode range = JSON.readTree(sourceRange);
            JsonNode ids = range.path("eventIds");
            if (!ids.isArray() || ids.size() != recordCount || ids.size() > allowedEvents.size()) throw refused();
            var seen = new HashSet<Long>();
            for (var raw : ids) {
                String value = raw.textValue();
                long id = Long.parseLong(value);
                if (!Long.toString(id).equals(value) || !allowedEvents.contains(id) || !seen.add(id)) throw refused();
            }
            if (seen.isEmpty()) throw refused();
        } catch (IOException | IllegalArgumentException failure) { throw refused(); }
        requireActive();
    }

    private void requireActive() {
        handle.verifyCurrent();
        var now = Instant.now();
        if (now.isBefore(approvedAt) || !now.isBefore(expiresAt)) throw refused();
    }

    @Override public void close() { handle.close(); }

    private static Approval read(byte[] bytes) {
        try {
            Approval parsed = JSON.readValue(bytes, Approval.class);
            if (parsed == null) throw refused();
            return parsed;
        } catch (IOException failure) { throw refused(); }
    }

    private static void requireInvocation(Invocation value, Action maintenanceAction) {
        if (value == null || value.approvalId() == null || !value.approvalId().matches(APPROVAL_ID)
            || !reference(value.environment()) || value.database() == null || !reference(value.database().serverUuid())
            || !sha(value.planSha256()) || !sha(value.buildSha256()) || !sha(value.toolSha256())
            || value.source() == null || value.ownerId() <= 0 || value.batchId() < 0) throw refused();
        if (maintenanceAction == null) {
            if (!("ApplyAuditRetention".equals(value.mode()) || "ResumeAuditRetention".equals(value.mode())
                || RESTORE_MODE.equals(value.mode())) || value.batchId() == 0) throw refused();
        } else {
            if (!maintenanceActions(value.mode()).contains(maintenanceAction) || !explicitDatabase(value.database())) throw refused();
            if (value.batchId() == 0 && maintenanceAction != Action.HOLD_CREATE
                && maintenanceAction != Action.HOLD_EXPAND && maintenanceAction != Action.HOLD_RELEASE) throw refused();
        }
        if (RESTORE_MODE.equals(value.mode())) requireRestoreTarget(value.database(), value.restoreTarget());
        else if (value.restoreTarget() != null) throw refused();
        if (value.source() == PlatformCreationArchivePrefetcher.SourceTable.TENANT_EVENT) {
            TenantCodeValidator.requireValid(value.tenantCode());
            if ("system".equalsIgnoreCase(value.tenantCode())) throw refused();
        } else if (value.ownerId() != 1 || value.tenantCode() != null) throw refused();
    }

    private static void requireMatches(Approval document, Invocation actual, String operatorSid, String publisherSid,
        Action maintenanceAction) {
        if (document.formatVersion() != 1 || !actual.approvalId().equals(document.approvalId()) || !actual.mode().equals(document.mode())
            || !reference(document.approvedBy()) || !reference(document.approvalReference()) || !reference(document.operatorId())
            || operatorSid == null || !operatorSid.matches(PERSONAL_SID) || !operatorSid.equals(document.operatorSid())
            || publisherSid == null || !publisherSid.equals(document.publisherSid()) || publisherSid.equals(operatorSid)
            || !actual.environment().equals(document.environment()) || !actual.database().equals(document.database())
            || !Objects.equals(actual.restoreTarget(), document.restoreTarget())
            || !actual.planSha256().equals(document.planSha256()) || !actual.buildSha256().equals(document.buildSha256())
            || !actual.toolSha256().equals(document.toolSha256()) || document.actions() == null || document.actions().isEmpty()
            || document.actions().stream().anyMatch(Objects::isNull)) throw refused();
        var scope = document.scope();
        if (scope == null || !actual.source().auditDomain().equals(scope.sourceDomain()) || !actual.source().code().equals(scope.sourceTable())
            || actual.ownerId() != scope.ownerId() || !Objects.equals(actual.tenantCode(), scope.tenantCode())
            || !Objects.equals(actual.batchId() == 0 ? null : Long.valueOf(actual.batchId()), scope.batchId())
            || scope.eventIds() == null || scope.eventIds().stream().anyMatch(Objects::isNull)) throw refused();
        var resume = document.resume();
        if (maintenanceAction != null) {
            if (!List.of(maintenanceAction).equals(document.actions()) || resume != null) throw refused();
            return;
        }
        if (!ARCHIVE_ACTIONS.containsAll(document.actions())) throw refused();
        boolean restore = RESTORE_MODE.equals(actual.mode());
        if (document.actions().contains(Action.RESTORE) != restore) throw refused();
        if (restore && (!document.actions().contains(Action.VERIFY) || document.actions().contains(Action.COPY)
            || document.actions().contains(Action.CONFIRM))) throw refused();
        if ("ApplyAuditRetention".equals(actual.mode())) {
            if (resume != null || !document.actions().contains(Action.FREEZE) || document.actions().contains(Action.CONFIRM)) throw refused();
        } else if (resume == null || resume.attempt() <= 0 || resume.fence() < 0 || resume.revision() < 0
            || document.actions().contains(Action.FREEZE)) throw refused();
    }

    private static void requireRestoreTarget(TenantFieldInstallInspector.Database source, RestoreTarget target) {
        if (target == null || !explicitDatabase(source) || !explicitDatabase(target.database())
            || source.serverUuid().equalsIgnoreCase(target.database().serverUuid())
            || !source.version().equals(target.database().version()) || !sha(target.isolationEvidenceSha256())) throw refused();
        if (accountUser(target.writerAccount()).equalsIgnoreCase(accountUser(target.readerAccount()))) throw refused();
        String url = target.jdbcUrl();
        if (url == null || !url.startsWith("jdbc:mysql://")) throw refused();
        try {
            var uri = new URI(url.substring("jdbc:".length()));
            if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                || uri.getPort() != target.database().port() || !("/" + target.database().name()).equals(uri.getRawPath())) throw refused();
            if (uri.getRawQuery() != null) requireConnectionOptions(uri.getRawQuery());
        } catch (URISyntaxException failure) { throw refused(); }
    }

    private static boolean explicitDatabase(TenantFieldInstallInspector.Database database) {
        return database != null && database.name() != null && database.name().matches("[A-Za-z0-9_$-]{1,64}")
            && database.port() > 0 && database.port() <= 65535 && reference(database.version())
            && database.serverUuid() != null && database.serverUuid().matches(SERVER_UUID)
            && database.lowerCaseTableNames() >= 0 && database.lowerCaseTableNames() <= 2;
    }

    private static String accountUser(String account) {
        if (account == null || !account.matches("[A-Za-z0-9_.$-]{1,32}@[A-Za-z0-9_.:%/-]{1,255}")) throw refused();
        String user = account.substring(0, account.indexOf('@'));
        if (user.equalsIgnoreCase("root")) throw refused();
        return user;
    }

    private static void requireConnectionOptions(String query) {
        var seen = new HashSet<String>();
        for (String option : query.split("&", -1)) {
            if (!RESTORE_CONNECTION_OPTIONS.contains(option)) throw refused();
            String key = option.substring(0, option.indexOf('='));
            if (!seen.add(key)) throw refused();
        }
        if (seen.contains("useSSL") && seen.contains("sslMode")) throw refused();
    }

    static byte[] decodeSnapshot(String value) {
        if (value == null || value.length() > 172) throw refused();
        try {
            var decoded = Base64.getDecoder().decode(value);
            if (decoded.length == 0 || decoded.length > 128 || !Base64.getEncoder().encodeToString(decoded).equals(value)) throw refused();
            return decoded;
        } catch (IllegalArgumentException failure) { throw refused(); }
    }

    private static Instant utcSecond(String value) {
        if (value == null || value.length() != 20) throw refused();
        try {
            var parsed = Instant.parse(value);
            if (parsed.toString().equals(value)) return parsed;
        } catch (DateTimeParseException failure) { throw refused(); }
        throw refused();
    }

    private static boolean reference(String value) {
        return value != null && !value.isBlank() && value.length() <= 256 && value.chars().noneMatch(Character::isISOControl);
    }

    private static boolean sha(String value) { return value != null && value.matches("[A-F0-9]{64}"); }

    private static IllegalStateException refused() { return new IllegalStateException("归档操作授权不可核实"); }
}
