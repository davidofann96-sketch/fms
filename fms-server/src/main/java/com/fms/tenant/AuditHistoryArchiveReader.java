package com.fms.tenant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.audit.AuditEvent;
import com.fms.audit.AuditService;
import com.fms.audit.CrossTenantBusinessReadAuditService;
import com.fms.audit.TenantAuditEventRow;
import com.fms.auxiliary.AuxiliaryManagementAccessService;
import com.fms.common.exception.BusinessException;
import com.fms.voucher.VoucherService;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 已鉴权审计读取专用。先取得对象版本pin，锁外反读，然后在实际访问事务重核原域和全部清单。 */
@Service
public class AuditHistoryArchiveReader {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final PlatformCreationArchivePrefetcher.SourceTable TENANT =
        PlatformCreationArchivePrefetcher.SourceTable.TENANT_EVENT;
    private static final String SUBJECT_COPY_MODULE = "04";
    private static final String SUBJECT_COPY_ACTION = "复制系统预置科目版本";
    private static final String VOUCHER_MODULE = "07";
    private static final String VOUCHER_TARGET = "VOUCHER";
    private final JdbcTemplate jdbc;
    private final TransactionTemplate pinTransaction;
    private final DataSource source;
    private final ThreadLocal<Attempt> attempt = new ThreadLocal<>();

