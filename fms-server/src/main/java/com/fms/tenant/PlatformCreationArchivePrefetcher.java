package com.fms.tenant;

import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.audit.CrossTenantBusinessReadAuditService.VoucherArchiveSource;
import com.fms.audit.CrossTenantBusinessReadAuditService.Command;
import com.fms.audit.TenantAuditArchiveMapper;
import com.fms.audit.TenantAuditEventRow;
import com.fms.asset.AssetDepreciationTaskService.DepreciationArchiveSource;
import com.fms.asset.AssetCategoryStatusReceipts;
import com.fms.asset.AssetLabelOperationReceipts;
import com.fms.external.ExternalSystemOperationReceipts;
import com.fms.auxiliary.AuxiliaryRuleOperationReceipts;
import com.fms.crossauth.CrossTenantAuthorizationService.AssignmentAuditArchiveSource;
import com.fms.crossauth.CrossTenantAuthorizationService.EditReceiptAuditProof;
import com.fms.crossauth.CrossTenantAuthorizationService.ExpirationArchiveSource;
import com.fms.crossauth.CrossTenantAuthorizationService.RelationAuditArchiveSource;
import com.fms.crossauth.CrossTenantAuthorizationService.RevocationAuditProof;
import com.fms.auth.AuthService;
import com.fms.fund.BankReconciliationService.BankArchiveSource;
import com.fms.fund.FundVoucherAutomationService.ManualTaskArchiveSource;
import com.fms.fund.FundVoucherAutomationService.ScheduledFundArchiveSource;
import com.fms.report.FinancialReportService.ReportEventArchiveSource;
import com.fms.report.ReportTemplateService.SystemTemplateAuditArchivePlan;
import com.fms.subject.AccountingSubjectService.SystemSubjectCopyArchiveSource;
import com.fms.tenant.TenantArchiveService.CrossAuthorizationCloseIntent;
import com.fms.tenant.TenantArchiveService.LifecycleReadPin;
import com.fms.tenant.TenantArchiveService.LifecycleRelationArchiveSource;
import com.fms.voucher.VoucherSelectedExportReceipts;
import com.fms.voucher.VoucherService.HomeVoucherArchiveSource;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.HexFormat;
import java.util.function.Function;
import java.util.function.LongPredicate;
import javax.sql.DataSource;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.flywaydb.core.internal.resolver.ChecksumCalculator;
import org.flywaydb.core.internal.resource.StringResource;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 固定审计来源的归档预取；载荷只在来源事务及SQL锁之外读取。 */
@Service
public final class PlatformCreationArchivePrefetcher {
    private final DataSource source;
    private final SqlSessionTemplate sessions;
    private final TransactionTemplate pinTransaction;
    private TenantLifecycleFenceRepository lifecycle;

    @Autowired
    void setLifecycle(TenantLifecycleFenceRepository lifecycle) {
        this.lifecycle = Objects.requireNonNull(lifecycle);
    }

    public PlatformCreationArchivePrefetcher(DataSource source, SqlSessionTemplate sessions,
        PlatformTransactionManager transactionManager) {
        this.source = Objects.requireNonNull(source);
        this.sessions = Objects.requireNonNull(sessions);
        this.pinTransaction = new TransactionTemplate(Objects.requireNonNull(transactionManager));
        this.pinTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.pinTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.pinTransaction.setReadOnly(false);
    }

    Prepared prefetch(TenantService.CreationAuditPrefetchSource proof) {
        long reservationId = proof.reservationId();
        return prefetch(new Scope(proof::requireCurrent, source, sessions,
            new AuditEventIdentity("tenant.creation.reservation.v1", Long.toString(reservationId), null), reservationId, null));
    }

    Prepared prefetch(SystemSubjectCopyArchiveSource proof) {
        return prefetch(new Scope(proof::requireCurrent, source, sessions, proof.identity(), null, proof));
    }

    Prepared prefetch(SystemTemplateAuditArchivePlan proof) {
        return prefetch(new Scope(proof::requireCurrent, source, sessions, proof.identity(), null, proof));
    }

    Prepared prefetch(AuthService.RecoveryAuditArchiveSource proof) {
        return prefetch(new Scope(proof::requireCurrent, source, sessions, proof.identity(), null, proof, SourceTable.IDENTITY));
    }

    public TenantVoucherArchive prefetchTenantVoucher(VoucherArchiveSource proof) {
        if (proof == null) throw invalid();
        return new TenantVoucherArchive(proof, prefetch(new Scope(proof::requireCurrent, source, sessions,
            proof.identity(), null, proof, SourceTable.TENANT_EVENT, proof.tenantId(), proof.tenantCode())));
    }

    public final class TenantVoucherArchive {
        private final VoucherArchiveSource proof;
        private final Prepared prepared;

        private TenantVoucherArchive(VoucherArchiveSource proof, Prepared prepared) {
            this.proof = proof;
            this.prepared = prepared;
        }

        public Long reusable(Command command, Function<Long, List<TenantAuditEventRow.StoredEvent>> loadPage) {
            proof.requireCurrent();
            if (command == null || !proof.matchesCommand(command)) throw invalid();
            var proposed = PlatformAuditIdentityComparison.proposedTenantEvent(command.getRow(), command.getSourceColumns());
            return prepared.findReusable(proposed, command::requireArchiveComparison, loadPage,
                row -> PlatformAuditIdentityComparison.tenantEvent(row, proof.tenantId(), proof.tenantCode()));
        }
    }

    public HomeVoucherArchive prefetchHomeVoucher(HomeVoucherArchiveSource proof) {
        if (proof == null) throw invalid();
        return new HomeVoucherArchive(proof, prefetch(new Scope(proof::requireCurrent, source, sessions,
            proof.identity(), null, proof, SourceTable.TENANT_EVENT, proof.tenantId(), proof.tenantCode())));
    }

    public final class HomeVoucherArchive {
        private final HomeVoucherArchiveSource proof;
        private final Prepared prepared;

        private HomeVoucherArchive(HomeVoucherArchiveSource proof, Prepared prepared) {
            this.proof = proof;
            this.prepared = prepared;
        }

        public Long reusable(TenantTableRouteService.VoucherAuditAppendScope appendScope, TenantAuditEventRow row,
            Function<Long, List<TenantAuditEventRow.StoredEvent>> loadPage) {
            var columns = appendScope.getSourceColumns();
            if (!Objects.equals(columns.tenantOwnerId(), proof.tenantId()) || !proof.tenantCode().equals(row.tenantCode())) {
                throw invalid();
            }
            return prepared.findReusable(PlatformAuditIdentityComparison.proposedTenantEvent(row, columns),
                () -> TenantTableRouteService.VoucherAuditAppendScope.requireForIdentityComparisonSql(appendScope),
                loadPage, stored -> PlatformAuditIdentityComparison.tenantEvent(stored, proof.tenantId(), proof.tenantCode()));
        }
    }

    public TenantBusinessArchive prefetchBankReconciliation(BankArchiveSource proof) {
        if (proof == null) throw invalid();
        return new TenantBusinessArchive(prefetch(new Scope(proof::requireCurrent, source, sessions,
            proof.identity(), null, proof, SourceTable.TENANT_EVENT, proof.tenantId(), proof.tenantCode())));
    }

    public TenantBusinessArchive prefetchAuxiliaryRuleOperation(AuxiliaryRuleOperationReceipts.Source proof) {
        if (proof == null) throw invalid();
        return new TenantBusinessArchive(prefetch(new Scope(proof::requireCurrent, source, sessions,
            proof.identity(), null, proof, SourceTable.TENANT_EVENT, proof.tenantId(), proof.tenantCode())));
    }

    public TenantBusinessArchive prefetchAssetCategoryStatus(AssetCategoryStatusReceipts.Source proof) {
        if (proof == null) throw invalid();
        return new TenantBusinessArchive(prefetch(new Scope(proof::requireCurrent, source, sessions,
            proof.identity(), null, proof, SourceTable.TENANT_EVENT, proof.tenantId(), proof.tenantCode())));
    }

    public TenantBusinessArchive prefetchAssetLabelOperation(AssetLabelOperationReceipts.Source proof) {
        if (proof == null) throw invalid();
        try {
            return new TenantBusinessArchive(prefetch(new Scope(proof::requireCurrent, source, sessions,
                proof.identity(), null, proof, SourceTable.TENANT_EVENT, proof.tenantId(), proof.tenantCode())));
        } catch (IllegalStateException unavailable) {
            throw new TenantLifecycleFenceException("资产标签原操作归档证据不可核", unavailable);
        }
    }

    public TenantBusinessArchive prefetchExternalSystemOperation(ExternalSystemOperationReceipts.Source proof) {
        if (proof == null) throw invalid();
        try {
            return new TenantBusinessArchive(prefetch(new Scope(proof::requireCurrent, source, sessions,
                proof.identity(), null, proof, SourceTable.TENANT_EVENT, proof.tenantId(), proof.tenantCode())));
        } catch (IllegalStateException unavailable) {
            throw new TenantLifecycleFenceException("来源系统原请求归档覆盖不可核", unavailable);
        }
    }

    public TenantBusinessArchive prefetchVoucherSelectedExport(VoucherSelectedExportReceipts.Source proof) {
        if (proof == null) throw invalid();
        return new TenantBusinessArchive(prefetch(new Scope(proof::requireCurrent, source, sessions,
            proof.identity(), null, proof, SourceTable.TENANT_EVENT, proof.tenantId(), proof.tenantCode())));
    }

