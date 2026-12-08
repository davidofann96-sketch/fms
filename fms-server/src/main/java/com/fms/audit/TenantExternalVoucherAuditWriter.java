package com.fms.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.external.ExternalDocumentCommandService.VoucherWriteTarget;
import com.fms.tenant.TenantTableRouteService.ExternalVoucherWriteScope;
import com.fms.tenant.TenantTableRouteService.ExternalVoucherWriteScope.AuditIdentity;
import com.fms.voucher.VoucherResponse;
import com.fms.voucher.VoucherService.ExternalVoucherAuditIntent;
import java.math.BigInteger;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 外部单据凭证固定写入的同事务成功审计。 */
@Service
public final class TenantExternalVoucherAuditWriter {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final TenantExternalVoucherAuditMapper mapper;
    private final SqlSessionTemplate sessions;

    public TenantExternalVoucherAuditWriter(TenantExternalVoucherAuditMapper mapper) {
        this(mapper, null);
    }

    @Autowired
    public TenantExternalVoucherAuditWriter(TenantExternalVoucherAuditMapper mapper, SqlSessionTemplate sessions) {
        this.mapper = Objects.requireNonNull(mapper);
        this.sessions = sessions;
    }

    public void requireSourceSession(SqlSessionTemplate sourceSessions) {
        if (sessions == null || sourceSessions != sessions) {
            throw new IllegalStateException("外部凭证审计与来源必须使用同一主会话");
        }
    }

