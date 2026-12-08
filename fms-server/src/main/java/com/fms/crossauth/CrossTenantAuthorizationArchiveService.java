package com.fms.crossauth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.audit.AuditService;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.tenant.TenantArchiveService;
import com.fms.tenant.TenantArchiveService.CrossAuthorizationFailureStage;
import com.fms.tenant.TenantCodeValidator;
import com.fms.tenant.TenantLifecycleFenceState;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 跨企业关系的归档快照与生命周期关闭协作器。
 *
 * <p>快照和关闭的调用方必须已经在主数据库事务中取得关系图锁。关闭步骤复用
 * 生命周期父动作持有的图锁，不在同一调用链中再次获取以避免自锁。</p>
 */
@Service
public class CrossTenantAuthorizationArchiveService {
    private static final ObjectMapper AUDIT_JSON = new ObjectMapper();
    private final CrossTenantAuthorizationRepository repository;
    private final CrossTenantLifecycleLockCoordinator locks;
    private final AuditService auditService;
    private CrossTenantVersionedRepository archiveRelations;

    public CrossTenantAuthorizationArchiveService(
        CrossTenantAuthorizationRepository repository,
        CrossTenantLifecycleLockCoordinator locks,
        AuditService auditService
    ) {
        this.repository = repository;
        this.locks = locks;
        this.auditService = auditService;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void bindArchiveRelations(CrossTenantVersionedRepository relations) {
        this.archiveRelations = relations;
    }

    /** 归档服务先用同一关系图锁保护快照和企业生命周期校验。 */
    public TenantLifecycleFenceState lockTenantGraphForArchive(String tenantCode, boolean exclusive) {
        return locks.lockTenantGraphForArchive(tenantCode, exclusive);
    }

    /** 返回该企业作为来源或目标两种方向的全部授权和关联分配。 */
    public CrossTenantArchiveSnapshot snapshot(String tenantCode) {
        TenantCodeValidator.requireValid(tenantCode);
        if (archiveRelations != null) return archiveRelations.archiveSnapshot(locks.requireArchiveTenantId(tenantCode));
        List<CrossTenantAuthorizationArchiveRecord> authorizations = new ArrayList<>();
        List<CrossTenantAssignmentArchiveRecord> assignments = new ArrayList<>();
        for (CrossTenantAuthorization authorization : repository.findAll()) {
            String role = tenantRole(tenantCode, authorization);
            if (role == null) {
                continue;
            }
            authorizations.add(new CrossTenantAuthorizationArchiveRecord(
                authorization.id(), authorization.sourceTenantCode(), authorization.targetTenantCode(), role,
                orderedPermissions(authorization.permissions()), authorization.validFrom(), authorization.validUntil(),
                authorization.status(), authorization.description()
            ));
            for (Map.Entry<Long, Set<CrossTenantPermission>> entry : repository.findUserPermissions(authorization.id())
                .entrySet().stream().sorted(Map.Entry.comparingByKey()).toList()) {
                assignments.add(new CrossTenantAssignmentArchiveRecord(
                    authorization.id(), entry.getKey(), authorization.sourceTenantCode(),
                    authorization.targetTenantCode(), role, orderedPermissions(entry.getValue())
                ));
            }
        }
        authorizations.sort(Comparator.comparingLong(CrossTenantAuthorizationArchiveRecord::authorizationId));
        assignments.sort(Comparator.comparingLong(CrossTenantAssignmentArchiveRecord::authorizationId)
            .thenComparingLong(CrossTenantAssignmentArchiveRecord::userId));
        return new CrossTenantArchiveSnapshot(authorizations, assignments);
    }

    /** 只读准备所得的稳定来源身份，实际审计仍由关系写后事实签发。 */
    public record LifecycleAuditSource(long ownerTenantId, String ownerTenantCode, AuditEventIdentity identity) { }

    /** 调用方须已核企业归档身份，并持有原主事务中的全图排他锁。 */
    public List<LifecycleAuditSource> planLifecycleAuditSources(String tenantCode, long tenantId) {
        TenantCodeValidator.requireValid(tenantCode);
        if (archiveRelations == null) return List.of();
        var snapshot = lifecycleSnapshot(tenantCode, tenantId);
        var assignmentsByRelation = groupAssignmentsByRelation(snapshot);
        List<LifecycleAuditSource> sources = new ArrayList<>();
        for (var record : snapshot.authorizations()) {
            long id = record.authorizationId();
            boolean close = record.status() == CrossTenantAuthorizationStatus.ACTIVE;
            var assigned = tenantId == record.persisted().targetTenantId()
                ? assignmentsByRelation.getOrDefault(id, List.of()) : List.<CrossTenantAssignmentArchiveRecord>of();
            var affected = affectedLifecycleAssignments(assigned);
            if (!close && affected.isEmpty()) continue;
            var before = lockLifecycleRelation(record);
            if (close) {
                var identity = lifecycleRelationIdentity(id, Math.incrementExact(before.revision()));
                sources.add(new LifecycleAuditSource(before.sourceId(), before.sourceCode(), identity));
                sources.add(new LifecycleAuditSource(before.targetId(), before.targetCode(), identity));
            }
            if (!affected.isEmpty()) {
                var active = lockLifecycleAssignments(id, affected);
                var identity = lifecycleAssignmentIdentity(id, active, assignment -> Math.incrementExact(assignment.revision()));
                sources.add(new LifecycleAuditSource(before.targetId(), before.targetCode(), identity));
            }
        }
        return List.copyOf(sources);
    }

    /**
     * 关闭涉及企业的关系；仅当该企业是授权目标时清除其用户分配，另一企业的分配保留为
     * 历史元数据但因关系已撤销而立即失效。
     */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public int closeForTenant(TenantArchiveService.CrossAuthorizationCloseIntent intent) {
        if (intent == null) throw new IllegalArgumentException("跨企业关系关闭父证明缺失");
        intent.claim();
        String tenantCode = intent.tenantCode();
        TenantCodeValidator.requireValid(tenantCode);
        intent.requireCurrent();
        if (archiveRelations != null) return closePersistedRelations(intent, tenantCode);
        int changed = 0;
        List<LifecycleAuditIntent> auditIntents = new ArrayList<>();
        for (CrossTenantAuthorization authorization : List.copyOf(repository.findAll())) {
            String role = tenantRole(tenantCode, authorization);
            if (role == null) {
                continue;
            }
            if (authorization.status() == CrossTenantAuthorizationStatus.ACTIVE) {
                CrossTenantAuthorization revoked = authorization.withStatus(
                    CrossTenantAuthorizationStatus.REVOKED, LocalDateTime.now()
                );
                repository.save(revoked);
                recordClosureAudit(authorization, revoked, tenantCode, intent, auditIntents);
                changed++;
            }
            if (tenantCode.equals(authorization.targetTenantCode())) {
                Map<Long, Set<CrossTenantPermission>> assigned = repository.findUserPermissions(authorization.id());
                if (!assigned.isEmpty()) {
                    repository.clearUserPermissions(authorization.id());
                    auditIntents.add(new LifecycleAuditIntent(intent,
                        "LIFECYCLE_ASSIGNMENT_CLEAR", "企业生命周期移除跨企业用户分配", tenantCode,
                        authorization.sourceTenantCode(), authorization.targetTenantCode(), authorization.id(),
                        "关闭企业=" + tenantCode + ";实际清理目标企业用户分配数=" + assigned.size(),
                        assignmentSnapshot(authorization.id(), authorization, assigned, tenantCode),
                        assignmentSnapshot(authorization.id(), authorization, Map.of(), tenantCode)));
                }
            }
        }
        intent.captureAuditIntents(auditIntents);
        return changed;
    }

    private int closePersistedRelations(TenantArchiveService.CrossAuthorizationCloseIntent intent, String tenantCode) {
        long tenantId = intent.tenantId();
        var snapshot = lifecycleSnapshot(tenantCode, tenantId);
        var assignmentsByRelation = groupAssignmentsByRelation(snapshot);
        List<LifecycleAuditIntent> events = new ArrayList<>();
        int changed = 0;
        var businessZone = ZoneId.of("Asia/Shanghai");
        var now = LocalDateTime.now(businessZone);
        String occurredAt = now.atZone(businessZone).toInstant().truncatedTo(ChronoUnit.SECONDS).toString();
        for (var record : snapshot.authorizations()) {
            long id = record.authorizationId();
            boolean close = record.status() == CrossTenantAuthorizationStatus.ACTIVE;
            boolean target = tenantId == record.persisted().targetTenantId();
            var relatedAssignments = assignmentsByRelation.getOrDefault(id, List.of());
            var assigned = target ? relatedAssignments : List.<CrossTenantAssignmentArchiveRecord>of();
            if (!close && assigned.stream().allMatch(row -> "REMOVED".equals(row.persisted().state()))) continue;
            intent.failureStage(CrossAuthorizationFailureStage.RELATION_VALIDATION);
            intent.rememberFailureRelation(failureRelation(record, relatedAssignments));
            var affected = affectedLifecycleAssignments(assigned);
            if (!close && affected.isEmpty()) continue;
            var before = lockLifecycleRelation(record);
            var afterClose = before;
            if (close) {
                intent.failureStage(CrossAuthorizationFailureStage.RELATION_CLOSE);
                afterClose = archiveRelations.updateRelation(before, before.packages(), before.version(), before.until(),
                    before.description(), "REVOKED", now.toString());
                var identity = lifecycleRelationIdentity(id, afterClose.revision());
                for (boolean source : List.of(true, false)) {
                    events.add(new LifecycleAuditIntent(intent, "LIFECYCLE_CLOSE", "企业生命周期关闭跨企业授权",
                        source ? before.sourceCode() : before.targetCode(), before.sourceCode(), before.targetCode(), id,
                        "关闭企业=" + tenantCode, lifecycleRelationSnapshot(before, tenantCode, source),
                        lifecycleRelationSnapshot(afterClose, tenantCode, source), source ? before.sourceId() : before.targetId(),
                        identity, occurredAt));
                }
                changed++;
            }
            if (affected.isEmpty()) continue;
            intent.failureStage(CrossAuthorizationFailureStage.ASSIGNMENT_REMOVE);
            var active = lockLifecycleAssignments(id, affected);
            var removed = active.stream().map(archiveRelations::removeAssignment).toList();
            var identity = lifecycleAssignmentIdentity(id, removed, CrossTenantVersionedRepository.Assignment::revision);
            var event = new LifecycleAuditIntent(intent, "LIFECYCLE_ASSIGNMENT_CLEAR", "企业生命周期移除跨企业用户分配",
                before.targetCode(), before.sourceCode(), before.targetCode(), id,
                "关闭企业=" + tenantCode + ";实际清理目标企业用户分配数=" + removed.size(),
                lifecycleAssignmentSnapshot(before, active), lifecycleAssignmentSnapshot(afterClose, removed),
                before.targetId(), identity, occurredAt);
            event.removedAssignments = removed;
            events.add(event);
            changed = Math.addExact(changed, removed.size());
        }
        intent.captureAuditIntents(events);
        return changed;
    }

    private CrossTenantArchiveSnapshot lifecycleSnapshot(String tenantCode, long tenantId) {
        if (locks.requireArchiveTenantId(tenantCode) != tenantId) throw new IllegalStateException("企业归档身份已变化");
        return archiveRelations.archiveSnapshot(tenantId);
    }

    private static Map<Long, List<CrossTenantAssignmentArchiveRecord>> groupAssignmentsByRelation(CrossTenantArchiveSnapshot snapshot) {
        return snapshot.assignments().stream().collect(Collectors.groupingBy(CrossTenantAssignmentArchiveRecord::authorizationId));
    }

    private static List<CrossTenantAssignmentArchiveRecord> affectedLifecycleAssignments(
            List<CrossTenantAssignmentArchiveRecord> assigned) {
        if (assigned.stream().anyMatch(row -> !Set.of("ACTIVE", "REMOVED").contains(
                Objects.toString(row.persisted().state(), "")))) {
            throw new IllegalStateException("企业待清理的旧分配状态不可核");
        }
        return assigned.stream().filter(row -> "ACTIVE".equals(row.persisted().state())).toList();
    }

    private CrossTenantVersionedRepository.Relation lockLifecycleRelation(CrossTenantAuthorizationArchiveRecord record) {
        var before = archiveRelations.lockRelation(record.authorizationId())
            .orElseThrow(() -> new IllegalStateException("企业待关闭的跨企关系不可核"));
        if (before.sourceId() != record.persisted().sourceTenantId() || before.targetId() != record.persisted().targetTenantId()
            || !before.sourceCode().equals(record.sourceTenantCode()) || !before.targetCode().equals(record.targetTenantCode())
            || !before.status().equals(record.status().name()) || !Objects.equals(before.revision(), record.persisted().revision())) {
            throw new IllegalStateException("企业待关闭的跨企关系已变化");
        }
        return before;
    }

    private List<CrossTenantVersionedRepository.Assignment> lockLifecycleAssignments(long authorizationId,
            List<CrossTenantAssignmentArchiveRecord> affected) {
        var active = archiveRelations.lockActiveAssignments(authorizationId);
        if (active.size() != affected.size()) {
            throw new IllegalStateException("企业待移除的跨企分配已变化");
        }
        for (int i = 0; i < active.size(); i++) {
            var current = active.get(i);
            var captured = affected.get(i);
            if (current.authorizationId() != captured.authorizationId() || current.userId() != captured.userId()
                || !Objects.equals(current.revision(), captured.persisted().revision())
                || !Objects.equals(current.version(), captured.persisted().permissionSemanticsVersion())) {
                throw new IllegalStateException("企业待移除的跨企分配已变化");
            }
        }
        return active;
    }

    private static AuditEventIdentity lifecycleRelationIdentity(long authorizationId, long revision) {
        return new AuditEventIdentity("cross.authorization.lifecycle-close.v1", authorizationId + "/" + revision, null);
    }

    private static AuditEventIdentity lifecycleAssignmentIdentity(long authorizationId,
            List<CrossTenantVersionedRepository.Assignment> assignments,
            ToLongFunction<CrossTenantVersionedRepository.Assignment> revision) {
        String eventKey = assignments.stream()
            .map(assignment -> assignment.userId() + ":" + revision.applyAsLong(assignment))
            .collect(Collectors.joining("/", authorizationId + "/", ""));
        return new AuditEventIdentity("cross.assignment.lifecycle-remove.v1", eventKey, null);
    }

    /** 关系前态只保留审计所需字段，被授权方事件另保留该关系的分配前态。 */
    public record LifecycleFailureRelation(long authorizationId, long sourceId, String sourceCode, long targetId,
            String targetCode, String relationBefore, String assignmentBefore) { }

    private static LifecycleFailureRelation failureRelation(CrossTenantAuthorizationArchiveRecord relationship,
            List<CrossTenantAssignmentArchiveRecord> assignments) {
        var relation = AUDIT_JSON.createObjectNode().put("authorizationId", Long.toString(relationship.authorizationId()))
            .put("sourceTenantCode", relationship.sourceTenantCode()).put("targetTenantCode", relationship.targetTenantCode())
            .put("status", relationship.status().name()).put("validFrom", relationship.validFrom().toString())
            .put("validUntil", relationship.validUntil().toString())
            .put("permissionSemanticsVersion", relationship.persisted().permissionSemanticsVersion());
        Long revision = relationship.persisted().revision();
        relation.put("revision", revision == null ? null : revision.toString());
        relation.set("permissions", relationship.permissions());
        var target = relation.deepCopy();
        var rows = target.putArray("assignments");
        for (var assignment : assignments) {
            var state = assignment.persisted();
            var row = rows.addObject().put("userId", Long.toString(assignment.userId())).put("state", state.state())
                .put("revision", state.revision() == null ? null : state.revision().toString())
                .put("permissionSemanticsVersion", state.permissionSemanticsVersion());
            row.set("permissions", state.assignedPermissions());
        }
        return new LifecycleFailureRelation(relationship.authorizationId(), relationship.persisted().sourceTenantId(),
            relationship.sourceTenantCode(), relationship.persisted().targetTenantId(), relationship.targetTenantCode(),
            relation.toString(), target.toString());
    }

    /** 父动作已准备真实审计事件，但还没有锁定审计锚，可在原关系事务中写历史引用。 */
    public void persistLifecycleAssignmentRevisions(TenantArchiveService.CrossAuthorizationCloseIntent parent,
            List<LifecycleAuditIntent> events, com.fms.audit.TenantBusinessAuditWriter.PreparedCrossAuthorizationBatch prepared) {
        parent.requireCurrent();
        for (int i = 0; i < events.size(); i++) {
            var event = events.get(i);
            if (event.removedAssignments.isEmpty()) continue;
            if (archiveRelations == null || event.parent != parent || event.owner != Thread.currentThread() || !event.consumed) {
                throw new IllegalStateException("企业生命周期分配历史来源不可核");
            }
            var origin = prepared.lifecycleAssignmentOrigin(i, event.ownerTenantCode, event.authorizationId);
            for (var assignment : event.removedAssignments) {
                archiveRelations.appendLifecycleAssignmentRevision(assignment, origin.actorUserId(),
                    origin.occurredAt(), origin.eventReference());
            }
        }
    }

    private static String lifecycleRelationSnapshot(CrossTenantVersionedRepository.Relation row, String closedTenant, boolean source) {
        var snapshot = AUDIT_JSON.createObjectNode().put("authorizationId", Long.toString(row.id()))
            .put("sourceTenantId", Long.toString(row.sourceId())).put("targetTenantId", Long.toString(row.targetId()))
            .put("sourceTenantCode", row.sourceCode()).put("targetTenantCode", row.targetCode())
            .put("closedTenantCode", closedTenant).put("ownerRole", source ? "SOURCE" : "TARGET")
            .put("status", row.status()).put("revision", Long.toString(row.revision()))
            .put("permissionSemanticsVersion", row.version()).put("validFrom", row.from().toString())
            .put("validUntil", row.until().toString());
        var packages = snapshot.putArray("permissions");
        row.packages().stream().map(Enum::name).sorted().forEach(packages::add);
        return snapshot.toString();
    }

    private static String lifecycleAssignmentSnapshot(CrossTenantVersionedRepository.Relation relation,
            List<CrossTenantVersionedRepository.Assignment> assignments) {
        var snapshot = AUDIT_JSON.createObjectNode().put("authorizationId", Long.toString(relation.id()))
            .put("sourceTenantId", Long.toString(relation.sourceId())).put("targetTenantId", Long.toString(relation.targetId()))
            .put("sourceTenantCode", relation.sourceCode()).put("targetTenantCode", relation.targetCode())
            .put("authorizationRevision", Long.toString(relation.revision()));
        var rows = snapshot.putArray("assignments");
        for (var assignment : assignments) {
            var row = rows.addObject().put("userId", Long.toString(assignment.userId()))
                .put("state", assignment.state()).put("revision", Long.toString(assignment.revision()))
                .put("permissionSemanticsVersion", assignment.version());
            var packages = row.putArray("permissions");
            assignment.packages().stream().map(Enum::name).sorted().forEach(packages::add);
        }
        return snapshot.toString();
    }

    private void recordClosureAudit(
        CrossTenantAuthorization before,
        CrossTenantAuthorization after,
        String closedTenantCode,
        TenantArchiveService.CrossAuthorizationCloseIntent parentIntent,
        List<LifecycleAuditIntent> auditIntents
    ) {
        String detail = "关闭企业=" + closedTenantCode + ";sourceTenantCode=" + before.sourceTenantCode()
            + ";targetTenantCode=" + before.targetTenantCode() + ";状态=" + after.status();
        auditIntents.add(new LifecycleAuditIntent(parentIntent,
            "LIFECYCLE_CLOSE", "企业生命周期关闭跨企业授权", before.sourceTenantCode(),
            before.sourceTenantCode(), before.targetTenantCode(), before.id(), detail,
            authorizationSnapshot(before, closedTenantCode, "SOURCE"),
            authorizationSnapshot(after, closedTenantCode, "SOURCE")));
        if (!before.targetTenantCode().equals(before.sourceTenantCode())) {
            auditIntents.add(new LifecycleAuditIntent(parentIntent,
                "LIFECYCLE_CLOSE", "企业生命周期关闭跨企业授权", before.targetTenantCode(),
                before.sourceTenantCode(), before.targetTenantCode(), before.id(), detail,
                authorizationSnapshot(before, closedTenantCode, "TARGET"),
                authorizationSnapshot(after, closedTenantCode, "TARGET")));
        }
    }

    private static String authorizationSnapshot(CrossTenantAuthorization authorization,
        String closedTenantCode, String ownerRole) {
        ObjectNode node = AUDIT_JSON.createObjectNode().put("authorizationId", Long.toString(authorization.id()))
            .put("sourceTenantCode", authorization.sourceTenantCode())
            .put("targetTenantCode", authorization.targetTenantCode())
            .put("closedTenantCode", closedTenantCode).put("ownerRole", ownerRole)
            .put("status", authorization.status().name())
            .put("validFrom", authorization.validFrom().toString())
            .put("validUntil", authorization.validUntil().toString());
        ArrayNode permissions = node.putArray("permissions");
        authorization.permissions().stream().map(Enum::name).sorted().forEach(permissions::add);
        return node.toString();
    }

    private static String assignmentSnapshot(long authorizationId, CrossTenantAuthorization authorization,
        Map<Long, Set<CrossTenantPermission>> assignments, String closedTenantCode) {
        ObjectNode node = AUDIT_JSON.createObjectNode().put("authorizationId", Long.toString(authorizationId))
            .put("sourceTenantCode", authorization.sourceTenantCode())
            .put("targetTenantCode", authorization.targetTenantCode()).put("closedTenantCode", closedTenantCode);
        ArrayNode entries = node.putArray("assignments");
        assignments.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            ObjectNode user = entries.addObject().put("userId", Long.toString(entry.getKey()));
            ArrayNode permissions = user.putArray("permissions");
            entry.getValue().stream().map(Enum::name).sorted().forEach(permissions::add);
        });
        return node.toString();
    }

    /** 仅复用同一RESET/DELETE父证明的固定生命周期子事件。 */
    public static final class LifecycleAuditIntent {
        private final TenantArchiveService.CrossAuthorizationCloseIntent parent;
        private final String actionKind;
        private final String actionType;
        private final String ownerTenantCode;
        private final String sourceTenantCode;
        private final String targetTenantCode;
        private final long authorizationId;
        private final String changeSummary;
        private final String beforeSnapshot;
        private final String afterSnapshot;
        private final Long ownerTenantId;
        private final AuditEventIdentity sourceIdentity;
        private final String occurredAtIso;
        private final Thread owner = Thread.currentThread();
        private List<CrossTenantVersionedRepository.Assignment> removedAssignments = List.of();
        private boolean consumed;

        private LifecycleAuditIntent(TenantArchiveService.CrossAuthorizationCloseIntent parent,
            String actionKind, String actionType, String ownerTenantCode, String sourceTenantCode,
            String targetTenantCode, long authorizationId, String changeSummary, String beforeSnapshot,
            String afterSnapshot) {
            this(parent, actionKind, actionType, ownerTenantCode, sourceTenantCode, targetTenantCode,
                authorizationId, changeSummary, beforeSnapshot, afterSnapshot, null, null, null);
        }

        private LifecycleAuditIntent(TenantArchiveService.CrossAuthorizationCloseIntent parent,
            String actionKind, String actionType, String ownerTenantCode, String sourceTenantCode,
            String targetTenantCode, long authorizationId, String changeSummary, String beforeSnapshot,
            String afterSnapshot, Long ownerTenantId, AuditEventIdentity sourceIdentity, String occurredAtIso) {
            this.parent = Objects.requireNonNull(parent);
            this.actionKind = Objects.requireNonNull(actionKind);
            this.actionType = Objects.requireNonNull(actionType);
            this.ownerTenantCode = Objects.requireNonNull(ownerTenantCode);
            this.sourceTenantCode = Objects.requireNonNull(sourceTenantCode);
            this.targetTenantCode = Objects.requireNonNull(targetTenantCode);
            if (authorizationId <= 0) throw new IllegalArgumentException("模块13生命周期审计关系ID无效");
            this.authorizationId = authorizationId;
            this.changeSummary = Objects.requireNonNull(changeSummary);
            this.beforeSnapshot = Objects.requireNonNull(beforeSnapshot);
            this.afterSnapshot = Objects.requireNonNull(afterSnapshot);
            if ((ownerTenantId == null) != (sourceIdentity == null) || (sourceIdentity == null) != (occurredAtIso == null)
                || (ownerTenantId != null && ownerTenantId <= 0)) {
                throw new IllegalArgumentException("模块13生命周期审计来源事实不完整");
            }
            this.ownerTenantId = ownerTenantId;
            this.sourceIdentity = sourceIdentity;
            this.occurredAtIso = occurredAtIso;
            requireCurrent();
        }

        public String actionKind() { requireCurrent(); return actionKind; }
        public String actionType() { requireCurrent(); return actionType; }
        public String ownerTenantCode() { requireCurrent(); return ownerTenantCode; }
        public Long ownerTenantId() { requireCurrent(); return ownerTenantId; }
        public AuditEventIdentity sourceIdentity() { requireCurrent(); return sourceIdentity; }
        public String occurredAtIso() { requireCurrent(); return occurredAtIso; }
        public String sourceTenantCode() { requireCurrent(); return sourceTenantCode; }
        public String targetTenantCode() { requireCurrent(); return targetTenantCode; }
        public long authorizationId() { requireCurrent(); return authorizationId; }
        public String closedTenantCode() { requireCurrent(); return parent.tenantCode(); }
        public long closedTenantId() { requireCurrent(); return parent.tenantId(); }
        public String operation() { requireCurrent(); return parent.operation(); }
        public boolean belongsTo(TenantArchiveService.CrossAuthorizationCloseIntent candidate) {
            requireCurrent();
            return parent == candidate;
        }
        public String changeSummary() { requireCurrent(); return changeSummary; }
        public String beforeSnapshot() { requireCurrent(); return beforeSnapshot; }
        public String afterSnapshot() { requireCurrent(); return afterSnapshot; }
        public void requireCurrent() {
            if (Thread.currentThread() != owner || consumed) throw new IllegalStateException("模块13生命周期审计意图已失效");
            parent.requireCurrent();
        }
        public void consume() { requireCurrent(); consumed = true; }
        @Override public String toString() { return "LifecycleAuditIntent[生命周期事实不回显]"; }
    }

    private String tenantRole(String tenantCode, CrossTenantAuthorization authorization) {
        if (tenantCode.equals(authorization.sourceTenantCode())) return "SOURCE";
        if (tenantCode.equals(authorization.targetTenantCode())) return "TARGET";
        return null;
    }

    private Set<CrossTenantPermission> orderedPermissions(Set<CrossTenantPermission> permissions) {
        if (permissions == null) {
            throw new IllegalStateException("跨企业授权权限数据损坏");
        }
        return java.util.Collections.unmodifiableSet(new java.util.LinkedHashSet<>(permissions.stream()
            .sorted(Comparator.comparing(CrossTenantPermission::name))
            .toList()));
    }
}