    public TenantBusinessArchive prefetchManualFundTask(ManualTaskArchiveSource proof) {
        if (proof == null) throw invalid();
        return new TenantBusinessArchive(prefetch(new Scope(proof::requireCurrent, source, sessions,
            proof.identity(), null, proof, SourceTable.TENANT_EVENT, proof.tenantId(), proof.tenantCode())));
    }

    public TenantBusinessArchive prefetchScheduledFundTask(ScheduledFundArchiveSource proof) {
        if (proof == null) throw invalid();
        return new TenantBusinessArchive(prefetch(new Scope(proof::requireCurrent, source, sessions,
            proof.identity(), null, proof, SourceTable.TENANT_EVENT, proof.tenantId(), proof.tenantCode())));
    }

    public TenantBusinessArchive prefetchPeriodCloseResult(com.fms.period.AccountingPeriodCloseCoordinator.Command command) {
        if (command == null) throw invalid();
        return new TenantBusinessArchive(prefetch(new Scope(command::requireArchiveSource, source, sessions,
            command.archiveIdentity(), null, command, SourceTable.TENANT_EVENT, command.sourceTenantId(),
            command.sourceTenantCode())));
    }

    public TenantBusinessArchive prefetchReportEvent(ReportEventArchiveSource proof) {
        if (proof == null) throw invalid();
        return new TenantBusinessArchive(prefetch(new Scope(proof::requireCurrent, source, sessions,
            proof.identity(), null, proof, SourceTable.TENANT_EVENT, proof.tenantId(), proof.tenantCode())));
    }

    public TenantBusinessArchive prefetchDepreciation(DepreciationArchiveSource proof) {
        if (proof == null) throw invalid();
        return new TenantBusinessArchive(prefetch(new Scope(proof::requireCurrent, source, sessions,
            proof.identity(), null, proof, SourceTable.TENANT_EVENT, proof.tenantId(), proof.tenantCode())));
    }

    public TenantBusinessArchive prefetchCrossAuthorization(RelationAuditArchiveSource proof) {
        if (proof == null) throw invalid();
        return new TenantBusinessArchive(prefetch(new Scope(proof::requireCurrent, source, sessions,
            proof.identity(), null, proof, SourceTable.TENANT_EVENT, proof.tenantId(), proof.tenantCode())));
    }

    public TenantBusinessArchive prefetchCrossAuthorizationAssignment(AssignmentAuditArchiveSource proof) {
        if (proof == null) throw invalid();
        return new TenantBusinessArchive(prefetch(new Scope(proof::requireCurrent, source, sessions,
            proof.identity(), null, proof, SourceTable.TENANT_EVENT, proof.tenantId(), proof.tenantCode())));
    }

    public TenantBusinessArchive prefetchCrossAuthorizationExpiration(ExpirationArchiveSource proof) {
        if (proof == null) throw invalid();
        return new TenantBusinessArchive(prefetch(new Scope(proof::requireCurrent, source, sessions,
            proof.identity(), null, proof, SourceTable.TENANT_EVENT, proof.tenantId(), proof.tenantCode())));
    }

    TenantBusinessArchive prefetchCrossAuthorizationLifecycle(LifecycleRelationArchiveSource proof) {
        if (proof == null) throw invalid();
        return new TenantBusinessArchive(prefetch(new Scope(proof::requireCurrent, source, sessions,
            proof.identity(), null, proof, SourceTable.TENANT_EVENT, proof.tenantId(), proof.tenantCode())));
    }

    public final class TenantBusinessArchive {
        private final Prepared prepared;

        private TenantBusinessArchive(Prepared prepared) {
            this.prepared = prepared;
        }

        public Long reusable(TenantTableRouteService.BusinessAuditAppendScope appendScope, TenantAuditEventRow row,
            TenantTableRouteService.AuditSourceColumns columns,
            Function<Long, List<TenantAuditEventRow.StoredEvent>> loadPage) {
            return reusable(row, columns, () -> appendScope.requireArchiveComparison(columns), loadPage);
        }

        public Long reusable(TenantTableRouteService.ScheduledTaskScope appendScope, TenantAuditEventRow row,
            Function<Long, List<TenantAuditEventRow.StoredEvent>> loadPage) {
            return reusable(row, appendScope.sourceForComparison(), () -> appendScope.requireArchiveComparison(row), loadPage);
        }

        public Long previewReference(TenantTableRouteService.CrossAuthorizationAuditAppendScope appendScope,
            TenantAuditEventRow row, Function<Long, List<TenantAuditEventRow.StoredEvent>> loadPage) {
            return previewReference(row, appendScope.sourceForComparison(), loadPage);
        }

        public Long reusable(TenantTableRouteService.CrossAuthorizationAuditAppendScope appendScope,
            TenantAuditEventRow row, Function<Long, List<TenantAuditEventRow.StoredEvent>> loadPage) {
            var columns = appendScope.sourceForComparison();
            return reusable(row, columns, () -> appendScope.requireArchiveComparison(columns), loadPage);
        }

        public Long previewReference(TenantTableRouteService.CrossAuthorizationExpirationAuditAppendScope appendScope,
            TenantAuditEventRow row, Function<Long, List<TenantAuditEventRow.StoredEvent>> loadPage) {
            requireExpirationSource(appendScope);
            return previewReference(row, appendScope.sourceForComparison(), loadPage);
        }

        public Long reusable(TenantTableRouteService.CrossAuthorizationExpirationAuditAppendScope appendScope,
            TenantAuditEventRow row, Function<Long, List<TenantAuditEventRow.StoredEvent>> loadPage) {
            requireExpirationSource(appendScope);
            var columns = appendScope.sourceForComparison();
            return reusable(row, columns, () -> appendScope.requireArchiveComparison(columns), loadPage);
        }

        private void requireExpirationSource(TenantTableRouteService.CrossAuthorizationExpirationAuditAppendScope appendScope) {
            if (!(prepared.scope.sourceProof instanceof ExpirationArchiveSource proof)) throw invalid();
            appendScope.requireArchiveSource(proof);
        }

        private Long previewReference(TenantAuditEventRow row, TenantTableRouteService.AuditSourceColumns columns,
            Function<Long, List<TenantAuditEventRow.StoredEvent>> loadPage) {
            var scope = requireTenantBusinessSource(row, columns);
            return prepared.preview(PlatformAuditIdentityComparison.proposedTenantEvent(row, columns), loadPage,
                stored -> PlatformAuditIdentityComparison.tenantEvent(stored, scope.ownerId, scope.tenantCode));
        }

        public void lockRevocationReplay(RevocationAuditProof proof) {
            prepared.lockRevocationReplay(proof);
        }

        public String readCrossAuthorizationEditReceipt(EditReceiptAuditProof proof) {
            if (proof == null || !(prepared.scope.sourceProof instanceof RelationAuditArchiveSource source)) throw invalid();
            prepared.lockReplay(() -> proof.requireCurrent(sessions, source));
            var event = prepared.readExactReplay();
            if (event == null) return null;
            var tenant = event.tenantFacts();
            if (tenant == null || !Integer.valueOf(1).equals(event.schemaVersion()) || !"USER".equals(event.actorKind())
                || !"13".equals(event.moduleCode()) || !"跨企业授权".equals(event.targetType())
                || !"CROSS_AUTH_EDIT_RESULT".equals(event.actionType()) || !event.actionType().equals(event.changeSummary())
                || !event.afterState().isObject() || !proof.matches(event.targetCode(), event.actionType(),
                    event.operatorUserId(), tenant.tenantCode(), tenant.sourceTenantCode())) throw invalid();
            return event.afterState().toString();
        }

        public String readAuxiliaryRuleOperationReceipt(AuxiliaryRuleOperationReceipts.Locked proof) {
            if (proof == null || !(prepared.scope.sourceProof instanceof AuxiliaryRuleOperationReceipts.Source source)) {
                throw invalid();
            }
            prepared.lockReplay(() -> proof.requireCurrent(sessions, source));
            var event = prepared.readExactReplay();
            if (event == null) return null;
            var tenant = event.tenantFacts();
            if (tenant == null || !Integer.valueOf(0).equals(tenant.crossTenant())
                || !Integer.valueOf(1).equals(event.schemaVersion()) || !"USER".equals(event.actorKind())
                || !"05".equals(event.moduleCode()) || !source.action().targetType().equals(event.targetType())
                || !AuxiliaryRuleOperationReceipts.AUDIT_ACTION.equals(event.changeSummary()) || !event.afterState().isObject()
                || !proof.matches(event.targetCode(), event.actionType(), event.operatorUserId(), tenant.tenantCode(),
                    tenant.sourceTenantCode())) throw invalid();
            return event.afterState().toString();
        }