    public AuditHistoryArchiveReader(PlatformTransactionManager manager) {
        if (!(manager instanceof org.springframework.jdbc.datasource.DataSourceTransactionManager jdbcManager)
            || jdbcManager.getDataSource() == null) throw new IllegalArgumentException("审计读取需要主库事务管理器");
        this.source = jdbcManager.getDataSource();
        this.jdbc = new JdbcTemplate(this.source);
        pinTransaction = new TransactionTemplate(manager);
        pinTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        pinTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    private record Owner(long id, String code, PlatformCreationArchivePrefetcher.SourceTable kind) {
        Owner {
            TenantCodeValidator.requireValid(code);
            if (id <= 0 || kind == TENANT && "system".equalsIgnoreCase(code)
                || kind != TENANT && (id != 1 || !"system".equals(code))) throw incomplete();
        }
        String table(String logical) { return "`" + (kind == TENANT ? code.toLowerCase(Locale.ROOT) : "platform") + "_" + logical + "`"; }
        String onlineTable() {
            return switch (kind) {
                case TENANT_EVENT -> table("audit_event");
                case IDENTITY -> "platform_identity_audit";
                case BUSINESS -> "platform_business_audit_event";
            };
        }
    }

    private record Stored(PlatformAuditIdentityComparison.Event event, long batch) { }
    private record Piece(PlatformCreationArchiveMapper.Batch batch, PlatformCreationArchiveMapper.ArchiveObject object,
        List<PlatformCreationArchiveMapper.IndexRow> indices) { }
    private record Manifest(byte[] digest, List<Piece> pieces) { }
    public record Range(String fromIso, String toIso, Long eventId) {
        public Range {
            if (fromIso == null || toIso == null || fromIso.compareTo(toIso) > 0 || eventId != null && eventId <= 0)
                throw incomplete();
        }

        private boolean includes(String occurredAtIso, long id) {
            return occurredAtIso.compareTo(fromIso) >= 0 && occurredAtIso.compareTo(toIso) <= 0
                && (eventId == null || eventId == id);
        }
    }
    private record Selection(Owner owner, Range range, boolean subjectCopies, String voucherCode) {
        private Selection(Owner owner, Range range) { this(owner, range, false, null); }

        private boolean includes(String occurredAtIso, long eventId, String moduleCode, String actionType) {
            // 归档索引只有模块，目标类型和编码须在已验证的对象正文上筛选。
            if (voucherCode != null) return VOUCHER_MODULE.equals(moduleCode);
            return subjectCopies
                ? SUBJECT_COPY_MODULE.equals(moduleCode) && SUBJECT_COPY_ACTION.equals(actionType)
                : range.includes(occurredAtIso, eventId);
        }
    }
    private record Pinned(Selection selection, Manifest manifest, byte[] pin, byte[] key, Map<Long,Stored> rows) { }
    private static final class Attempt {
        final Object auth = SecurityContextHolder.getContext().getAuthentication();
        final Map<Selection,Pinned> prepared = new HashMap<>();
        final HashSet<Selection> committed = new HashSet<>();
    }
    private static final class NeedsObjects extends RuntimeException {
        final Selection selection;
        NeedsObjects(Selection selection) { super(null, null, false, false); this.selection = selection; }
    }

    /** 只有真实来源存在归档对象时才退出原事务准备，完成后重新执行同一授权入口。 */
    public <T> T read(Supplier<T> operation) {
        if (attempt.get() != null) throw incomplete();
        var state = new Attempt();
        attempt.set(state);
        try {
            for (;;) {
                try { return operation.get(); }
                catch (NeedsObjects needed) {
                    if (state.prepared.containsKey(needed.selection) || TransactionSynchronizationManager.isActualTransactionActive()
                        || state.auth != SecurityContextHolder.getContext().getAuthentication()) throw incomplete();
                    try {
                        var pinned = pinTransaction.execute(status -> pin(needed.selection));
                        if (pinned == null) throw incomplete();
                        state.prepared.put(needed.selection, pinned);
                        load(pinned);
                    } catch (BusinessException problem) { throw problem; }
                    catch (RuntimeException damaged) { throw incomplete(); }
                }
            }
        } finally {
            attempt.remove();
            releaseAbandonedPins(state);
        }
    }

    private void releaseAbandonedPins(Attempt state) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
            || TransactionSynchronizationManager.isSynchronizationActive() || TransactionSynchronizationManager.hasResource(source)) return;
        for (var pins : state.prepared.values()) {
            if (state.committed.contains(pins.selection()) || pins.manifest().pieces().isEmpty()) continue;
            try {
                pinTransaction.executeWithoutResult(status -> {
                    for (var piece : pins.manifest().pieces()) {
                        completePin(pins, piece.object());
                    }
                });
            } catch (RuntimeException unavailable) {
                // 未完成的pin仍由原截止时刻失效，释放异常不替代原读取结果。
            }
        }
    }

    private int completePin(Pinned pins, PlatformCreationArchiveMapper.ArchiveObject object) {
        var owner = pins.selection().owner();
        return jdbc.update("UPDATE " + owner.table("audit_archive_pin")
            + " SET completed_at=UTC_TIMESTAMP(),revision=revision+1 WHERE object_id=? AND pin_id=?"
            + " AND query_key=? AND object_version=? AND delete_epoch=? AND revision=0 AND completed_at IS NULL"
            + " AND expires_at>UTC_TIMESTAMP()", object.objectId(), pins.pin(), pins.key(), object.objectVersion(), object.deleteEpoch());
    }

    public List<AuditEvent> home(AuditService.QueryProof proof, Range range) {
        var owner = new Owner(proof.getTenantId(), proof.getTenantCode(), TENANT);
        return current(new Selection(owner, range)).stream().map(AuditHistoryArchiveReader::view).toList();
    }

    public List<AuditEvent> cross(CrossTenantBusinessReadAuditService.Proof proof, Range range) {
        var owner = new Owner(proof.getAuditHistoryTenantId(), proof.getAuditTenantCode(), TENANT);
        return current(new Selection(owner, range)).stream().map(AuditHistoryArchiveReader::view).toList();
    }

    public List<AuditEvent> voucherHistory(VoucherService.HistoryTarget proof) {
        var owner = new Owner(proof.getTenantId(), proof.getTenantCode(), TENANT);
        String voucherCode = Long.toString(proof.getVoucherId());
        byte[] targetCode = voucherCode.getBytes(StandardCharsets.US_ASCII);
        return current(new Selection(owner, null, false, voucherCode)).stream()
            .filter(row -> VOUCHER_TARGET.equals(row.event().targetType())
                && Arrays.equals(targetCode, row.event().targetCode()))
            .map(AuditHistoryArchiveReader::view).toList();
    }

    /** 仅供辅助规则模板原预览或应用事务核实本企业的科目复制来源。 */
    public List<AuditEvent> auxiliarySubjectCopies(AuxiliaryManagementAccessService.Access access) {
        var owner = new Owner(access.subjectTemplateArchiveTenantId(), access.getTenantCode(), TENANT);
        return current(new Selection(owner, null, true, null)).stream().filter(row -> {
            var event = row.event();
            return Integer.valueOf(1).equals(event.schemaVersion()) && "科目版本".equals(event.targetType())
                && "USER".equals(event.actorKind()) && Integer.valueOf(0).equals(event.tenantFacts().crossTenant());
        }).map(AuditHistoryArchiveReader::view).toList();
    }

    public List<AuditEvent> homeIdentity(AuditService.QueryProof proof, Range range) {
        String tenant = proof.getTenantCode();
        var owner = new Owner(1,"system",PlatformCreationArchivePrefetcher.SourceTable.IDENTITY);
        var events = new ArrayList<AuditEvent>();
        for (var item : current(new Selection(owner, range))) {
            var e = item.event();
            if (!"auth".equals(e.moduleCode()) || !Arrays.equals(e.targetCode(),proof.getTenantCodeBytes())
                || e.operatorRealName() != null || !(e.actorKind().equals("TENANT_USER") && e.targetType().equals("TENANT_USER")
                || e.actorKind().equals("AUTHENTICATION_ATTEMPT") && (e.targetType().equals("TENANT_USER")
                || e.targetType().equals("UNKNOWN_TENANT_ACCOUNT")))) continue;
            if (!List.of("AUTH_LOGIN_SUCCESS","AUTH_LOGIN_FAILURE","AUTH_LOGOUT").contains(e.actionType())) continue;
            var identity = e.identityFacts();
            if ((identity.attemptedUsername() != null) != "UNKNOWN_TENANT_ACCOUNT".equals(e.targetType())) continue;
            if (proof.getRestrictedUserId() != null && !Objects.equals(e.operatorUserId(),proof.getRestrictedUserId())) continue;
            events.add(proof.projectIdentity(e.eventId(),e.actorKind(),e.actionType(),e.targetType(),e.operatorUserId(),
                e.operatorUsername(),identity.subjectUserId(),identity.subjectUsername(),e.beforeState().toString(),
                e.afterState().toString(),e.changeSummary(),e.occurredAtIso(),e.clientIp(),item.batch()));
        }
        return events;
    }

    public List<AuditEvent> platform(AuditService.PlatformReadProof proof, boolean identity, Range range) {
        proof.requireCurrent();
        var kind = identity ? PlatformCreationArchivePrefetcher.SourceTable.IDENTITY : PlatformCreationArchivePrefetcher.SourceTable.BUSINESS;
        return current(new Selection(new Owner(1, "system", kind), range)).stream().map(item -> {
            var e = item.event();
            return proof.project(e.eventId(),identity,e.schemaVersion(),e.actorKind(),e.operatorUserId(),
                decode(e.operatorUsername()),e.operatorRealName(),e.clientIp(),e.moduleCode(),e.actionType(),
                e.targetType(),decode(e.targetCode()),e.changeSummary(),e.beforeState().toString(),e.afterState().toString(),
                e.occurredAtIso(),item.batch());
        }).toList();
    }

    private List<Stored> current(Selection selection) {
        if (!TransactionSynchronizationManager.hasResource(source)) throw incomplete();
        Owner owner = selection.owner();
        try {
            lock(owner);
            // 固定锁锚内读取，在线、已确认对象及本次读取审计都受同一份来源限制。
            Manifest live = manifest(selection);
            Attempt state = attempt.get();
            if (state == null || state.auth != SecurityContextHolder.getContext().getAuthentication()) throw incomplete();
            var pins = state.prepared.get(selection);
            if (pins == null) {
                if (live.pieces().isEmpty()) return List.of();
                throw new NeedsObjects(selection);
            }
            if (!MessageDigest.isEqual(live.digest(), pins.manifest().digest())) throw incomplete();
            for (var piece : live.pieces()) {
                if (completePin(pins, piece.object()) != 1) throw incomplete();
            }
            TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override public void beforeCommit(boolean readOnly) {
                        Long valid = jdbc.queryForObject("SELECT COUNT(*) FROM " + owner.table("audit_archive_pin")
                            + " WHERE pin_id=? AND query_key=? AND revision=1 AND completed_at IS NOT NULL"
                            + " AND expires_at>UTC_TIMESTAMP()",Long.class,pins.pin(),pins.key());
                        if (readOnly || valid == null || valid != live.pieces().size()) throw incomplete();
                    }

                    @Override public void afterCompletion(int status) {
                        if (status == STATUS_COMMITTED) state.committed.add(selection);
                    }
                });
            verifyOnline(owner,pins.rows());
            return pins.rows().values().stream()
                .filter(row -> selection.includes(row.event().occurredAtIso(), row.event().eventId(),
                    row.event().moduleCode(), row.event().actionType()))
                .toList();
        } catch (NeedsObjects needed) { throw needed; }
        catch (BusinessException problem) { throw problem; }
        catch (RuntimeException damaged) { throw incomplete(); }
    }

    private void lock(Owner owner) {
        if (!List.of(1).equals(jdbc.queryForList("SELECT guard_id FROM " + owner.table("audit_identity_guard")
            + " ORDER BY guard_id FOR UPDATE",Integer.class))) throw incomplete();
    }

    private Pinned pin(Selection selection) {
        Owner owner = selection.owner();
        // 身份在原事务释放后仍须由目录及生命周期锚重新核实。
        if (owner.kind() == TENANT) {
            var ids = jdbc.queryForList("SELECT r.tenant_id FROM fms_tenant_identity_registry r"
                + " LEFT JOIN tenant t ON t.id=r.tenant_id AND BINARY t.tenant_code=BINARY r.tenant_code"
                + " LEFT JOIN fms_tenant_lifecycle_fence f ON f.tenant_id=r.tenant_id AND BINARY f.tenant_code=BINARY r.tenant_code"
                + " WHERE BINARY r.tenant_code=BINARY ? AND ((r.retired_at IS NULL AND t.id IS NOT NULL AND f.status=t.status)"
                + " OR (r.retired_at IS NOT NULL AND t.id IS NULL AND f.tenant_id IS NULL)) FOR SHARE",Long.class,owner.code());
            if (!ids.equals(List.of(owner.id()))) throw incomplete();
        }
        lock(owner);
        var manifest = manifest(selection);
        UUID id = UUID.randomUUID();
        byte[] pin = ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
        byte[] key = ("audit.history:" + id).getBytes(StandardCharsets.US_ASCII);
        for (var piece : manifest.pieces()) {
            var o = piece.object();
            if (jdbc.update("INSERT INTO " + owner.table("audit_archive_pin")
                + "(object_id,pin_id,object_version,delete_epoch,query_key,expires_at,revision) SELECT object_id,?,"
                + "object_version,delete_epoch,?,TIMESTAMPADD(MINUTE,15,UTC_TIMESTAMP()),0 FROM " + owner.table("audit_archive_object")
                + " WHERE object_id=? AND object_version=? AND revision=? AND delete_epoch=? AND accepting_pins=1"
                + " AND status IN ('CONFIRMED','CLEANING','COMPLETE') FOR UPDATE",
                pin,key,o.objectId(),o.objectVersion(),o.revision(),o.deleteEpoch()) != 1) throw incomplete();
        }
        return new Pinned(selection,manifest,pin,key,new HashMap<>());
    }

    private Manifest manifest(Selection selection) {
        Owner owner = selection.owner();
        var batchTable = owner.table("audit_archive_batch");
        var objects = owner.table("audit_archive_object");
        var indices = owner.table("audit_archive_index");
        if (count("SELECT EXISTS(SELECT 1 FROM " + objects + " o LEFT JOIN " + batchTable
            + " b ON b.batch_id=o.batch_id WHERE b.batch_id IS NULL) OR EXISTS(SELECT 1 FROM " + indices
            + " i LEFT JOIN " + objects + " o ON o.object_id=i.object_id AND o.batch_id=i.batch_id WHERE o.object_id IS NULL)") != 0)
            throw incomplete();
        var batches = jdbc.query("SELECT batch_id,source_domain,owner_id,source_table,snapshot_id,CAST(source_range AS CHAR) source_range,"
            + "schema_version,stage,attempt,fence,record_count,object_count,byte_count,ordered_sha256,objects_sha256,"
            + "CAST(verification_reference AS CHAR) verification_reference,DATE_FORMAT(first_confirmed_at,'%Y-%m-%dT%H:%i:%s') first_confirmed_at,"
            + "revision,JSON_LENGTH(source_range,'$.eventIds') range_count,SHA2(CAST(source_range AS CHAR),256) range_digest,"
            + "SHA2(CAST(verification_reference AS CHAR),256) reference_digest FROM " + batchTable + " ORDER BY batch_id",
            DataClassRowMapper.newInstance(PlatformCreationArchiveMapper.Batch.class));
        var pieces = new ArrayList<Piece>();
        var selectedIds = new HashSet<Long>();
        var fingerprint = PlatformCreationArchiveVerification.digest();
        for (var b : batches) {
            if (owner.kind() != TENANT) {
                if (!"PLATFORM".equals(b.sourceDomain()) || !Long.valueOf(1).equals(b.ownerId()) ||
                    !List.of("PLATFORM_IDENTITY","PLATFORM_BUSINESS").contains(b.sourceTable())) throw incomplete(b.batchId());
                if (!owner.kind().code().equals(b.sourceTable())) continue;
            }
            if (!PlatformCreationArchiveVerification.confirmedBatch(b)) {
                pending(owner,b,fingerprint);
                continue;
            }
            PlatformCreationArchiveVerification.requireBatch(b,owner.kind(),owner.id());
            PlatformCreationArchiveVerification.batchSnapshot(fingerprint,b);
            List<PlatformCreationArchiveMapper.ArchiveObject> objectRows = jdbc.query(
                "SELECT object_id,batch_id,batch_object_ordinal,object_version,object_size,object_sha256,record_count,index_sha256,"
                + "status,revision,delete_epoch,accepting_pins FROM " + objects + " WHERE batch_id=? ORDER BY batch_object_ordinal,object_id",
                DataClassRowMapper.newInstance(PlatformCreationArchiveMapper.ArchiveObject.class),b.batchId());
            var objectsDigest = PlatformCreationArchiveVerification.digest();
            var orderDigest = PlatformCreationArchiveVerification.digest();
            var range = eventIds(b);
            long bytes = 0, rows = 0, objectOrdinal = 0;
            var seen = new HashSet<Long>();
            String lastTime = null;
            long lastId = 0;
            for (var o : objectRows) {
                PlatformCreationArchiveVerification.requireReadableObject(o);
                if (o.batchObjectOrdinal() != objectOrdinal++) throw incomplete(b.batchId());
                PlatformCreationArchiveVerification.objectSnapshot(fingerprint,o);
                PlatformCreationArchiveVerification.objectParts(objectsDigest,o);
                var objectIndices = jdbc.query("SELECT source_domain,owner_id,source_table,event_id,batch_id,object_id,object_version,"
                    + "object_ordinal,occurred_at_iso,module_code,action_type,operator_user_id,source_namespace,source_event_key,"
                    + "source_subevent_present,source_subevent_key,source_identity_hash,revision,1 in_range,1 matches_online,"
                    + "? batch_object_ordinal FROM " + indices + " WHERE batch_id=? AND object_id=? ORDER BY object_ordinal",
                    DataClassRowMapper.newInstance(PlatformCreationArchiveMapper.IndexRow.class),o.batchObjectOrdinal(),b.batchId(),o.objectId());
                var indexDigest = PlatformCreationArchiveVerification.digest();
                long ordinal = 0;
                for (var i : objectIndices) {
                    if (i.objectOrdinal() != ordinal++ || !Arrays.equals(i.objectVersion(),o.objectVersion())
                        || i.ownerId() != owner.id() || !owner.kind().auditDomain().equals(i.sourceDomain()) || !owner.kind().code().equals(i.sourceTable())
                        || i.revision() < 0 || i.eventId() <= 0 || !seen.add(i.eventId()) || rows >= range.size()
                        || !Long.toString(i.eventId()).equals(range.path((int)rows).textValue())
                        || lastTime != null && (i.occurredAtIso().compareTo(lastTime) < 0 ||
                            i.occurredAtIso().equals(lastTime) && i.eventId() <= lastId)) throw incomplete(b.batchId());
                    rows++;
                    lastTime = i.occurredAtIso();
                    lastId = i.eventId();
                    PlatformCreationArchiveVerification.indexParts(indexDigest,i);
                    PlatformCreationArchiveVerification.indexSnapshot(fingerprint,i);
                    PlatformCreationArchiveVerification.orderedParts(orderDigest,owner.kind(),owner.id(),i.eventId());
                    if (selection.includes(i.occurredAtIso(), i.eventId(), i.moduleCode(), i.actionType())) selectedIds.add(i.eventId());
                }
                if (ordinal != o.recordCount() || !Arrays.equals(indexDigest.digest(),o.indexSha256())) throw incomplete(b.batchId());
                bytes = Math.addExact(bytes,o.objectSize());
                pieces.add(new Piece(b, o, objectIndices));
            }
            if (rows != b.recordCount() || rows != range.size() || objectOrdinal != b.objectCount() || bytes != b.byteCount()
                || !Arrays.equals(orderDigest.digest(),b.orderedSha256()) || !Arrays.equals(objectsDigest.digest(),b.objectsSha256()))
                throw incomplete(b.batchId());
        }
        if (pieces.isEmpty()) return new Manifest(fingerprint.digest(), List.of());
        // 命中任一副本时，读取所有同身份归档副本，避免时刻不一致把冲突藏到查询范围之外。
        selectedIds.addAll(onlineReplicaIds(selection, indices));
        var selectedPieces = pieces.stream()
            .filter(piece -> piece.indices().stream().anyMatch(index -> selectedIds.contains(index.eventId())))
            .toList();
        // 固定反读对象集合。在线副本范围变化也会使原读取凭据失效。
        for (var piece : selectedPieces) {
            fingerprint.update(ByteBuffer.allocate(Long.BYTES).putLong(piece.object().objectId()).array());
        }
        return new Manifest(fingerprint.digest(), selectedPieces);
    }

    private List<Long> onlineReplicaIds(Selection selection, String indices) {
        Owner owner = selection.owner();
        Range range = selection.range();
        String sql = "SELECT o.event_id FROM " + owner.onlineTable() + " o WHERE EXISTS (SELECT 1 FROM " + indices
            + " i WHERE i.event_id=o.event_id AND i.source_domain=? AND i.owner_id=? AND i.source_table=?)";
        if (selection.voucherCode() != null) {
            return jdbc.queryForList(sql + " AND BINARY o.module_code=BINARY ? AND BINARY o.target_type=BINARY ?"
                + " AND BINARY o.target_code=BINARY ?", Long.class, owner.kind().auditDomain(), owner.id(),
                owner.kind().code(), VOUCHER_MODULE, VOUCHER_TARGET, selection.voucherCode());
        }
        if (selection.subjectCopies()) {
            return jdbc.queryForList(sql + " AND BINARY o.module_code=BINARY ? AND BINARY o.action_type=BINARY ?",
                Long.class, owner.kind().auditDomain(), owner.id(), owner.kind().code(), SUBJECT_COPY_MODULE, SUBJECT_COPY_ACTION);
        }
        sql += " AND o.occurred_at_iso>=? AND o.occurred_at_iso<=?";
        var parameters = new ArrayList<Object>(List.of(owner.kind().auditDomain(), owner.id(), owner.kind().code(),
            range.fromIso(), range.toIso()));
        if (range.eventId() != null) {
            sql += " AND o.event_id=?";
            parameters.add(range.eventId());
        }
        return jdbc.queryForList(sql, Long.class, parameters.toArray());
    }

    private void pending(Owner owner,PlatformCreationArchiveMapper.Batch b,MessageDigest fingerprint) {
        PlatformCreationArchiveVerification.requirePendingBatch(b,owner.kind(),owner.id());
        PlatformCreationArchiveVerification.batchSnapshot(fingerprint,b);
        var ids = eventIds(b);
        if (ids.size() != b.recordCount()) throw incomplete(b.batchId());
        MessageDigest order = PlatformCreationArchiveVerification.digest();
        var snapshotAt = PlatformCreationArchiveVerification.retentionSnapshotAt(b);
        byte[] expectedFacts = PlatformCreationArchiveVerification.frozenEventsSha256(b);
        var frozenFacts = expectedFacts == null ? null : PlatformCreationArchiveVerification.digest();
        var seen = new HashSet<Long>();
        for (int offset=0; offset<ids.size(); offset+=128) {
            var page = new ArrayList<Long>();
            for (int n=offset; n<Math.min(ids.size(),offset+128); n++) {
                String raw = ids.path(n).textValue();
                if (raw == null || !raw.matches("[1-9][0-9]{0,18}")) throw incomplete(b.batchId());
                long id = Long.parseLong(raw);
                if (!seen.add(id)) throw incomplete(b.batchId());
                page.add(id);
                PlatformCreationArchiveVerification.orderedParts(order,owner.kind(),owner.id(),id);
            }
            var online = originals(owner,page);
            if (online.size()!=page.size()) throw incomplete(b.batchId());
            for (long id : page) {
                var event = online.get(id);
                if (event == null || snapshotAt != null
                    && !PlatformCreationArchiveVerification.retentionEligible(event.occurredAtIso(), snapshotAt)) throw incomplete(b.batchId());
                PlatformCreationArchiveVerification.pendingEventSnapshot(fingerprint,event);
                if (frozenFacts != null) PlatformCreationArchiveVerification.pendingEventSnapshot(frozenFacts,event);
            }
        }
        if (!Arrays.equals(order.digest(),b.orderedSha256())
            || frozenFacts != null && !MessageDigest.isEqual(frozenFacts.digest(), expectedFacts)) throw incomplete(b.batchId());
    }

    private static JsonNode eventIds(PlatformCreationArchiveMapper.Batch b) {
        try {
            var ids = JSON.readTree(b.sourceRange()).path("eventIds");
            if (ids.isArray()) return ids;
        } catch (java.io.IOException invalid) { throw incomplete(b.batchId()); }
        throw incomplete(b.batchId());
    }

    private long count(String sql) { return Objects.requireNonNull(jdbc.queryForObject(sql,Long.class)); }

    private void load(Pinned pins) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) throw incomplete();
        var pieces = pins.manifest().pieces();
        int offset = 0;
        while (offset < pieces.size()) {
            var batch = pieces.get(offset).batch();
            int end = offset + 1;
            while (end < pieces.size() && batch.batchId().equals(pieces.get(end).batch().batchId())) end++;
            byte[] expectedFacts = PlatformCreationArchiveVerification.frozenEventsSha256(batch);
            // 仅在当前查询已持有全部对象读取pin时核对全批次正文摘要。
            var facts = expectedFacts != null && end - offset == batch.objectCount()
                ? PlatformCreationArchiveVerification.digest() : null;
            for (int i = offset; i < end; i++) loadObject(pins, pieces.get(i), facts);
            if (facts != null && !MessageDigest.isEqual(facts.digest(), expectedFacts)) throw incomplete(batch.batchId());
            offset = end;
        }
    }

    private void loadObject(Pinned pins, Piece piece, MessageDigest facts) {
        var owner = pins.selection().owner();
        var object = piece.object();
        var batch = piece.batch();
        try (var payload = new PinnedPayload(pins, object)) {
            PlatformAuditIdentityComparison.readVerifiedObject(payload, batch.batchId(), object.objectId(),
                object.recordCount(), object.objectSize(), object.objectSha256(), owner.kind(), owner.id(), (ordinal, event) -> {
                    if (ordinal >= piece.indices().size() || owner.kind() == TENANT && !owner.code().equals(event.tenantFacts().tenantCode()))
                        throw incomplete(batch.batchId());
                    PlatformCreationArchiveVerification.requireMatchingIndex(batch.batchId(), object, piece.indices().get((int) ordinal), event, ordinal);
                    if (facts != null) PlatformCreationArchiveVerification.pendingEventSnapshot(facts, event);
                    Stored existing = pins.rows().putIfAbsent(event.eventId(), new Stored(event, batch.batchId()));
                    if (existing != null && !existing.event().sameStoredReplica(event)) throw conflict();
                });
        } catch (IllegalStateException | DataAccessException invalidReplica) {
            throw incomplete(batch.batchId());
        }
    }

    /** 对象载荷在事务外按固定版本分块读取，每一块都校验有效pin和真实字节数。 */
    private final class PinnedPayload extends InputStream {
        private static final int CHUNK_BYTES = 1024*1024;
        private final Pinned pinned;
        private final PlatformCreationArchiveMapper.ArchiveObject object;
        private long consumed;
        private byte[] chunk = new byte[0];
        private int offset;
        PinnedPayload(Pinned pinned,PlatformCreationArchiveMapper.ArchiveObject object) {
            this.pinned=pinned;
            this.object=object;
        }
        private boolean availableChunk() {
            if (offset < chunk.length) return true;
            if (consumed == object.objectSize()) return false;
            if (TransactionSynchronizationManager.isActualTransactionActive()) throw incomplete();
            int count=(int)Math.min(CHUNK_BYTES,object.objectSize()-consumed);
            var owner = pinned.selection().owner();
            chunk=jdbc.queryForObject("SELECT SUBSTRING(o.object_payload,?,?) FROM " + owner.table("audit_archive_object")
                + " o JOIN " + owner.table("audit_archive_pin") + " p ON p.object_id=o.object_id AND p.object_version=o.object_version"
                + " AND p.delete_epoch=o.delete_epoch WHERE o.object_id=? AND o.revision=? AND p.pin_id=? AND p.query_key=?"
                + " AND p.object_version=? AND p.delete_epoch=? AND p.revision=0 AND p.completed_at IS NULL"
                + " AND p.expires_at>UTC_TIMESTAMP() AND OCTET_LENGTH(o.object_payload)=?",
                byte[].class,consumed+1,count,object.objectId(),object.revision(),pinned.pin(),pinned.key(),
                object.objectVersion(),object.deleteEpoch(),object.objectSize());
            if (chunk == null || chunk.length!=count) throw incomplete(object.batchId());
            offset=0;
            return true;
        }
        @Override public int read() {
            if (!availableChunk()) return -1;
            consumed++;
            return chunk[offset++] & 0xff;
        }
        @Override public int read(byte[] target,int start,int length) {
            Objects.checkFromIndexSize(start,length,target.length);
            if (length==0) return 0;
            if (!availableChunk()) return -1;
            int count=Math.min(length,chunk.length-offset);
            System.arraycopy(chunk,offset,target,start,count);
            offset+=count;
            consumed+=count;
            return count;
        }
        @Override public void close() { Arrays.fill(chunk,(byte)0); }
    }

    private void verifyOnline(Owner owner, Map<Long,Stored> archived) {
        var ids = archived.keySet().stream().sorted().toList();
        for (int start=0; start<ids.size(); start+=128) {
            var rows = originals(owner,ids.subList(start,Math.min(start+128,ids.size())));
            for (var row : rows.values()) {
                if (!archived.get(row.eventId()).event().sameStoredReplica(row)) throw conflict();
            }
        }
    }

    private Map<Long,PlatformAuditIdentityComparison.Event> originals(Owner owner,List<Long> page) {
        return originals(jdbc, owner, page);
    }

    /** 固定维护入口只在原域授权及审计锚验证后调用。 */
    static Map<Long,PlatformAuditIdentityComparison.Event> retentionOriginals(JdbcTemplate source, long ownerId,
        String tenantCode, PlatformCreationArchivePrefetcher.SourceTable kind, List<Long> page) {
        if (page.isEmpty() || page.size() > 128 || kind == null) throw incomplete();
        return originals(source, new Owner(ownerId, kind == TENANT ? tenantCode : "system", kind), page);
    }

    private static Map<Long,PlatformAuditIdentityComparison.Event> originals(JdbcTemplate jdbc, Owner owner,List<Long> page) {
        var result = new HashMap<Long,PlatformAuditIdentityComparison.Event>();
        String placeholders = String.join(",",java.util.Collections.nCopies(page.size(),"?"));
        if (owner.kind() == PlatformCreationArchivePrefetcher.SourceTable.IDENTITY) {
            var current = jdbc.query("SELECT " + PlatformIdentityAuditMapper.EVENT_COLUMNS
                + " FROM platform_identity_audit WHERE event_id IN (" + placeholders + ")",
                DataClassRowMapper.newInstance(PlatformIdentityAuditMapper.RecoveryCandidate.class),page.toArray());
            for (var row : current) result.put(row.eventId(),PlatformIdentityLoginAuditWriter.event(row));
            return result;
        }
        if (owner.kind() == PlatformCreationArchivePrefetcher.SourceTable.BUSINESS) {
            var current = jdbc.query("SELECT " + PlatformTenantBusinessAuditMapper.EVENT_COLUMNS
                + " FROM platform_business_audit_event WHERE event_id IN (" + placeholders + ")",
                DataClassRowMapper.newInstance(PlatformTenantBusinessAuditMapper.StoredRow.class),page.toArray());
            for (var row : current) result.put(row.eventId(),PlatformTenantBusinessAuditWriter.event(row));
            return result;
        }
        var rows = jdbc.query("SELECT event_id,event_schema_version,tenant_code,tenant_name,actor_kind,operator_user_id,"
            + "operator_username,operator_real_name,client_ip,module_code,action_type,target_type,target_code,change_summary,"
            + "CAST(before_snapshot AS CHAR) before_snapshot,CAST(after_snapshot AS CHAR) after_snapshot,cross_tenant,"
            + "source_tenant_code,occurred_at_iso,source_namespace,source_event_key,source_subevent_present,source_subevent_key,"
            + "source_identity_hash,create_time FROM " + owner.table("audit_event") + " WHERE event_id IN (" + placeholders + ")",
            DataClassRowMapper.newInstance(TenantAuditEventRow.StoredEvent.class),page.toArray());
        for (var row : rows) result.put(row.eventId(),PlatformAuditIdentityComparison.tenantEvent(row,owner.id(),owner.code()));
        return result;
    }

    private static AuditEvent view(Stored item) {
        var e = item.event();
        if (e.schemaVersion() == null || e.schemaVersion() < 0 || e.schemaVersion() > 1) throw incomplete(item.batch());
        String username = decode(e.operatorUsername());
        String target = decode(e.targetCode());
        var tenant = e.tenantFacts();
        return new AuditEvent(e.eventId(),tenant.tenantCode(),e.actionType(),e.targetType(),target,
            e.beforeState().toString(),e.afterState().toString(),e.operatorRealName() == null || e.operatorRealName().isBlank()
                ? username : e.operatorRealName(),Integer.valueOf(1).equals(tenant.crossTenant()),tenant.sourceTenantCode(),
            Instant.parse(e.occurredAtIso()).atZone(ZoneId.systemDefault()).toLocalDateTime(),e.moduleCode(),
            e.changeSummary(),e.occurredAtIso(),null,e.schemaVersion())
            .withReadFacts(new AuditEvent.ReadFacts(e.actorKind(),e.operatorUserId(),username,tenant.tenantName(),e.clientIp(),Long.toString(item.batch())));
    }

    private static String decode(byte[] value) {
        if (value == null) return null;
        try { return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(value)).toString(); }
        catch (java.nio.charset.CharacterCodingException invalid) { throw incomplete(); }
    }
    private static BusinessException conflict() {
        return new BusinessException(90150006,"同一审计事件的在线与归档事实不一致",HttpStatus.CONFLICT);
    }
    private static BusinessException incomplete() { return incomplete(null); }
    private static BusinessException incomplete(Long batch) {
        return new BusinessException(90150005,batch == null ? "审计归档覆盖无法核实" : "审计归档批次 " + batch + " 未能完整核实",
            HttpStatus.SERVICE_UNAVAILABLE);
    }
}