    public PendingAudit begin(ExternalVoucherWriteScope scope, VoucherWriteTarget target) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
            || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())) {
            throw new IllegalStateException("凭证成功审计必须参与原可写事务");
        }
        Objects.requireNonNull(scope, "凭证写入scope不能为空");
        Objects.requireNonNull(target, "凭证写入目标不能为空");
        AtomicBoolean completed = new AtomicBoolean();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void beforeCommit(boolean readOnly) {
                if (readOnly || !completed.get()) throw new IllegalStateException("凭证成功审计尚未完成");
                scope.requireAuditSession(sessions);
            }
        });
        target.requireCurrent();
        scope.requireAuditSession(sessions);
        return new PendingAudit(this, scope, target, completed);
    }

    public void append(PendingAudit pending, ExternalVoucherAuditIntent intent) {
        if (pending == null || pending.owner != this || pending.used || pending.completed.get()
            || intent == null || !intent.isFor(pending.scope, pending.target)) {
            throw new IllegalStateException("凭证审计准备状态无效");
        }
        ExternalVoucherWriteScope scope = pending.scope;
        VoucherWriteTarget target = pending.target;
        Operation operation = intent.operation();
        VoucherResponse before = intent.before();
        VoucherResponse after = intent.after();
        pending.used = true;
        Objects.requireNonNull(operation, "凭证审计动作不能为空");
        if (after == null || !Objects.equals(scope.getTenantCode(), after.tenantCode())
            || !Objects.equals(target.tenantCode(), after.tenantCode()) || after.voucherId() <= 0) {
            throw new IllegalArgumentException("凭证审计前后事实与写入目标不一致");
        }
        target.requireCurrent();
        AuditIdentity actor = scope.auditIdentity();
        var currentMapper = boundMapper(scope);
        long eventId = requirePositiveLong(withSql(scope, () -> currentMapper.allocateId(scope)));
        TenantAuditEventRow row = new TenantAuditEventRow(eventId, actor.tenantCode(), actor.tenantName(),
            actor.actorKind(), actor.operatorUserId(), actor.operatorUsername(), actor.operatorRealName(),
            actor.clientIp(), "07", operation.actionType, "VOUCHER", Long.toString(after.voucherId()),
            operation.summary, intent.beforeSnapshot(), afterSnapshot(actor, target, operation, before, intent.afterSnapshot()),
            actor.crossTenant(), actor.sourceTenantCode(), Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
        scope.freezeForAudit(target, actor, intent);
        target.deferAudit(new PreparedAudit(this, scope, target, row, pending.completed));
    }

    public static final class PendingAudit {
        private final TenantExternalVoucherAuditWriter owner;
        private final ExternalVoucherWriteScope scope;
        private final VoucherWriteTarget target;
        private final AtomicBoolean completed;
        private boolean used;
        private PendingAudit(TenantExternalVoucherAuditWriter owner, ExternalVoucherWriteScope scope,
            VoucherWriteTarget target, AtomicBoolean completed) {
            this.owner = owner;
            this.scope = scope;
            this.target = target;
            this.completed = completed;
        }
    }

    /** 仅保留本次外部单据事务中已完成的凭证事实及其封闭追加能力。 */
    public static final class PreparedAudit {
        private final TenantExternalVoucherAuditWriter owner;
        private final ExternalVoucherWriteScope scope;
        private final VoucherWriteTarget target;
        private final TenantAuditEventRow row;
        private final AtomicBoolean completed;
        private boolean registered;

        private PreparedAudit(TenantExternalVoucherAuditWriter owner, ExternalVoucherWriteScope scope,
            VoucherWriteTarget target, TenantAuditEventRow row, AtomicBoolean completed) {
            this.owner = owner;
            this.scope = scope;
            this.target = target;
            this.row = row;
            this.completed = completed;
        }

        public void registerFor(VoucherWriteTarget supplied) {
            if (target != supplied || registered || completed.get()) throw new IllegalStateException("凭证审计登记无效");
            scope.requireFrozenAudit(supplied);
            registered = true;
        }

        public void appendFor(VoucherWriteTarget supplied) {
            if (target != supplied || !registered || completed.get()
                || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                    .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())) {
                throw new IllegalStateException("凭证审计收尾无效");
            }
            scope.requireFrozenAudit(supplied);
            var mapper = owner.boundMapper(scope);
            if (!List.of(1).equals(withSql(scope, () -> mapper.lockIdentity(scope)))) {
                throw new IllegalStateException("凭证审计锁锚不可用");
            }
            scope.confirmAuditIdentityLock();
            var source = scope.sourceForAuditComparison();
            Long previousEventId = source == null ? null : TenantAuditSourceComparison.findReusableEvent(row, source,
                cursor -> withSql(scope, () -> mapper.findArchivedSources(scope, cursor)),
                cursor -> withSql(scope, () -> mapper.findSourceCandidates(scope, cursor)));
            if (previousEventId != null) {
                throw new IllegalStateException("新签发的凭证业务编号已存在同源审计");
            }
            if (withSql(scope, () -> mapper.appendSuccess(scope, row)) != 1) {
                throw new IllegalStateException("凭证同事务审计追加行数不符");
            }
            scope.requireAuditSession(owner.sessions);
            scope.requireFrozenAudit(supplied);
            completed.set(true);
        }

        public void close() { scope.close(); }
    }

    private TenantExternalVoucherAuditMapper boundMapper(ExternalVoucherWriteScope scope) {
        scope.requireAuditSession(sessions);
        return sessions.getMapper(TenantExternalVoucherAuditMapper.class);
    }

    private static String afterSnapshot(AuditIdentity actor, VoucherWriteTarget target, Operation operation,
        VoucherResponse before, String sourceSnapshot) {
        ObjectNode snapshot;
        try {
            if (!(JSON.readTree(sourceSnapshot) instanceof ObjectNode parsed)) {
                throw new IllegalStateException("凭证审计来源快照无效");
            }
            snapshot = parsed;
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("凭证审计来源快照无效");
        }
        if (operation == Operation.RED_REVERSAL && target.expectedVoucherId() != null) {
            snapshot.put("reversesVoucherId", target.expectedVoucherId());
        } else if (operation == Operation.CREATE_DRAFT && target.expectedVoucherId() != null) {
            snapshot.put("replacesVoucherId", target.expectedVoucherId());
        }
        ObjectNode source = snapshot.putObject("source");
        boolean externalApi = actor.actorKind().equals("EXTERNAL_API");
        source.put("kind", externalApi ? "EXTERNAL_API" : "INTERNAL_EXTERNAL_RECOVERY");
        if (externalApi) {
            source.put("source", actor.sourceCode());
            source.put("clientId", actor.clientId());
            source.put("credentialId", actor.credentialId());
        }
        source.put("documentId", target.documentId());
        if (target.sourceEventId() != null) source.put("sourceEventId", target.sourceEventId());
        source.put("sourceNo", target.sourceNo());
        source.put("requestId", target.requestId());
        source.put("documentType", target.documentType());
        if (before != null && operation == Operation.UPDATE) {
            snapshot.put("priorVoucherId", before.voucherId());
        }
        return writeJson(snapshot);
    }

    private static String writeJson(ObjectNode value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("凭证审计快照序列化失败");
        }
    }

    private static long requirePositiveLong(BigInteger value) {
        if (value == null || value.signum() <= 0 || value.bitLength() > 63) {
            throw new IllegalStateException("凭证审计编号不是正长整型");
        }
        return value.longValueExact();
    }

    private static <T> T withSql(ExternalVoucherWriteScope scope, Supplier<T> query) {
        scope.beforeSql();
        Throwable failure = null;
        try {
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            try {
                scope.afterSql();
            } catch (RuntimeException | Error afterFailure) {
                if (failure == null) throw afterFailure;
                if (failure != afterFailure) failure.addSuppressed(afterFailure);
            }
        }
    }

    public enum Operation {
        CREATE("CREATE", "外部单据新增凭证"),
        CREATE_DRAFT("CREATE_DRAFT", "外部单据创建替代凭证草稿"),
        UPDATE("UPDATE", "外部单据更新凭证"),
        VOID("VOID", "外部单据作废凭证"),
        RED_REVERSAL("RED_REVERSAL", "外部单据红字冲销凭证");

        private final String actionType;
        private final String summary;

        Operation(String actionType, String summary) {
            this.actionType = actionType;
            this.summary = summary;
        }
    }
}