        public String readAssetCategoryStatusReceipt(AssetCategoryStatusReceipts.Locked proof) {
            if (proof == null || !(prepared.scope.sourceProof instanceof AssetCategoryStatusReceipts.Source source)) {
                throw invalid();
            }
            prepared.lockReplay(() -> proof.requireCurrent(sessions, source));
            var event = prepared.readExactReplay();
            if (event == null) return null;
            var tenant = event.tenantFacts();
            if (tenant == null || !Integer.valueOf(0).equals(tenant.crossTenant())
                || !Integer.valueOf(1).equals(event.schemaVersion()) || !"USER".equals(event.actorKind())
                || !"11".equals(event.moduleCode()) || !AssetCategoryStatusReceipts.TARGET_TYPE.equals(event.targetType())
                || !AssetCategoryStatusReceipts.AUDIT_ACTION.equals(event.actionType())
                || !AssetCategoryStatusReceipts.AUDIT_ACTION.equals(event.changeSummary()) || !event.afterState().isObject()
                || !proof.matches(event.targetCode(), event.actionType(), event.operatorUserId(), tenant.tenantCode(),
                    tenant.sourceTenantCode())) throw invalid();
            return event.afterState().toString();
        }

        public String readAssetLabelOperationReceipt(AssetLabelOperationReceipts.Locked proof) {
            if (proof == null || !(prepared.scope.sourceProof instanceof AssetLabelOperationReceipts.Source source)) {
                throw invalid();
            }
            try {
                prepared.lockReplay(() -> proof.requireCurrent(sessions, source));
                var event = prepared.readExactReplay();
                if (event == null) return null;
                var tenant = event.tenantFacts();
                if (tenant == null || !Integer.valueOf(0).equals(tenant.crossTenant())
                    || !Integer.valueOf(1).equals(event.schemaVersion()) || !"USER".equals(event.actorKind())
                    || !"11".equals(event.moduleCode()) || !AssetLabelOperationReceipts.TARGET_TYPE.equals(event.targetType())
                    || !AssetLabelOperationReceipts.AUDIT_ACTION.equals(event.changeSummary()) || !event.afterState().isObject()
                    || !proof.matches(event.targetCode(), event.actionType(), event.operatorUserId(), tenant.tenantCode(),
                        tenant.sourceTenantCode())) throw invalid();
                return event.afterState().toString();
            } catch (IllegalStateException unavailable) {
                throw new TenantLifecycleFenceException("资产标签原操作收据证据不可核", unavailable);
            }
        }

        public String readExternalSystemOperationReceipt(ExternalSystemOperationReceipts.Locked proof) {
            if (proof == null || !(prepared.scope.sourceProof instanceof ExternalSystemOperationReceipts.Source source)) throw invalid();
            try {
                prepared.lockReplay(() -> proof.requireCurrent(sessions, source));
                var event = prepared.readExactReplay();
                if (event == null) return null;
                var tenant = event.tenantFacts();
                if (tenant == null || !Integer.valueOf(0).equals(tenant.crossTenant())
                    || !Integer.valueOf(1).equals(event.schemaVersion()) || !"USER".equals(event.actorKind())
                    || !"17".equals(event.moduleCode()) || !ExternalSystemOperationReceipts.TARGET_TYPE.equals(event.targetType())
                    || !ExternalSystemOperationReceipts.AUDIT_ACTION.equals(event.changeSummary())
                    || !event.beforeState().isObject() || !event.afterState().isObject()
                    || !proof.matches(event.targetCode(), event.actionType(), event.operatorUserId(), tenant.tenantCode(),
                        tenant.sourceTenantCode())) throw invalid();
                var envelope = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
                envelope.set("before", event.beforeState());
                envelope.set("after", event.afterState());
                return envelope.toString();
            } catch (IllegalStateException unavailable) {
                throw new TenantLifecycleFenceException("来源系统原操作收据证据不可核", unavailable);
            }
        }

        public String readVoucherSelectedExportReceipt(VoucherSelectedExportReceipts.Locked proof) {
            if (proof == null || !(prepared.scope.sourceProof instanceof VoucherSelectedExportReceipts.Source source)) {
                throw invalid();
            }
            prepared.lockReplay(() -> proof.requireCurrent(sessions, source));
            var event = prepared.readExactReplay();
            if (event == null) return null;
            var tenant = event.tenantFacts();
            if (tenant == null || !Integer.valueOf(0).equals(tenant.crossTenant())
                || !Integer.valueOf(1).equals(event.schemaVersion()) || !"USER".equals(event.actorKind())
                || !"07".equals(event.moduleCode()) || !VoucherSelectedExportReceipts.TARGET_TYPE.equals(event.targetType())
                || !VoucherSelectedExportReceipts.AUDIT_ACTION.equals(event.actionType())
                || !VoucherSelectedExportReceipts.AUDIT_ACTION.equals(event.changeSummary()) || !event.afterState().isObject()
                || !proof.matches(event.targetCode(), event.actionType(), event.operatorUserId(), tenant.tenantCode(),
                    tenant.sourceTenantCode())) throw invalid();
            return event.afterState().toString();
        }

        // DELETE清理本企业安装登记前，在同一父事务取得归档结构的来源证明。
        void bindLifecycleDeleteInstallation(CrossAuthorizationCloseIntent parent) {
            var scope = prepared.scope;
            if (scope.phase != Phase.READY || scope.lifecycleDelete != null) throw invalid();
            scope.lifecycleDelete = parent;
            scope.phase = Phase.LIFECYCLE_INSTALLATION;
            boolean verified = false;
            try {
                requireTenantArchiveVersion(sessions.getMapper(PlatformCreationArchiveMapper.class), scope);
                verified = true;
            } finally {
                scope.phase = Phase.READY;
                if (!verified) scope.lifecycleDelete = null;
            }
        }

        LifecycleReadPin lifecycleReadPin(LifecycleRelationArchiveSource source) {
            var scope = prepared.scope;
            scope.requireNoTransaction();
            if (scope.sourceProof != source || scope.phase != Phase.READY) throw invalid();
            if (scope.objects.isEmpty()) return null;
            return new LifecycleReadPin(scope.ownerId, scope.objects.getFirst().objectId(), HexFormat.of().formatHex(scope.pinId));
        }

        public boolean confirmsRevocation(RevocationAuditProof proof, LongPredicate matchesReference) {
            var event = prepared.readRevocation(proof);
            if (event == null) return !proof.expectsEvent();
            var tenant = event.tenantFacts();
            return proof.expectsEvent() && Integer.valueOf(1).equals(event.schemaVersion()) && tenant != null
                && "USER".equals(event.actorKind()) && "13".equals(event.moduleCode()) && "跨企业授权".equals(event.targetType())
                && Objects.equals(event.actionType(), event.changeSummary())
                && proof.matches(event.targetCode(), event.actionType(), event.operatorUserId(), event.occurredAtIso(),
                    tenant.tenantCode(), tenant.sourceTenantCode(), event.beforeState(), event.afterState())
                && matchesReference.test(event.eventId());
        }

        private Long reusable(TenantAuditEventRow row, TenantTableRouteService.AuditSourceColumns columns,
            Runnable requireFinalScope, Function<Long, List<TenantAuditEventRow.StoredEvent>> loadPage) {
            var scope = requireTenantBusinessSource(row, columns);
            return prepared.findReusable(PlatformAuditIdentityComparison.proposedTenantEvent(row, columns),
                requireFinalScope, loadPage,
                stored -> PlatformAuditIdentityComparison.tenantEvent(stored, scope.ownerId, scope.tenantCode));
        }

        private Scope requireTenantBusinessSource(TenantAuditEventRow row, TenantTableRouteService.AuditSourceColumns columns) {
            var scope = prepared.scope;
            if (columns == null || !Objects.equals(columns.tenantOwnerId(), scope.ownerId)
                || !scope.tenantCode.equals(row.tenantCode())) {
                throw invalid();
            }
            return scope;
        }
    }

    private Prepared prefetch(Scope scope) {
        try {
            scope.requireNoTransaction();
            if (scope.sourceTable != SourceTable.TENANT_EVENT) scope.origin = readOrigin(scope.sourceTable);
            scope.phase = Phase.PIN;
            Evidence capture = pinTransaction.execute(status -> {
                var mapper = sessions.getMapper(PlatformCreationArchiveMapper.class);
                if (scope.sourceTable == SourceTable.TENANT_EVENT) lockCurrentTenant(scope);
                if (!List.of(1).equals(mapper.lockIdentity(scope))) throw invalid();
                scope.guardHeld = true;
                Evidence captured = scan(mapper, scope);
                scope.objects = captured.object() == null ? List.of() : List.of(captured.object());
                for (var object : scope.objects) {
                    if (object.objectId() == null || !List.of(object.objectId()).equals(mapper.lockObjectForPin(scope, object))) {
                        throw invalid();
                    }
                }
                for (var object : scope.objects) {
                    if (mapper.insertPin(scope, object, scope.pinId, scope.queryKey) != 1) throw invalid();
                }
                return captured;
            });
            if (capture == null) throw invalid();
            scope.phase = Phase.OBJECT_READ;
            scope.requireNoTransaction();
            var mapper = sessions.getMapper(PlatformCreationArchiveMapper.class);
            List<PlatformAuditIdentityComparison.Event> events = capture.object() == null ? List.of()
                : List.of(PlatformCreationArchiveVerification.readCandidate(capture.batch(), capture.object(), capture.index(),
                    scope.sourceTable, scope.tenantCode, new ObjectChunks(mapper, scope, capture.object())));
            scope.requireNoTransaction();
            scope.phase = Phase.READY;
            return new Prepared(scope, capture, events);
        } catch (RuntimeException failure) {
            scope.phase = Phase.CLOSED;
            throw invalid();
        }
    }

