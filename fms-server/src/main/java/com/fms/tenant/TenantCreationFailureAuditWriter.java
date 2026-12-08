package com.fms.tenant;

import java.math.BigInteger;
import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 原创建阶段结束并释放资源后，单次追加公共失败安全事件。 */
@Service
public final class TenantCreationFailureAuditWriter {
    private final PlatformIdentityAuditMapper mapper;
    private final TenantCreationReservationMapper reservations;
    private final TenantLifecycleFenceRepository lifecycleFence;
    private final DataSource primaryDataSource;
    private final TransactionTemplate auditTransaction;

    public TenantCreationFailureAuditWriter(PlatformIdentityAuditMapper mapper,
        TenantCreationReservationMapper reservations, TenantLifecycleFenceRepository lifecycleFence,
        PlatformTransactionManager transactionManager, DataSource primaryDataSource) {
        this.mapper = Objects.requireNonNull(mapper);
        this.reservations = Objects.requireNonNull(reservations);
        this.lifecycleFence = Objects.requireNonNull(lifecycleFence);
        this.primaryDataSource = Objects.requireNonNull(primaryDataSource);
        this.auditTransaction = new TransactionTemplate(Objects.requireNonNull(transactionManager));
        this.auditTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.auditTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.auditTransaction.setReadOnly(false);
    }

    public void append(TenantService.TenantCreationFailureIntent intent) {
        Objects.requireNonNull(intent);
        requireOutsideOriginalTransaction();
        try {
            Long eventId = auditTransaction.execute(status -> {
                if (intent.reservationId() != null) verifyPreparingReservation(intent);
                TenantService.TenantCreationFailureAuditAppendScope scope = intent.openAppendScope(primaryDataSource);
                try {
                    BigInteger generated = mapper.allocateTenantCreationFailureId(scope);
                    if (generated == null || generated.signum() <= 0 || generated.bitLength() > 63) {
                        throw new IllegalStateException("创建失败审计事件键无效");
                    }
                    TenantCreationFailureAuditRow row = new TenantCreationFailureAuditRow(
                        generated.longValue(), scope.getOperatorUserId(),
                        scope.getOperatorUsername(), scope.getOperatorRealName(), scope.getClientIp(),
                        scope.getTargetType(), scope.getTargetCode(), scope.getChangeSummary(), scope.getOccurredAtIso()
                    );
                    if (!List.of(1).equals(mapper.lockTenantCreationFailureIdentity(scope))) {
                        throw new IllegalStateException("创建失败审计身份锁不可用");
                    }
                    if (mapper.appendTenantCreationFailure(scope, row) != 1) {
                        throw new IllegalStateException("创建失败审计追加行数不符");
                    }
                    return generated.longValue();
                } finally {
                    scope.close();
                }
            });
            if (eventId == null || eventId <= 0) throw new IllegalStateException("创建失败审计未确认");
        } catch (RuntimeException failed) {
            throw new TenantLifecycleFenceException("企业创建失败审计未确认");
        }
    }

    private void verifyPreparingReservation(TenantService.TenantCreationFailureIntent intent) {
        String code = intent.reservationTenantCode();
        if (code == null || code.isBlank() || intent.operationId() == null) {
            throw new TenantLifecycleFenceException("创建失败审计预留索引无效");
        }
        lifecycleFence.lockCodeForCreate(code);
        TenantCreationReservationRow row = reservations.findForUpdate(intent.operationId());
        if (row == null || !Objects.equals(intent.reservationId(), row.getId())
            || !code.equals(row.getTenantCode())
            || !Objects.equals(intent.createdByUserId(), row.getCreatedByUserId())
            || !"PREPARING".equals(row.getState())) {
            throw new TenantLifecycleFenceException("创建失败审计目标预留已变化");
        }
    }

    private void requireOutsideOriginalTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive()
            || TransactionSynchronizationManager.isSynchronizationActive()
            || TransactionSynchronizationManager.hasResource(primaryDataSource)) {
            throw new TenantLifecycleFenceException("创建失败审计必须在原阶段结束及资源释放后追加");
        }
    }
}