    private void lockCurrentTenant(Scope scope) {
        Scope.requirePinTransaction(scope);
        if (lifecycle == null || lifecycle.lockDataSource() != source) throw invalid();
        lifecycle.lockExistingCodeForShare(scope.tenantCode);
        TenantLifecycleFenceState fence = lifecycle.lockForShare(scope.tenantCode);
        TenantDirectoryRow directory = sessions.getMapper(TenantDirectoryMapper.class).findDirectoryById(scope.ownerId);
        if (fence == null || fence.tenantId() != scope.ownerId || fence.status() == null || directory == null
            || !scope.tenantCode.equals(directory.getTenantCode()) || !fence.status().name().equals(directory.getStatus())
            || (fence.status() != TenantStatus.enabled
                && !(fence.status() == TenantStatus.disabled && (scope.sourceProof instanceof ExpirationArchiveSource
                    || scope.sourceProof instanceof LifecycleRelationArchiveSource)))) {
            throw invalid();
        }
        directory.requireConsistent();
    }

    final class Prepared {
        private final Scope scope;
        private final Evidence snapshot;
        private final List<PlatformAuditIdentityComparison.Event> events;
        private RevocationAuditProof revocationProof;

        private Prepared(Scope scope, Evidence snapshot, List<PlatformAuditIdentityComparison.Event> events) {
            this.scope = scope;
            this.snapshot = snapshot;
            this.events = events;
        }

        Long reusableCreation(PlatformTenantBusinessAuditWriter.Scope appendScope,
            TenantService.PlatformCreationAuditIntent intent, PlatformAuditIdentityComparison.Event proposed,
            Function<Long, List<PlatformTenantBusinessAuditMapper.StoredRow>> loadOnlinePage) {
            if (intent == null || scope.creationReservationId == null) throw invalid();
            intent.requireCurrent();
            if (intent.context().getReservationId() != scope.creationReservationId) throw invalid();
            return findReusable(proposed, () -> PlatformTenantBusinessAuditWriter.Scope.requireForComparison(appendScope),
                loadOnlinePage);
        }

        Long reusableSubjectCopy(TenantTableRouteService.SystemSubjectPresetScope appendScope,
            PlatformSubjectPresetAuditMapper.Row row, SystemSubjectCopyArchiveSource proof,
            Function<Long, List<PlatformTenantBusinessAuditMapper.StoredRow>> loadOnlinePage) {
            if (proof == null || scope.sourceProof != proof) throw invalid();
            return findReusable(row.proposedEvent(),
                () -> TenantTableRouteService.SystemSubjectPresetScope.requireForAuditComparison(appendScope, row),
                loadOnlinePage);
        }

        Long reusableReportTemplate(TenantTableRouteService.SystemReportTemplateWriteScope appendScope,
            PlatformBusinessAuditMapper.ReportTemplateAuditRow row, SystemTemplateAuditArchivePlan proof,
            Function<Long, List<PlatformTenantBusinessAuditMapper.StoredRow>> loadOnlinePage) {
            if (proof == null || scope.sourceProof != proof) throw invalid();
            return findReusable(row.proposedEvent(), () -> appendScope.requireForArchiveComparison(row), loadOnlinePage);
        }

        Long reusableRecovery(AuthService.IdentityLoginAuditAppendScope appendScope, PlatformAuditIdentityComparison.Event proposed,
            AuthService.RecoveryAuditArchiveSource proof,
            Function<Long, List<PlatformIdentityAuditMapper.RecoveryCandidate>> loadOnlinePage) {
            if (proof == null || scope.sourceProof != proof) throw invalid();
            return findReusable(proposed, () -> AuthService.IdentityLoginAuditAppendScope.requireForRecoveryComparison(appendScope),
                loadOnlinePage, PlatformIdentityLoginAuditWriter::event);
        }

        private <T> Long findReusable(PlatformAuditIdentityComparison.Event proposed, Runnable requireFinalScope,
            Function<Long, List<T>> loadOnlinePage, Function<T, PlatformAuditIdentityComparison.Event> readEvent) {
            var online = new java.util.ArrayList<>(revalidate(proposed.identity(), requireFinalScope, false));
            var matching = PlatformAuditIdentityComparison.matchingOnlineEvent(proposed.identity(), loadOnlinePage, readEvent);
            if (matching != null) online.add(matching);
            Long reused = PlatformAuditIdentityComparison.reusableEventId(online, events, proposed);
            completePins();
            return reused;
        }

        // 分配修订必须在审计锚前写入真实引用。这个候选仍须在审计锚内复核。
        private <T> Long preview(PlatformAuditIdentityComparison.Event proposed, Function<Long, List<T>> loadOnlinePage,
            Function<T, PlatformAuditIdentityComparison.Event> readEvent) {
            scope.requireTransaction();
            if (scope.phase != Phase.READY || !scope.targetIdentity.sameStoredIdentity(proposed.identity())) throw invalid();
            var matching = PlatformAuditIdentityComparison.matchingOnlineEvent(proposed.identity(), loadOnlinePage, readEvent);
            return PlatformAuditIdentityComparison.reusableEventId(matching == null ? List.of() : List.of(matching), events, proposed);
        }

        private Long findReusable(PlatformAuditIdentityComparison.Event proposed, Runnable requireFinalScope,
            Function<Long, List<PlatformTenantBusinessAuditMapper.StoredRow>> loadOnlinePage) {
            return findReusable(proposed, requireFinalScope, loadOnlinePage, PlatformTenantBusinessAuditWriter::event);
        }

        private void lockRevocationReplay(RevocationAuditProof proof) {
            if (proof == null
                || !(scope.sourceProof instanceof RelationAuditArchiveSource source)) throw invalid();
            lockReplay(() -> proof.requireCurrent(sessions, source));
            revocationProof = proof;
        }

        private void lockReplay(Runnable requireFinalScope) {
            if (scope.phase != Phase.READY || scope.requireFinalScope != null) throw invalid();
            requireFinalScope.run();
            scope.requireFinalScope = requireFinalScope;
            scope.phase = Phase.REPLAY_LOCK;
            if (!List.of(1).equals(sessions.getMapper(PlatformCreationArchiveMapper.class).lockIdentity(scope))) throw invalid();
            scope.phase = Phase.READY;
        }

        private PlatformAuditIdentityComparison.Event readRevocation(RevocationAuditProof proof) {
            if (proof == null || proof != revocationProof) throw invalid();
            return readExactReplay();
        }

        private PlatformAuditIdentityComparison.Event readExactReplay() {
            var online = revalidate(scope.targetIdentity, scope.requireFinalScope, true);
            PlatformAuditIdentityComparison.Event original = events.isEmpty() ? null : events.getFirst();
            if (original != null && !scope.targetIdentity.sameStoredIdentity(original.identity())) throw invalid();
            for (var row : online) {
                if (!scope.targetIdentity.sameStoredIdentity(row.identity())
                    || original != null && !original.sameStoredReplica(row)) throw invalid();
                original = row;
            }
            completePins();
            return original;
        }

        private List<PlatformAuditIdentityComparison.Event> revalidate(PlatformAuditIdentityComparison.Identity proposed,
            Runnable requireFinalScope, boolean includeOnlineMatch) {
            if (scope.phase != Phase.READY || !scope.targetIdentity.sameStoredIdentity(proposed)) throw invalid();
            requireFinalScope.run();
            scope.requireFinalScope = requireFinalScope;
            scope.phase = Phase.FINAL;
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void suspend() { scope.phase = Phase.CLOSED; }
                @Override public void afterCompletion(int status) { scope.phase = Phase.CLOSED; }
            });
            var mapper = sessions.getMapper(PlatformCreationArchiveMapper.class);
            Evidence current = scan(mapper, scope);
            if (!sameEvidence(snapshot, current)) throw new ArchiveSnapshotChanged();
            for (var object : scope.objects) {
                List<PlatformCreationArchiveMapper.Pin> pins = mapper.activePin(scope, object, scope.pinId);
                if (pins.size() != 1 || !Arrays.equals(pins.get(0).objectVersion(), object.objectVersion())
                    || !Objects.equals(pins.get(0).deleteEpoch(), object.deleteEpoch())
                    || !Arrays.equals(pins.get(0).queryKey(), scope.queryKey)
                    || !Long.valueOf(0).equals(pins.get(0).revision())) throw invalid();
            }
            var replicas = new java.util.ArrayList<PlatformAuditIdentityComparison.Event>();
            if (current.index() != null) {
                long eventId = current.index().eventId();
                replicas.addAll(onlineEvents(mapper, scope, List.of(eventId)));
                if (replicas.size() > 1 || (!replicas.isEmpty() && replicas.getFirst().eventId() != eventId)) {
                    throw invalid();
                }
            }
            if (includeOnlineMatch && current.onlineId() != null && replicas.stream().noneMatch(
                event -> event.eventId() == current.onlineId())) {
                var matching = onlineEvents(mapper, scope, List.of(current.onlineId()));
                if (matching.size() != 1 || matching.getFirst().eventId() != current.onlineId()) throw invalid();
                replicas.add(matching.getFirst());
            }
            scope.phase = Phase.VERIFIED;
            return replicas;
        }

        private void completePins() {
            if (scope.phase != Phase.VERIFIED) throw invalid();
            var mapper = sessions.getMapper(PlatformCreationArchiveMapper.class);
            for (var object : scope.objects) {
                if (mapper.completePin(scope, object, scope.pinId) != 1) throw invalid();
            }
            scope.phase = Phase.CLOSED;
        }
    }

    public static final class ArchiveSnapshotChanged extends TenantLifecycleFenceException {
        private ArchiveSnapshotChanged() { super("审计归档候选已变化"); }
    }

    enum SourceTable {
        BUSINESS("PLATFORM_BUSINESS", "platform_business_audit_event", List.of(
            new Migration("1.18.0", "V1_18_0__platform_business_audit_event.sql",
                "EBE85F63A7FD845E7371C40A3B1D7CE2CD0D7B9767A4ECD8DFBC6CB0A7235EB2"),
            ARCHIVE_MIGRATION)),
        IDENTITY("PLATFORM_IDENTITY", "platform_identity_audit", List.of(
            new Migration("1.11.0", "V1_11_0__platform_identity_audit.sql",
                "B69E0051AFE9512880FE2B9D410A90B5093B9363C991691EBBF02D73B9285B70"),
            new Migration("1.17.0", "V1_17_0__platform_audit_source_identity.sql",
                "D2102236BFC2DE149591C224FAD729DE3C7CAB0C6EA8CC13277DDB8D208425AE"),
            ARCHIVE_MIGRATION)),
        TENANT_EVENT("TENANT_EVENT", "audit_event", List.of());

        private final String code;
        private final String onlineTable;
        private final List<Migration> migrations;

        SourceTable(String code, String onlineTable, List<Migration> migrations) {
            this.code = code;
            this.onlineTable = onlineTable;
            this.migrations = migrations;
        }

        String code() { return code; }
        String auditDomain() { return this == TENANT_EVENT ? "TENANT" : "PLATFORM"; }
    }

    private record Migration(String version, String script, String sha256) { }
    private static final Migration ARCHIVE_MIGRATION = new Migration("1.19.0", "V1_19_0__platform_audit_archive.sql",
        "DFD209353E69AFBC8AFC810F1D22AB012C164398FF8663F6C4A389A064D14823");
    private static final String TENANT_ARCHIVE_SHA = "3243626161A3903FFC762509191E736EC2995C8CAC20BFBE864F5D71FA0E8BE1";

    private static List<PlatformCreationArchiveMapper.History> history(PlatformCreationArchiveMapper mapper, Scope scope) {
        if (scope.sourceTable == SourceTable.TENANT_EVENT) {
            if (scope.lifecycleDelete == null) requireTenantArchiveVersion(mapper, scope);
            else scope.requireLifecycleDeleteInstallation();
            return List.of();
        }
        List<PlatformCreationArchiveMapper.History> history = List.copyOf(mapper.installationHistory(scope));
        if (scope.origin == null || history.size() != scope.sourceTable.migrations.size()) throw invalid();
        int lastRank = 0;
        for (int i = 0; i < history.size(); i++) {
            var migration = scope.sourceTable.migrations.get(i);
            var row = history.get(i);
            if (!migration.version().equals(row.version()) || !migration.script().equals(row.script())
                || !"SQL".equals(row.type()) || !Boolean.TRUE.equals(row.success())
                || !Objects.equals(scope.origin.get(i), row.checksum())
                || row.installedRank() == null || row.installedRank() <= lastRank) throw invalid();
            lastRank = row.installedRank();
        }
        return history;
    }

    private static void requireTenantArchiveVersion(PlatformCreationArchiveMapper mapper, Scope scope) {
        if (!List.of(TENANT_ARCHIVE_SHA).equals(mapper.tenantArchiveVersion(scope))) throw invalid();
    }

    private record Evidence(List<PlatformCreationArchiveMapper.History> history, byte[] fingerprint,
        PlatformCreationArchiveMapper.Batch batch, PlatformCreationArchiveMapper.ArchiveObject object,
        PlatformCreationArchiveMapper.IndexRow index, Long onlineId, PlatformAuditIdentityComparison.Event pendingCandidate) { }
    /** 与固定安装源码相同的Flyway原生校验算法；只读当前来源的正式迁移。 */
    private static List<Integer> readOrigin(SourceTable table) {
        try {
            Path current = Path.of(System.getProperty("user.dir")).toRealPath();
            while (current != null && !Files.isRegularFile(current.resolve("sql/tenant-table-catalog.json"), LinkOption.NOFOLLOW_LINKS)) {
                current = current.getParent();
            }
            if (current == null) throw invalid();
            var checksums = new java.util.ArrayList<Integer>();
            for (var migration : table.migrations) {
                checksums.add(migrationChecksum(current, migration.script(), migration.sha256()));
            }
            return List.copyOf(checksums);
        } catch (java.io.IOException | RuntimeException failure) { throw invalid(); }
    }

    private static int migrationChecksum(Path root, String name, String expectedSha256) throws java.io.IOException {
        Path file = root.resolve("sql/migrations/tenant-directory").resolve(name).normalize();
        if (!file.startsWith(root) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
            || !file.equals(file.toRealPath())) throw invalid();
        byte[] bytes;
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) { bytes = input.readAllBytes(); }
        if (!expectedSha256.equals(HexFormat.of().withUpperCase().formatHex(PlatformAuditIdentityComparison.sha256().digest(bytes)))) {
            throw invalid();
        }
        String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        return ChecksumCalculator.calculate(new StringResource(text));
    }

    private static Evidence scan(PlatformCreationArchiveMapper mapper, Scope scope) {
        List<PlatformCreationArchiveMapper.History> history = history(mapper, scope);
        if (!Long.valueOf(0).equals(mapper.orphanedIndices(scope)) || !Long.valueOf(0).equals(mapper.orphanedObjects(scope))) {
            throw invalid();
        }
        if (!Integer.valueOf(0).equals(mapper.otherTableCandidate(scope))) throw invalid();
        List<Long> online = mapper.targetOnlineIds(scope);
        if (online.size() > 1 || (!online.isEmpty() && (online.get(0) == null || online.get(0) <= 0))) throw invalid();
        Long onlineId = online.isEmpty() ? null : online.get(0);
        java.security.MessageDigest fingerprint = PlatformCreationArchiveVerification.digest();
        PlatformAuditIdentityComparison.part(fingerprint, onlineId == null ? null
            : onlineId.toString().getBytes(StandardCharsets.US_ASCII));
        Selection selection = new Selection();
        Long afterBatch = null;
        while (true) {
            List<PlatformCreationArchiveMapper.Batch> page = mapper.batches(scope, afterBatch);
            if (page.size() > 128) throw invalid();
            if (page.isEmpty()) break;
            for (var batch : page) {
                if (batch == null || batch.batchId() == null || batch.batchId() <= 0
                    || (afterBatch != null && batch.batchId() <= afterBatch)) throw invalid();
                afterBatch = batch.batchId();
                boolean confirmed = PlatformCreationArchiveVerification.confirmedBatch(batch);
                if (confirmed) PlatformCreationArchiveVerification.requireBatch(batch, scope.sourceTable, scope.ownerId);
                else PlatformCreationArchiveVerification.requirePendingBatch(batch, scope.sourceTable, scope.ownerId);
                PlatformCreationArchiveVerification.batchSnapshot(fingerprint, batch);
                if (!Objects.equals(batch.recordCount(), mapper.distinctRangeCount(scope, batch.batchId()))) throw invalid();
                RangeCursor range = new RangeCursor(mapper, scope, batch);
                if (confirmed) scanConfirmed(mapper, scope, batch, range, fingerprint, selection, onlineId);
                else scanPending(mapper, scope, batch, range, fingerprint, selection, onlineId);
                range.finish();
            }
        }
        assert (selection.object == null) == (selection.index == null) : "归档候选对象绑定不完整";
        return new Evidence(history, fingerprint.digest(), selection.batch, selection.object, selection.index, onlineId,
            selection.pendingCandidate);
    }

    private static void scanConfirmed(PlatformCreationArchiveMapper mapper, Scope scope,
        PlatformCreationArchiveMapper.Batch batch, RangeCursor range, java.security.MessageDigest fingerprint,
        Selection selection, Long onlineId) {
        java.security.MessageDigest objectsDigest = PlatformCreationArchiveVerification.digest();
        java.security.MessageDigest orderedDigest = PlatformCreationArchiveVerification.digest();
        IndexCursor indices = new IndexCursor(mapper, scope, batch.batchId());
        Long afterObject = null, afterObjectId = null;
        long objectCount = 0, totalRows = 0, totalBytes = 0;
        String previousTime = null;
        long previousEvent = 0;
        while (true) {
            List<PlatformCreationArchiveMapper.ArchiveObject> page = mapper.objects(scope, batch.batchId(), afterObject, afterObjectId);
            if (page.size() > 128) throw invalid();
            if (page.isEmpty()) break;
            for (var object : page) {
                PlatformCreationArchiveVerification.requireObject(object);
                if (!Objects.equals(object.batchId(), batch.batchId()) || object.batchObjectOrdinal() != objectCount++) throw invalid();
                afterObject = object.batchObjectOrdinal(); afterObjectId = object.objectId();
                PlatformCreationArchiveVerification.objectSnapshot(fingerprint, object);
                PlatformCreationArchiveVerification.objectParts(objectsDigest, object);
                java.security.MessageDigest indexDigest = PlatformCreationArchiveVerification.digest();
                long indexCount = 0;
                while (indices.peek() != null && indices.peek().batchObjectOrdinal() <= object.batchObjectOrdinal()) {
                    var index = indices.next();
                    requireIndex(index, batch.batchId(), scope);
                    if (!Objects.equals(index.batchObjectOrdinal(), object.batchObjectOrdinal())
                        || !Objects.equals(index.objectId(), object.objectId())
                        || !Arrays.equals(index.objectVersion(), object.objectVersion())
                        || index.objectOrdinal() != indexCount++ || index.eventId() != range.next()) throw invalid();
                    String time = index.occurredAtIso();
                    try {
                        if (time == null || time.length() != 20 || !java.time.Instant.parse(time).toString().equals(time)) throw invalid();
                    } catch (java.time.format.DateTimeParseException failure) { throw invalid(); }
                    if (previousTime != null) {
                        int order = previousTime.compareTo(time);
                        if (order > 0 || (order == 0 && previousEvent >= index.eventId())) throw invalid();
                    }
                    previousTime = time;
                    previousEvent = index.eventId();
                    PlatformCreationArchiveVerification.indexParts(indexDigest, index);
                    PlatformCreationArchiveVerification.orderedParts(orderedDigest, scope.sourceTable, scope.ownerId, index.eventId());
                    PlatformCreationArchiveVerification.indexSnapshot(fingerprint, index);
                    boolean target = matchesTarget(index, scope);
                    if (Objects.equals(onlineId, index.eventId()) && !target) throw invalid();
                    if (target) {
                        if (selection.index != null || (onlineId != null && !onlineId.equals(index.eventId()))) throw invalid();
                        PlatformCreationArchiveVerification.requireReadableObject(object);
                        selection.batch = batch; selection.object = object; selection.index = index;
                    }
                }
                if (indexCount != object.recordCount()
                    || !java.security.MessageDigest.isEqual(indexDigest.digest(), object.indexSha256())) throw invalid();
                try { totalRows = Math.addExact(totalRows, indexCount); totalBytes = Math.addExact(totalBytes, object.objectSize()); }
                catch (ArithmeticException failure) { throw invalid(); }
            }
        }
        if (indices.peek() != null || objectCount != batch.objectCount() || totalRows != batch.recordCount() || totalBytes != batch.byteCount()
            || !java.security.MessageDigest.isEqual(objectsDigest.digest(), batch.objectsSha256())
            || !java.security.MessageDigest.isEqual(orderedDigest.digest(), batch.orderedSha256())) throw invalid();
    }

    private static void scanPending(PlatformCreationArchiveMapper mapper, Scope scope,
        PlatformCreationArchiveMapper.Batch batch, RangeCursor range, java.security.MessageDigest fingerprint,
        Selection selection, Long onlineId) {
        java.security.MessageDigest ordered = PlatformCreationArchiveVerification.digest();
        var snapshotAt = PlatformCreationArchiveVerification.retentionSnapshotAt(batch);
        byte[] expectedFacts = PlatformCreationArchiveVerification.frozenEventsSha256(batch);
        var frozenFacts = expectedFacts == null ? null : PlatformCreationArchiveVerification.digest();
        while (range.remaining() > 0) {
            List<Long> originalOrder = new java.util.ArrayList<>();
            while (originalOrder.size() < 128 && range.remaining() > 0) originalOrder.add(range.next());
            List<Long> ids = originalOrder.stream().sorted().toList();
            List<PlatformAuditIdentityComparison.Event> rows = onlineEvents(mapper, scope, ids);
            if (rows.size() != ids.size()) throw invalid();
            Map<Long, PlatformAuditIdentityComparison.Event> originals = new LinkedHashMap<>();
            for (int i = 0; i < ids.size(); i++) {
                if (rows.get(i).eventId() != ids.get(i)) throw invalid();
                originals.put(ids.get(i), rows.get(i));
            }
            assert originals.size() == originalOrder.size() : "未确认批次在线原件不完整";
            for (long id : originalOrder) {
                PlatformCreationArchiveVerification.orderedParts(ordered, scope.sourceTable, scope.ownerId, id);
                var original = originals.get(id);
                if (snapshotAt != null && !PlatformCreationArchiveVerification.retentionEligible(original.occurredAtIso(), snapshotAt)) throw invalid();
                if (Objects.equals(onlineId, id)) {
                    if (selection.pendingCandidate != null && !selection.pendingCandidate.sameStoredReplica(original)) throw invalid();
                    selection.pendingCandidate = original;
                }
                PlatformCreationArchiveVerification.pendingEventSnapshot(fingerprint, original);
                if (frozenFacts != null) PlatformCreationArchiveVerification.pendingEventSnapshot(frozenFacts, original);
            }
        }
        if (!java.security.MessageDigest.isEqual(ordered.digest(), batch.orderedSha256())
            || frozenFacts != null && !java.security.MessageDigest.isEqual(frozenFacts.digest(), expectedFacts)) throw invalid();
        Long afterObject = null, afterOrdinal = null, afterEvent = null;
        while (true) {
            List<PlatformCreationArchiveMapper.IndexRow> rows = mapper.pendingIndices(scope, batch.batchId(), afterObject, afterOrdinal, afterEvent);
            if (rows.size() > 128) throw invalid();
            if (rows.isEmpty()) break;
            for (var index : rows) {
                requireIndex(index, batch.batchId(), scope);
                if ((afterObject != null && (index.objectId() < afterObject
                    || (index.objectId().equals(afterObject) && index.objectOrdinal() <= afterOrdinal)))
                    || !Integer.valueOf(1).equals(index.inRange()) || !Integer.valueOf(1).equals(index.matchesOnline())) throw invalid();
                afterObject = index.objectId(); afterOrdinal = index.objectOrdinal(); afterEvent = index.eventId();
                boolean target = matchesTarget(index, scope);
                if ((Objects.equals(onlineId, index.eventId()) && !target)
                    || (target && !Objects.equals(onlineId, index.eventId()))) throw invalid();
                PlatformCreationArchiveVerification.indexSnapshot(fingerprint, index);
            }
        }
    }

    private static List<PlatformAuditIdentityComparison.Event> onlineEvents(PlatformCreationArchiveMapper mapper, Scope scope,
        List<Long> eventIds) {
        scope.snapshotEventIds = Set.copyOf(eventIds);
        try {
            if (scope.snapshotEventIds.size() != eventIds.size()) throw invalid();
            if (scope.sourceTable == SourceTable.IDENTITY) {
                return mapper.onlineIdentityEventsForSnapshot(scope, eventIds).stream()
                    .map(PlatformIdentityLoginAuditWriter::event).toList();
            }
            if (scope.sourceTable == SourceTable.TENANT_EVENT) {
                return scope.sessions.getMapper(TenantAuditArchiveMapper.class).onlineEventsForSnapshot(scope, eventIds).stream()
                    .map(row -> PlatformAuditIdentityComparison.tenantEvent(row, scope.ownerId, scope.tenantCode)).toList();
            }
            return mapper.onlineEventsForSnapshot(scope, eventIds).stream()
                .map(PlatformTenantBusinessAuditWriter::event).toList();
        } finally {
            scope.snapshotEventIds = Set.of();
        }
    }

    private static void requireIndex(PlatformCreationArchiveMapper.IndexRow index, long batchId, Scope scope) {
        if (index == null || !scope.sourceTable.auditDomain().equals(index.sourceDomain()) || !Long.valueOf(scope.ownerId).equals(index.ownerId())
            || !scope.sourceTable.code().equals(index.sourceTable()) || index.eventId() == null || index.eventId() <= 0
            || index.batchId() == null || index.batchId() != batchId || index.objectId() == null || index.objectId() <= 0
            || index.objectOrdinal() == null || index.objectOrdinal() < 0 || index.objectVersion() == null
            || index.revision() == null || index.revision() < 0) throw invalid();
        new PlatformAuditIdentityComparison.Identity(index.sourceNamespace(), index.sourceEventKey(),
            index.sourceSubeventPresent(), index.sourceSubeventKey(), index.sourceIdentityHash(), index.sourceDomain(), index.ownerId());
    }

    private static boolean matchesTarget(PlatformCreationArchiveMapper.IndexRow index, Scope scope) {
        return Arrays.equals(index.sourceIdentityHash(), scope.targetIdentityHash)
            && Arrays.equals(index.sourceNamespace(), scope.targetNamespace)
            && Arrays.equals(index.sourceEventKey(), scope.targetEventKey)
            && Objects.equals(index.sourceSubeventPresent(), scope.targetIdentity.subeventPresent())
            && Arrays.equals(index.sourceSubeventKey(), scope.targetIdentity.subeventKey());
    }

    private static final class Selection {
        private PlatformCreationArchiveMapper.Batch batch;
        private PlatformCreationArchiveMapper.ArchiveObject object;
        private PlatformCreationArchiveMapper.IndexRow index;
        private PlatformAuditIdentityComparison.Event pendingCandidate;
    }

    private static final class IndexCursor {
        private final PlatformCreationArchiveMapper mapper;
        private final Scope scope;
        private final long batchId;
        private List<PlatformCreationArchiveMapper.IndexRow> page = List.of();
        private int offset;
        private Long afterObject, afterOrdinal, afterEvent;
        private boolean finished;

        private IndexCursor(PlatformCreationArchiveMapper mapper, Scope scope, long batchId) {
            this.mapper = mapper; this.scope = scope; this.batchId = batchId;
        }
        private PlatformCreationArchiveMapper.IndexRow peek() {
            if (offset == page.size() && !finished) {
                page = mapper.indices(scope, batchId, afterObject, afterOrdinal, afterEvent);
                if (page.size() > 128) throw invalid();
                offset = 0;
                if (page.isEmpty()) finished = true;
            }
            if (finished) return null;
            var index = page.get(offset);
            if (index == null || index.batchObjectOrdinal() == null || index.batchObjectOrdinal() < 0
                || index.objectOrdinal() == null || index.objectOrdinal() < 0) throw invalid();
            return index;
        }
        private PlatformCreationArchiveMapper.IndexRow next() {
            var index = peek();
            if (index == null || (afterObject != null && (index.batchObjectOrdinal() < afterObject
                || (index.batchObjectOrdinal().equals(afterObject) && index.objectOrdinal() <= afterOrdinal)))) throw invalid();
            afterObject = index.batchObjectOrdinal(); afterOrdinal = index.objectOrdinal(); afterEvent = index.eventId(); offset++;
            return index;
        }
    }

    private static final class RangeCursor {
        private final PlatformCreationArchiveMapper mapper;
        private final Scope scope;
        private final PlatformCreationArchiveMapper.Batch batch;
        private List<PlatformCreationArchiveMapper.RangeEntry> page = List.of();
        private int offset;
        private long consumed;

        private RangeCursor(PlatformCreationArchiveMapper mapper, Scope scope, PlatformCreationArchiveMapper.Batch batch) {
            this.mapper = mapper; this.scope = scope; this.batch = batch;
        }
        private long remaining() { return batch.recordCount() - consumed; }
        private long next() {
            if (remaining() <= 0) throw invalid();
            if (offset == page.size()) {
                page = mapper.rangePage(scope, batch.batchId(), consumed);
                if (page.isEmpty() || page.size() > 128) throw invalid();
                offset = 0;
            }
            var entry = page.get(offset++);
            if (entry == null || entry.ordinal() == null || entry.ordinal() != consumed + 1
                || entry.eventId() == null || !entry.eventId().matches("[1-9][0-9]*")) throw invalid();
            consumed++;
            try { return Long.parseLong(entry.eventId()); }
            catch (NumberFormatException failure) { throw invalid(); }
        }
        private void finish() {
            if (remaining() != 0 || offset != page.size() || !mapper.rangePage(scope, batch.batchId(), consumed).isEmpty()) throw invalid();
        }
    }

    /** 每段只读取有效pin锁定的对象版本，最终事务仍重核版本和pin。 */
    private static final class ObjectChunks extends java.io.InputStream {
        private static final int CHUNK = 1024 * 1024;
        private final PlatformCreationArchiveMapper mapper;
        private final Scope scope;
        private final PlatformCreationArchiveMapper.ArchiveObject object;
        private long consumed;
        private byte[] current = new byte[0];
        private int offset;

        private ObjectChunks(PlatformCreationArchiveMapper mapper, Scope scope,
            PlatformCreationArchiveMapper.ArchiveObject object) {
            if (object == null || object.objectSize() == null || object.objectSize() <= 0) throw invalid();
            this.mapper = mapper; this.scope = scope; this.object = object;
        }
        @Override public int read() {
            if (!availableChunk()) return -1;
            consumed++;
            return current[offset++] & 0xff;
        }
        @Override public int read(byte[] target, int start, int length) {
            Objects.checkFromIndexSize(start, length, target.length);
            if (length == 0) return 0;
            if (!availableChunk()) return -1;
            int count = Math.min(length, current.length - offset);
            System.arraycopy(current, offset, target, start, count);
            offset += count;
            consumed += count;
            return count;
        }
        private boolean availableChunk() {
            if (offset < current.length) return true;
            if (consumed == object.objectSize()) return false;
            if (consumed > object.objectSize()) throw invalid();
            current = mapper.readObjectChunk(scope, object, consumed + 1);
            int expected = (int) Math.min(CHUNK, object.objectSize() - consumed);
            if (current == null || current.length != expected) throw invalid();
            offset = 0;
            assert expected > 0 && expected <= CHUNK : "归档对象分段长度无效";
            return true;
        }
        @Override public void close() { Arrays.fill(current, (byte) 0); }
    }

    private static boolean sameEvidence(Evidence before, Evidence after) {
        if (!before.history().equals(after.history()) || !Objects.equals(before.onlineId(), after.onlineId())
            || !java.security.MessageDigest.isEqual(before.fingerprint(), after.fingerprint())) return false;
        if (before.pendingCandidate() == null || after.pendingCandidate() == null) {
            if (before.pendingCandidate() != after.pendingCandidate()) return false;
        } else if (!before.pendingCandidate().sameStoredReplica(after.pendingCandidate())) return false;
        if (before.object() == null || after.object() == null) return before.object() == after.object();
        var a = before.object(); var b = after.object();
        var x = before.index(); var y = after.index();
        return Arrays.deepEquals(new Object[] {a.objectId(),a.batchId(),a.batchObjectOrdinal(),a.objectVersion(),a.objectSize(),
            a.objectSha256(),a.recordCount(),a.indexSha256(),a.status(),a.revision(),a.deleteEpoch(),a.acceptingPins()},
            new Object[] {b.objectId(),b.batchId(),b.batchObjectOrdinal(),b.objectVersion(),b.objectSize(),
                b.objectSha256(),b.recordCount(),b.indexSha256(),b.status(),b.revision(),b.deleteEpoch(),b.acceptingPins()})
            && Arrays.deepEquals(new Object[] {x.sourceDomain(),x.ownerId(),x.sourceTable(),x.eventId(),x.batchId(),x.objectId(),
                x.objectVersion(),x.objectOrdinal(),x.occurredAtIso(),x.moduleCode(),x.actionType(),x.operatorUserId(),
                x.sourceNamespace(),x.sourceEventKey(),x.sourceSubeventPresent(),x.sourceSubeventKey(),x.sourceIdentityHash(),x.revision(),x.batchObjectOrdinal()},
                new Object[] {y.sourceDomain(),y.ownerId(),y.sourceTable(),y.eventId(),y.batchId(),y.objectId(),
                y.objectVersion(),y.objectOrdinal(),y.occurredAtIso(),y.moduleCode(),y.actionType(),y.operatorUserId(),
                y.sourceNamespace(),y.sourceEventKey(),y.sourceSubeventPresent(),y.sourceSubeventKey(),y.sourceIdentityHash(),y.revision(),y.batchObjectOrdinal()});
    }

    private enum Phase { PIN, OBJECT_READ, READY, LIFECYCLE_INSTALLATION, REPLAY_LOCK, FINAL, VERIFIED, CLOSED }

    /** Mapper只能消费来源服务签出的固定身份以及此对象捕获的版本集合。 */
    public static final class Scope {
        private final Runnable requireSource;
        private final Long creationReservationId;
        private final Object sourceProof;
        private final SourceTable sourceTable;
        private final long ownerId;
        private final String tenantCode;
        private CrossAuthorizationCloseIntent lifecycleDelete;
        private final String tablePrefix;
        private final DataSource source;
        private final SqlSessionTemplate sessions;
        private final Thread owner = Thread.currentThread();
        private final byte[] pinId;
        private final byte[] queryKey;
        private final byte[] targetIdentityHash;
        private final byte[] targetNamespace;
        private final byte[] targetEventKey;
        private final PlatformAuditIdentityComparison.Identity targetIdentity;
        private List<Integer> origin;
        private Phase phase;
        private boolean guardHeld;
        private List<PlatformCreationArchiveMapper.ArchiveObject> objects = List.of();
        private Set<Long> snapshotEventIds = Set.of();
        private Runnable requireFinalScope;

        private Scope(Runnable requireSource, DataSource source, SqlSessionTemplate sessions,
            AuditEventIdentity identity, Long creationReservationId, Object sourceProof) {
            this(requireSource, source, sessions, identity, creationReservationId, sourceProof, SourceTable.BUSINESS);
        }

        private Scope(Runnable requireSource, DataSource source, SqlSessionTemplate sessions,
            AuditEventIdentity identity, Long creationReservationId, Object sourceProof, SourceTable sourceTable) {
            this(requireSource, source, sessions, identity, creationReservationId, sourceProof, sourceTable, 1, null);
        }

        private Scope(Runnable requireSource, DataSource source, SqlSessionTemplate sessions,
            AuditEventIdentity identity, Long creationReservationId, Object sourceProof, SourceTable sourceTable,
            long ownerId, String tenantCode) {
            this.requireSource = requireSource;
            this.creationReservationId = creationReservationId;
            this.sourceProof = sourceProof;
            this.sourceTable = sourceTable;
            this.ownerId = ownerId;
            this.tenantCode = tenantCode;
            if (sourceTable == SourceTable.TENANT_EVENT) {
                TenantCodeValidator.requireValid(tenantCode);
                if (ownerId <= 0 || "system".equalsIgnoreCase(tenantCode)) throw invalid();
                tablePrefix = tenantCode.toLowerCase(java.util.Locale.ROOT) + "_";
            } else {
                if (ownerId != 1 || tenantCode != null) throw invalid();
                tablePrefix = "platform_";
            }
            this.source = source;
            this.sessions = sessions;
            UUID id = UUID.randomUUID();
            this.pinId = ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
            if (identity.eventKey() == null) throw invalid();
            // 模板来源或批量分配的原键可能超过pin引用容量；来源键仍按完整原字节核对。
            String pinReference = sourceProof instanceof SystemTemplateAuditArchivePlan
                || sourceProof instanceof AssignmentAuditArchiveSource || sourceProof instanceof LifecycleRelationArchiveSource
                || identity.subEventKey() != null
                ? id.toString() : identity.eventKey();
            this.queryKey = (identity.sourceNamespace() + ":" + pinReference).getBytes(StandardCharsets.UTF_8);
            if (queryKey.length > 512) throw invalid();
            this.targetNamespace = identity.sourceNamespace().getBytes(StandardCharsets.US_ASCII);
            this.targetEventKey = identity.eventKey().getBytes(StandardCharsets.UTF_8);
            this.targetIdentityHash = identity.candidateHash(sourceTable.auditDomain(), Long.toString(ownerId));
            byte[] subevent = identity.subEventKey() == null ? null : identity.subEventKey().getBytes(StandardCharsets.UTF_8);
            this.targetIdentity = new PlatformAuditIdentityComparison.Identity(targetNamespace, targetEventKey,
                subevent == null ? 0 : 1, subevent,
                targetIdentityHash, sourceTable.auditDomain(), ownerId);
            requireBound();
        }

        public byte[] getTargetNamespace() { requireSnapshot(this); return targetNamespace.clone(); }
        public byte[] getTargetEventKey() { requireSnapshot(this); return targetEventKey.clone(); }
        public byte[] getTargetIdentityHash() { requireSnapshot(this); return targetIdentityHash.clone(); }
        public Integer getTargetSubeventPresent() { requireSnapshot(this); return targetIdentity.subeventPresent(); }
        public byte[] getTargetSubeventKey() { requireSnapshot(this); return targetIdentity.subeventKey(); }
        public String getSourceTable() { requireSnapshot(this); return sourceTable.code(); }
        public String getAuditDomain() { requireSnapshot(this); return sourceTable.auditDomain(); }
        public long getOwnerId() { requireSnapshot(this); return ownerId; }
        public String getOnlineTable() {
            requireSnapshot(this);
            return sourceTable == SourceTable.TENANT_EVENT ? tablePrefix + sourceTable.onlineTable : sourceTable.onlineTable;
        }
        public String getAuditGuardTable() { requireGuardLock(this); return tablePrefix + "audit_identity_guard"; }
        public String getArchiveBatchTable() { requireSnapshot(this); return tablePrefix + "audit_archive_batch"; }
        public String getArchiveIndexTable() { requireSnapshot(this); return tablePrefix + "audit_archive_index"; }
        public String getArchiveObjectTable() { requireBound(); return tablePrefix + "audit_archive_object"; }
        public String getArchivePinTable() { requireBound(); return tablePrefix + "audit_archive_pin"; }
        public String getTenantVersionTable() {
            requireTenantVersionRead(this);
            if (sourceTable != SourceTable.TENANT_EVENT) throw invalid();
            return tablePrefix + "schema_version";
        }
        public List<String> getMigrationVersions() {
            requireSnapshot(this);
            return sourceTable.migrations.stream().map(Migration::version).toList();
        }
        public byte[] getObjectReadPinId() {
            requireObjectReadPhase();
            return pinId.clone();
        }
        public byte[] getObjectReadQueryKey() {
            requireObjectReadPhase();
            return queryKey.clone();
        }

        private void requireBound() {
            requireSource.run();
            if (Thread.currentThread() != owner || phase == Phase.CLOSED) throw invalid();
            var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
            if (sessions.getExecutorType() != ExecutorType.SIMPLE || environment == null || environment.getDataSource() != source
                || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)) throw invalid();
        }

        private void requireNoTransaction() {
            requireBound();
            if (TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.hasResource(source)) throw invalid();
        }

        private void requireObjectReadPhase() {
            if (phase != Phase.OBJECT_READ) throw invalid();
            requireNoTransaction();
        }

        private void requireTransaction() {
            requireBound();
            Object resource = TransactionSynchronizationManager.getResource(source);
            if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || !(resource instanceof ConnectionHolder holder) || !holder.isSynchronizedWithTransaction()) throw invalid();
            Connection connection = holder.getConnection();
            if (connection != sessions.getConnection()) throw invalid();
            try {
                if (connection.isClosed() || connection.getAutoCommit()
                    || connection.getTransactionIsolation() != Connection.TRANSACTION_READ_COMMITTED) throw invalid();
            } catch (java.sql.SQLException failure) { throw invalid(); }
        }

        private boolean contains(PlatformCreationArchiveMapper.ArchiveObject object) {
            return object != null && objects.stream().anyMatch(value -> value == object);
        }

        public static Scope requirePinTransaction(Scope scope) {
            if (scope == null || scope.phase != Phase.PIN || scope.guardHeld) throw invalid();
            scope.requireTransaction();
            return scope;
        }
        public static Scope requireGuardLock(Scope scope) {
            if (scope != null && scope.phase == Phase.REPLAY_LOCK) {
                scope.requireTransaction();
                scope.requireFinalScope.run();
                return scope;
            }
            return requirePinTransaction(scope);
        }
        public static Scope requireSnapshot(Scope scope) {
            if (scope == null) throw invalid();
            scope.requireTransaction();
            if (scope.phase == Phase.PIN) {
                if (!scope.guardHeld) throw invalid();
            } else if (scope.phase == Phase.FINAL) {
                scope.requireFinalScope.run();
            } else throw invalid();
            return scope;
        }

        public static Scope requireTenantVersionRead(Scope scope) {
            if (scope != null && scope.phase == Phase.LIFECYCLE_INSTALLATION) {
                scope.requireLifecycleDeleteInstallation();
                return scope;
            }
            return requireSnapshot(scope);
        }

        private void requireLifecycleDeleteInstallation() {
            requireTransaction();
            if ((phase != Phase.LIFECYCLE_INSTALLATION && phase != Phase.FINAL)
                || !(sourceProof instanceof LifecycleRelationArchiveSource proof) || lifecycleDelete == null
                || sourceTable != SourceTable.TENANT_EVENT || !"DELETE".equals(lifecycleDelete.operation())
                || lifecycleDelete.tenantId() != ownerId || !lifecycleDelete.uses(sessions.getConnection())) throw invalid();
            proof.requireParent(lifecycleDelete);
        }
        public static Scope requirePin(Scope scope, PlatformCreationArchiveMapper.ArchiveObject object,
            byte[] pinId, byte[] queryKey) {
            requireSnapshot(scope);
            if (scope.phase != Phase.PIN || !scope.contains(object) || pinId != scope.pinId || queryKey != scope.queryKey) throw invalid();
            return scope;
        }
        public static Scope requireObjectPinLock(Scope scope, PlatformCreationArchiveMapper.ArchiveObject object) {
            requireSnapshot(scope);
            if (scope.phase != Phase.PIN || !scope.contains(object)) throw invalid();
            return scope;
        }
        public static Scope requireObjectRead(Scope scope, PlatformCreationArchiveMapper.ArchiveObject object) {
            if (scope == null || !scope.contains(object)) throw invalid();
            scope.requireObjectReadPhase();
            return scope;
        }
        public static Scope requireObjectChunk(Scope scope, PlatformCreationArchiveMapper.ArchiveObject object, long position) {
            requireObjectRead(scope, object);
            if (object.objectSize() == null || position <= 0 || position > object.objectSize()) throw invalid();
            return scope;
        }
        public static Scope requirePinCheck(Scope scope, PlatformCreationArchiveMapper.ArchiveObject object, byte[] pinId) {
            requireSnapshot(scope);
            if (scope.phase != Phase.FINAL || !scope.contains(object) || pinId != scope.pinId) throw invalid();
            return scope;
        }
        public static Scope requirePinCompletion(Scope scope, PlatformCreationArchiveMapper.ArchiveObject object, byte[] pinId) {
            if (scope == null || scope.phase != Phase.VERIFIED || !scope.contains(object) || pinId != scope.pinId) throw invalid();
            scope.requireTransaction();
            scope.requireFinalScope.run();
            return scope;
        }
        public static Scope requireBusinessSnapshotEvents(Scope scope, List<Long> eventIds) {
            return requireSnapshotEvents(scope, eventIds, SourceTable.BUSINESS);
        }

        public static Scope requireIdentitySnapshotEvents(Scope scope, List<Long> eventIds) {
            return requireSnapshotEvents(scope, eventIds, SourceTable.IDENTITY);
        }

        public static Scope requireTenantSnapshotEvents(Scope scope, List<Long> eventIds) {
            return requireSnapshotEvents(scope, eventIds, SourceTable.TENANT_EVENT);
        }

        private static Scope requireSnapshotEvents(Scope scope, List<Long> eventIds, SourceTable table) {
            requireSnapshot(scope);
            if (scope.sourceTable != table || eventIds == null || eventIds.isEmpty() || eventIds.size() > 128) throw invalid();
            long previous = 0;
            for (Long eventId : eventIds) {
                if (eventId == null || eventId <= previous || !scope.snapshotEventIds.contains(eventId)) throw invalid();
                previous = eventId;
            }
            return scope;
        }
    }

    private static IllegalStateException invalid() { return new IllegalStateException("审计归档预取或版本核验未完成"); }
}
