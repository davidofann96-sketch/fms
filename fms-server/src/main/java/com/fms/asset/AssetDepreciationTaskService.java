package com.fms.asset;

import com.fms.audit.AuditService;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.audit.TenantAssetFundBusinessAudit;
import com.fms.audit.TenantSystemTaskAuditWriter;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.PlatformCreationArchivePrefetcher;
import com.fms.tenant.PlatformCreationArchivePrefetcher.ArchiveSnapshotChanged;
import com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.AssetBusinessAction;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantTableRouteService.ScheduledTaskScope;
import com.fms.tenant.TenantTableRouteService.ScheduledTenantTarget;
import com.fms.notice.DepreciationPendingReminderScheduler;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AssetDepreciationTaskService {
    private final AssetDepreciationTaskRepository repository;
    private final AssetDepreciationPreviewService previewService;
    private final AssetDepreciationPostingService postingService;
    private final AuditService auditService;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final TenantTableRouteService tableRouteService;
    private final AssetDepreciationSettingMapper settingMapper;
    private final AssetDepreciationTaskMapper taskMapper;
    private final TenantSystemTaskAuditWriter systemTaskAuditWriter;
    private final TransactionTemplate readTransaction;
    private final TransactionTemplate writeTransaction;
    private TenantAssetFundBusinessAudit moduleAudit;
    private PlatformCreationArchivePrefetcher archivePrefetcher;

    public AssetDepreciationTaskService(AssetDepreciationTaskRepository repository,
        AssetDepreciationPreviewService previewService, AssetDepreciationPostingService postingService,
        AuditService auditService) {
        this(repository, previewService, postingService, auditService, null, null, null, null, null, null);
    }

    public AssetDepreciationTaskService(AssetDepreciationTaskRepository repository,
        AssetDepreciationPreviewService previewService, AssetDepreciationPostingService postingService,
        AuditService auditService, TenantLifecycleWriteGuard lifecycleWriteGuard) {
        this(repository, previewService, postingService, auditService, lifecycleWriteGuard, null, null,
            null, null, null);
    }

    public AssetDepreciationTaskService(AssetDepreciationTaskRepository repository,
        AssetDepreciationPreviewService previewService, AssetDepreciationPostingService postingService,
        AuditService auditService, TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService tableRouteService, AssetDepreciationSettingMapper settingMapper) {
        this(repository, previewService, postingService, auditService, lifecycleWriteGuard,
            tableRouteService, settingMapper, null, null, null);
    }

    public AssetDepreciationTaskService(AssetDepreciationTaskRepository repository,
        AssetDepreciationPreviewService previewService, AssetDepreciationPostingService postingService,
        AuditService auditService, TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService tableRouteService, AssetDepreciationSettingMapper settingMapper,
        AssetDepreciationTaskMapper taskMapper) {
        this(repository, previewService, postingService, auditService, lifecycleWriteGuard,
            tableRouteService, settingMapper, taskMapper, null, null);
    }

    @Autowired
    public AssetDepreciationTaskService(AssetDepreciationTaskRepository repository,
        AssetDepreciationPreviewService previewService, AssetDepreciationPostingService postingService,
        AuditService auditService, TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService tableRouteService, AssetDepreciationSettingMapper settingMapper,
        AssetDepreciationTaskMapper taskMapper, TenantSystemTaskAuditWriter systemTaskAuditWriter,
        PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.previewService = previewService;
        this.postingService = postingService;
        this.auditService = auditService;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.tableRouteService = tableRouteService;
        this.settingMapper = settingMapper;
        this.taskMapper = taskMapper;
        this.systemTaskAuditWriter = systemTaskAuditWriter;
        if (transactionManager == null) {
            readTransaction = null;
            writeTransaction = null;
        } else {
            readTransaction = transactionTemplate(transactionManager, true);
            writeTransaction = transactionTemplate(transactionManager, false);
        }
    }

    @Autowired
    public void setModuleAudit(TenantAssetFundBusinessAudit moduleAudit) {
        this.moduleAudit = moduleAudit;
    }

    @Autowired
    void setArchivePrefetcher(PlatformCreationArchivePrefetcher archivePrefetcher) {
        this.archivePrefetcher = Objects.requireNonNull(archivePrefetcher);
    }

    private static TransactionTemplate transactionTemplate(PlatformTransactionManager manager, boolean readOnly) {
        TransactionTemplate template = new TransactionTemplate(manager);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        template.setReadOnly(readOnly);
        return template;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AssetDepreciationAutoSetting setting(String tenantCode) {
        if (tableRouteService != null) {
            requireSettingMapper();
            try (AssetBusinessScope scope = tableRouteService.currentAssetBusiness(
                tenantCode, AssetBusinessAction.DEPRECIATION_VIEW)) {
                return settingMapper.findSetting(scope)
                    .orElse(new AssetDepreciationAutoSetting(tenantCode, false, null));
            }
        }
        return repository.findSetting(tenantCode)
            .orElse(new AssetDepreciationAutoSetting(tenantCode, false, null));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AssetDepreciationReadiness readiness(String tenantCode, int year, int month) {
        if (tableRouteService == null) {
            AssetDepreciationPreview preview = previewService.preview(tenantCode, year, month);
            List<String> blockers = new ArrayList<>(preview.blockers());
            if (preview.assetCount() > 0) blockers.addAll(postingService.validateConfiguration(tenantCode, year, month));
            return readiness(preview, blockers);
        }
        try (AssetBusinessScope scope = tableRouteService.currentAssetBusiness(tenantCode,
            AssetBusinessAction.DEPRECIATION_VIEW)) {
            return readiness(scope, tenantCode, year, month);
        }
    }

    private AssetDepreciationReadiness readiness(AssetBusinessScope scope, String tenantCode, int year, int month) {
        AssetDepreciationPreview preview = previewService.preview(scope, tenantCode, year, month);
        List<String> blockers = new ArrayList<>(preview.blockers());
        if (preview.assetCount() > 0) {
            blockers.addAll(postingService.validateConfiguration(scope, tenantCode, year, month));
        }
        return readiness(preview, blockers);
    }

    /** 提醒任务只能用专用只读来源读取这一个企业期间；不借用HTTP身份或自动折旧写权限。 */
    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public AssetDepreciationReadiness readinessForPendingReminder(
        DepreciationPendingReminderScheduler.TaskInvocation invocation, int year, int month) {
        if (invocation == null || tableRouteService == null || taskMapper == null) {
            throw new TenantLifecycleFenceException("折旧提醒只读来源未装配");
        }
        invocation.requireCurrentInvocation();
        var period = invocation.period();
        if (period.getYear() != year || period.getMonthValue() != month) {
            throw new TenantLifecycleFenceException("折旧提醒期间与任务来源不一致");
        }
        String tenantCode = invocation.tenantCode();
        try (AssetBusinessScope scope = tableRouteService.currentDepreciationReminderRead(invocation)) {
            if (!tenantCode.equals(scope.getTenantCode())) {
                throw new TenantLifecycleFenceException("折旧提醒只读来源企业不一致");
            }
            return readiness(scope, tenantCode, year, month);
        }
    }

    private AssetDepreciationReadiness readiness(AssetDepreciationPreview preview, List<String> blockers) {
        return new AssetDepreciationReadiness(preview.year(), preview.month(),
            blockers.isEmpty() && preview.assetCount() > 0, preview.assetCount(), preview.totalAmount(),
            blockers.isEmpty() && preview.assetCount() == 0 ? List.of("本期没有可计提折旧的资产") : blockers);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AssetDepreciationAutoSetting updateSetting(String tenantCode, boolean enabled, int year, int month) {
        if (tableRouteService != null) requireSettingMapper();
        try (AssetBusinessScope scope = tableRouteService == null ? null : settingWriteScope(tenantCode)) {
            guardTenant(tenantCode);
            if (enabled) {
                AssetDepreciationReadiness readiness = scope == null ? readiness(tenantCode, year, month)
                    : readiness(scope, tenantCode, year, month);
                if (!readiness.ready()) throw new BusinessException(4660,
                    "自动折旧启用检查未通过：" + String.join("；", readiness.blockers()), HttpStatus.BAD_REQUEST);
            }
            String action = enabled ? "启用自动折旧" : "停用自动折旧";
            if (scope == null) {
                AssetDepreciationAutoSetting before = setting(tenantCode);
                AssetDepreciationAutoSetting saved = repository.saveSetting(
                    new AssetDepreciationAutoSetting(tenantCode, enabled, LocalDateTime.now()));
                audit(null, tenantCode, action, "自动折旧设置", tenantCode, before, saved,
                    settingAuditSnapshot(before), settingAuditSnapshot(saved));
                return saved;
            }
            AssetDepreciationAutoSetting before = settingMapper.findSetting(scope)
                .orElse(new AssetDepreciationAutoSetting(tenantCode, false, null));
            if (before.enabled() == enabled) return before;
            if (moduleAudit == null) throw new IllegalStateException("资产企业审计写入器未装配");
            var pending = moduleAudit.beginAsset(scope, action, "自动折旧设置", tenantCode);
            AssetDepreciationAutoSetting saved = settingMapper.saveSetting(scope,
                new AssetDepreciationAutoSetting(tenantCode, enabled, LocalDateTime.now()));
            scope.checkCurrentAction();
            moduleAudit.appendAssetSuccess(pending, settingAuditSnapshot(before), settingAuditSnapshot(saved));
            return saved;
        }
    }

    public AssetDepreciationTask execute(String tenantCode, int year, int month,
        String triggerSource, String operator) {
        if (tableRouteService == null) {
            synchronized (this) {
                guardTenant(tenantCode);
                return executeTask(null, tenantCode, year, month, triggerSource, operator);
            }
        }
        requireTaskMapper();
        if (writeTransaction != null) {
            AssetDepreciationTask running = writeTransaction.execute(status ->
                startManualTask(tenantCode, year, month, triggerSource, operator));
            if (running == null || !"计算中".equals(running.status())) return running;
            try {
                AssetDepreciationReadiness readiness = writeTransaction.execute(status -> {
                    try (AssetBusinessScope scope = taskWriteScope(tenantCode)) {
                        return readiness(scope, tenantCode, year, month);
                    }
                });
                if (!readiness.ready()) return finishManualTask(running, "校验失败", readiness.blockers(), null);
                var posted = postingService.postForManualTask(
                    new AssetDepreciationPostingRequest(tenantCode, year, month));
                return finishManualTask(running, "草稿已生成", List.of(), posted);
            } catch (BusinessException exception) {
                if (exception.status() != org.springframework.http.HttpStatus.BAD_REQUEST) throw exception;
                return finishManualTask(running, "校验失败", List.of(exception.getMessage()), null);
            }
        }
        guardTenant(tenantCode);
        try (AssetBusinessScope scope = taskWriteScope(tenantCode)) {
            return executeTask(scope, scope.getTenantCode(), year, month, triggerSource, operator);
        }
    }

    AssetDepreciationTask startManualTask(String tenantCode, int year, int month,
        String triggerSource, String operator) {
        try (AssetBusinessScope scope = taskWriteScope(tenantCode)) {
            guardTenant(tenantCode);
            AssetDepreciationTask existing = taskMapper.findByPeriod(scope, year, month).orElse(null);
            if (existing != null && List.of("草稿已生成", "已复核", "已记账").contains(existing.status())) return existing;
            String idempotencyKey = idempotencyKey(tenantCode, year, month);
            if (existing != null && !idempotencyKey.equals(existing.idempotencyKey())) {
                throw new TenantLifecycleFenceException("折旧任务幂等键与企业期间不一致");
            }
            AssetDepreciationBatchRow batch = postingService.activeBatchForRecovery(scope, year, month);
            if (batch != null) return recoverManualTask(scope, existing, batch, tenantCode, year, month,
                triggerSource, operator, idempotencyKey);

            boolean insert = existing == null;
            long taskId = insert ? taskMapper.nextTaskId(scope) : existing.taskId();
            LocalDateTime startedAt = existing != null && "计算中".equals(existing.status())
                ? existing.startedAt() : LocalDateTime.now();
            AssetDepreciationTask running = new AssetDepreciationTask(taskId, tenantCode, year, month,
                idempotencyKey, existing != null && "计算中".equals(existing.status())
                    ? existing.triggerSource() : triggerSource,
                existing != null && "计算中".equals(existing.status()) ? existing.operator() : operator,
                "计算中", List.of(), null, null, "", startedAt, null);
            if (running.equals(existing)) return existing;
            var pending = beginManualTaskAudit(scope, "执行折旧任务", taskId);
            saveTask(scope, running, insert);
            var written = requireTaskReadback(scope, running);
            moduleAudit.appendAssetSuccess(pending, taskAuditSnapshot(existing), taskAuditSnapshot(written));
            return written;
        }
    }

    private AssetDepreciationTask recoverManualTask(AssetBusinessScope scope, AssetDepreciationTask existing,
        AssetDepreciationBatchRow batch, String tenantCode, int year, int month, String triggerSource,
        String operator, String idempotencyKey) {
        if (!"POSTED".equals(batch.status()) || batch.accountingYear() != year || batch.accountingMonth() != month
            || batch.voucherId() == null || batch.voucherId() <= 0
            || batch.voucherInternalNo() == null || batch.voucherInternalNo().isBlank()) {
            throw new TenantLifecycleFenceException("折旧批次不能安全恢复为当前期间任务");
        }
        if (existing != null && (existing.batchId() != null && !java.util.Objects.equals(existing.batchId(), batch.id())
            || existing.voucherId() != null && !java.util.Objects.equals(existing.voucherId(), batch.voucherId())
            || existing.voucherInternalNo() != null && !existing.voucherInternalNo().isBlank()
                && !existing.voucherInternalNo().equals(batch.voucherInternalNo()))) {
            throw new TenantLifecycleFenceException("折旧任务已有批次或凭证关联与固定批次行不一致");
        }
        boolean insert = existing == null;
        long taskId = insert ? taskMapper.nextTaskId(scope) : existing.taskId();
        AssetDepreciationTask recovered = new AssetDepreciationTask(taskId, tenantCode, year, month,
            idempotencyKey, existing == null ? triggerSource : existing.triggerSource(),
            existing == null ? operator : existing.operator(), "草稿已生成", List.of(), batch.id(),
            batch.voucherId(), batch.voucherInternalNo(), existing == null ? LocalDateTime.now() : existing.startedAt(),
            LocalDateTime.now());
        var pending = beginManualTaskAudit(scope, "恢复折旧任务关联", taskId);
        saveTask(scope, recovered, insert);
        var written = requireTaskReadback(scope, recovered);
        moduleAudit.appendAssetSuccess(pending, taskAuditSnapshot(existing), taskAuditSnapshot(written));
        return written;
    }

    private AssetDepreciationTask finishManualTask(AssetDepreciationTask running, String outcome,
        List<String> blockers, AssetDepreciationPostingService.PostedBatch posted) {
        if (posted == null || TransactionSynchronizationManager.isActualTransactionActive()) {
            return writeTransaction.execute(status -> finishManualTask(running, outcome, blockers, posted, null));
        }
        var source = writeTransaction.execute(status -> {
            try (AssetBusinessScope scope = taskWriteScope(running.tenantCode())) {
                var current = requireOriginalManualTask(scope, running);
                requirePostedBatch(scope, current, posted.result());
                if (!"计算中".equals(current.status())) {
                    var result = posted.result();
                    if (matchesCompletedTask(current, result.batchId(), result.voucherId(), result.voucherInternalNo())) return null;
                    throw new TenantLifecycleFenceException("折旧任务在业务执行期间发生并发变化");
                }
                return new DepreciationArchiveSource(scope, posted.manualCompletionIdentity(scope));
            }
        });
        if (source == null) return writeTransaction.execute(status -> finishManualTask(running, outcome, blockers, posted, null));
        return writeWithArchiveRetry(() -> prefetchDepreciationArchive(source),
            archive -> finishManualTask(running, outcome, blockers, posted, archive));
    }

    private TenantBusinessArchive prefetchDepreciationArchive(DepreciationArchiveSource source) {
        if (archivePrefetcher == null) throw new IllegalStateException("折旧归档读取未装配");
        return archivePrefetcher.prefetchDepreciation(source);
    }

    private <A, T> T writeWithArchiveRetry(Supplier<A> prefetch, Function<A, T> write) {
        for (int attempt = 1; ; attempt++) {
            A archive = prefetch.get();
            var completion = new AtomicInteger(-1);
            try {
                return writeTransaction.execute(status -> {
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override public void afterCompletion(int status) { completion.set(status); }
                    });
                    return write.apply(archive);
                });
            } catch (ArchiveSnapshotChanged changed) {
                if (completion.get() != TransactionSynchronization.STATUS_ROLLED_BACK || attempt == 3) throw changed;
            }
        }
    }

    private AssetDepreciationTask finishManualTask(AssetDepreciationTask running, String outcome,
        List<String> blockers, AssetDepreciationPostingService.PostedBatch posted, TenantBusinessArchive archive) {
        try (AssetBusinessScope scope = taskWriteScope(running.tenantCode())) {
            var current = requireOriginalManualTask(scope, running);
            var result = posted == null ? null : posted.result();
            if (result != null) {
                requirePostedBatch(scope, current, result);
            } else {
                var batch = postingService.activeBatchForRecovery(scope, current.year(), current.month());
                if (batch != null) {
                    if (matchesCompletedTask(current, batch.id(), batch.voucherId(), batch.voucherInternalNo())) return current;
                    if (!"计算中".equals(current.status())) {
                        throw new TenantLifecycleFenceException("折旧任务在业务执行期间发生并发变化");
                    }
                    return recoverManualTask(scope, current, batch, current.tenantCode(), current.year(), current.month(),
                        current.triggerSource(), current.operator(), current.idempotencyKey());
                }
            }
            if (!"计算中".equals(current.status())) {
                if (result != null && matchesCompletedTask(current, result.batchId(), result.voucherId(), result.voucherInternalNo())) {
                    return current;
                }
                throw new TenantLifecycleFenceException("折旧任务在业务执行期间发生并发变化");
            }
            ZonedDateTime finished = ZonedDateTime.now();
            var completed = new AssetDepreciationTask(current.taskId(), current.tenantCode(),
                current.year(), current.month(), current.idempotencyKey(), current.triggerSource(),
                current.operator(), outcome, blockers, result == null ? null : result.batchId(),
                result == null ? null : result.voucherId(), result == null ? "" : result.voucherInternalNo(),
                current.startedAt(), finished.toLocalDateTime());
            var pending = beginManualTaskAudit(scope, "校验失败".equals(outcome) ? "折旧任务失败" : "执行折旧任务", completed.taskId());
            taskMapper.update(scope, AssetDepreciationTaskRow.fromTask(completed));
            var written = requireTaskReadback(scope, completed);
            if (posted == null) {
                moduleAudit.appendAssetSuccess(pending, taskAuditSnapshot(current), taskAuditSnapshot(written));
            } else {
                var proof = posted.prepareManualCompletion(scope, written, finished.toInstant());
                moduleAudit.appendDepreciationSuccess(pending, proof, taskAuditSnapshot(current), taskAuditSnapshot(written), archive);
            }
            return written;
        }
    }

    private AssetDepreciationTask requireOriginalManualTask(AssetBusinessScope scope, AssetDepreciationTask running) {
        guardTenant(running.tenantCode());
        var current = taskMapper.findByPeriod(scope, running.year(), running.month())
            .orElseThrow(() -> new TenantLifecycleFenceException("折旧任务在结果提交前消失"));
        if (current.taskId() != running.taskId() || !current.idempotencyKey().equals(running.idempotencyKey())) {
            throw new TenantLifecycleFenceException("折旧任务在业务执行期间发生并发变化");
        }
        return current;
    }

    private void requirePostedBatch(AssetBusinessScope scope, AssetDepreciationTask task, AssetDepreciationPostingResult result) {
        var batch = postingService.activeBatchForRecovery(scope, task.year(), task.month());
        if (batch == null || !"POSTED".equals(batch.status()) || !Long.valueOf(result.batchId()).equals(batch.id())
            || !Long.valueOf(result.voucherId()).equals(batch.voucherId())
            || !Objects.equals(batch.voucherInternalNo(), result.voucherInternalNo())) {
            throw new TenantLifecycleFenceException("折旧批次或凭证关联在任务完成前已变化");
        }
    }

    private static boolean matchesCompletedTask(AssetDepreciationTask task, Long batchId, Long voucherId, String internalNo) {
        return List.of("草稿已生成", "已复核", "已记账").contains(task.status()) && batchId != null && voucherId != null
            && batchId.equals(task.batchId()) && voucherId.equals(task.voucherId())
            && Objects.equals(internalNo, task.voucherInternalNo());
    }

    public static final class DepreciationArchiveSource {
        private final Thread owner = Thread.currentThread();
        private final org.springframework.security.core.context.SecurityContext security =
            org.springframework.security.core.context.SecurityContextHolder.getContext();
        private final org.springframework.security.core.Authentication authentication = security.getAuthentication();
        private final org.springframework.web.context.request.RequestAttributes request =
            org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        private final long tenantId;
        private final String tenantCode;
        private final AuditEventIdentity identity;

        private DepreciationArchiveSource(AssetBusinessScope scope, AuditEventIdentity identity) {
            scope.checkCurrentAction();
            tenantId = scope.getTenantId();
            tenantCode = scope.getTenantCode();
            this.identity = identity;
            requireCurrent();
        }

        public void requireCurrent() {
            if (Thread.currentThread() != owner || org.springframework.security.core.context.SecurityContextHolder.getContext() != security
                || authentication == null || security.getAuthentication() != authentication || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof com.fms.security.JwtUserPrincipal principal) || principal.isCrossTenant()
                || !tenantCode.equals(principal.tenantCode()) || !tenantCode.equals(principal.homeTenantCode())
                || org.springframework.web.context.request.RequestContextHolder.getRequestAttributes() != request
                || !(request instanceof org.springframework.web.context.request.ServletRequestAttributes servlet)
                || servlet.getRequest() == null) throw new TenantLifecycleFenceException("手工折旧归档来源已失效");
        }

        public long tenantId() { requireCurrent(); return tenantId; }
        public String tenantCode() { requireCurrent(); return tenantCode; }
        public AuditEventIdentity identity() { requireCurrent(); return identity; }
    }

    private static String idempotencyKey(String tenantCode, int year, int month) {
        return tenantCode + ":" + year + String.format("%02d", month) + ":ASSET_DEPRECIATION";
    }

    public void executeScheduled(AssetDepreciationScheduler.Invocation invocation) {
        if (invocation == null || tableRouteService == null || readTransaction == null || writeTransaction == null
            || systemTaskAuditWriter == null) {
            throw new IllegalStateException("定时折旧依赖可信路由、事务与系统任务审计");
        }
        invocation.requireActive();
        List<ScheduledTenantTarget> targets = readTransaction.execute(status ->
            tableRouteService.scheduledTargets(invocation));
        if (targets == null) throw new TenantLifecycleFenceException("定时折旧目标列表无效");
        for (ScheduledTenantTarget target : targets) executeScheduledTarget(invocation, target);
    }

    private void executeScheduledTarget(AssetDepreciationScheduler.Invocation invocation,
        ScheduledTenantTarget target) {
        AssetDepreciationTask running = writeTransaction.execute(status -> startScheduledTask(invocation, target));
        if (running == null || !"计算中".equals(running.status())) return;
        try {
            writeTransaction.execute(status -> executeScheduledStage(invocation, target, running));
        } catch (BusinessException exception) {
            if (exception.status() != HttpStatus.BAD_REQUEST) throw exception;
            writeTransaction.execute(status -> failScheduledTask(invocation, target, running, exception.getMessage()));
        }
    }

    private AssetDepreciationTask startScheduledTask(AssetDepreciationScheduler.Invocation invocation,
        ScheduledTenantTarget target) {
        invocation.requireActive();
        try (ScheduledTaskScope scheduled = tableRouteService.currentScheduledTask(invocation, target);
             AssetBusinessScope scope = tableRouteService.currentScheduledAssetBusiness(
                 scheduled, AssetBusinessAction.DEPRECIATION_EXECUTE)) {
            String tenantCode = scheduled.getTenantCode();
            int year = scheduled.getPeriod().getYear();
            int month = scheduled.getPeriod().getMonthValue();
            AssetDepreciationTask existing = taskMapper.findByPeriod(scope, year, month).orElse(null);
            if (existing != null && List.of("草稿已生成", "已复核", "已记账").contains(existing.status())) return existing;
            String key = idempotencyKey(tenantCode, year, month);
            if (existing != null && !key.equals(existing.idempotencyKey())) {
                throw new TenantLifecycleFenceException("折旧任务幂等键与企业期间不一致");
            }
            AssetDepreciationBatchRow batch = postingService.activeBatchForRecovery(scope, year, month);
            if (batch != null) return recoverScheduledTask(scheduled, scope, existing, batch,
                tenantCode, year, month, key);

            boolean insert = existing == null;
            long taskId = insert ? taskMapper.nextTaskId(scope) : existing.taskId();
            boolean retry = existing != null && "计算中".equals(existing.status());
            AssetDepreciationTask running = new AssetDepreciationTask(taskId, tenantCode, year, month, key,
                retry ? existing.triggerSource() : "SCHEDULED", retry ? existing.operator() : "system",
                "计算中", List.of(), null, null, "", retry ? existing.startedAt() : LocalDateTime.now(), null);
            if (running.equals(existing)) return existing;
            var event = systemTaskAuditWriter.beginAsset(scheduled, existing);
            saveTask(scope, running, insert);
            AssetDepreciationTask written = requireTaskReadback(scope, running);
            event.appendResult(written);
            return written;
        }
    }

    private AssetDepreciationTask executeScheduledStage(AssetDepreciationScheduler.Invocation invocation,
        ScheduledTenantTarget target, AssetDepreciationTask expected) {
        invocation.requireActive();
        try (ScheduledTaskScope scheduled = tableRouteService.currentScheduledTask(invocation, target);
             AssetBusinessScope scope = tableRouteService.currentScheduledAssetBusiness(
                 scheduled, AssetBusinessAction.DEPRECIATION_EXECUTE)) {
            AssetDepreciationTask current = requireRunningTask(scope, expected);
            AssetDepreciationBatchRow batch = postingService.activeBatchForRecovery(
                scope, current.year(), current.month());
            if (batch != null) return recoverScheduledTask(scheduled, scope, current, batch,
                current.tenantCode(), current.year(), current.month(), current.idempotencyKey());

            var event = systemTaskAuditWriter.beginAsset(scheduled, current);
            var posted = postingService.postForScheduled(scheduled, scope,
                new AssetDepreciationPostingRequest(current.tenantCode(), current.year(), current.month()));
            AssetDepreciationPostingResult result = posted.result();
            ZonedDateTime finished = ZonedDateTime.now();
            AssetDepreciationTask completed = new AssetDepreciationTask(current.taskId(), current.tenantCode(),
                current.year(), current.month(), current.idempotencyKey(), current.triggerSource(), current.operator(),
                "草稿已生成", List.of(), result.batchId(), result.voucherId(), result.voucherInternalNo(),
                current.startedAt(), finished.toLocalDateTime());
            taskMapper.update(scope, AssetDepreciationTaskRow.fromTask(completed));
            AssetDepreciationTask written = requireTaskReadback(scope, completed);
            event.appendAssetCompletion(written, posted, finished);
            return written;
        }
    }

    private AssetDepreciationTask failScheduledTask(AssetDepreciationScheduler.Invocation invocation,
        ScheduledTenantTarget target, AssetDepreciationTask expected, String reason) {
        invocation.requireActive();
        try (ScheduledTaskScope scheduled = tableRouteService.currentScheduledTask(invocation, target);
             AssetBusinessScope scope = tableRouteService.currentScheduledAssetBusiness(
                 scheduled, AssetBusinessAction.DEPRECIATION_EXECUTE)) {
            AssetDepreciationTask current = requireRunningTask(scope, expected);
            AssetDepreciationTask failed = new AssetDepreciationTask(current.taskId(), current.tenantCode(),
                current.year(), current.month(), current.idempotencyKey(), current.triggerSource(), current.operator(),
                "校验失败", List.of(reason == null || reason.isBlank() ? "折旧业务校验未通过" : reason),
                null, null, "", current.startedAt(), LocalDateTime.now());
            var event = systemTaskAuditWriter.beginAsset(scheduled, current,
                TenantSystemTaskAuditWriter.AssetTaskEvent.FAILURE);
            taskMapper.update(scope, AssetDepreciationTaskRow.fromTask(failed));
            AssetDepreciationTask written = requireTaskReadback(scope, failed);
            event.appendResult(written);
            return written;
        }
    }

    private AssetDepreciationTask recoverScheduledTask(ScheduledTaskScope scheduled, AssetBusinessScope scope,
        AssetDepreciationTask existing, AssetDepreciationBatchRow batch, String tenantCode,
        int year, int month, String key) {
        if (!"POSTED".equals(batch.status()) || batch.accountingYear() != year || batch.accountingMonth() != month
            || batch.voucherId() == null || batch.voucherId() <= 0
            || batch.voucherInternalNo() == null || batch.voucherInternalNo().isBlank()) {
            throw new TenantLifecycleFenceException("折旧批次不能安全恢复为当前期间任务");
        }
        if (existing != null && (!key.equals(existing.idempotencyKey())
            || existing.batchId() != null && !java.util.Objects.equals(existing.batchId(), batch.id())
            || existing.voucherId() != null && !java.util.Objects.equals(existing.voucherId(), batch.voucherId())
            || existing.voucherInternalNo() != null && !existing.voucherInternalNo().isBlank()
                && !existing.voucherInternalNo().equals(batch.voucherInternalNo()))) {
            throw new TenantLifecycleFenceException("折旧任务已有批次或凭证关联与固定批次行不一致");
        }
        boolean insert = existing == null;
        long taskId = insert ? taskMapper.nextTaskId(scope) : existing.taskId();
        AssetDepreciationTask recovered = new AssetDepreciationTask(taskId, tenantCode, year, month, key,
            existing == null ? "SCHEDULED" : existing.triggerSource(), existing == null ? "system" : existing.operator(),
            "草稿已生成", List.of(), batch.id(), batch.voucherId(), batch.voucherInternalNo(),
            existing == null ? LocalDateTime.now() : existing.startedAt(), LocalDateTime.now());
        var event = systemTaskAuditWriter.beginAsset(scheduled, existing,
            TenantSystemTaskAuditWriter.AssetTaskEvent.RECOVERY);
        saveTask(scope, recovered, insert);
        AssetDepreciationTask written = requireTaskReadback(scope, recovered);
        event.appendResult(written);
        return written;
    }

    private AssetDepreciationTask requireRunningTask(AssetBusinessScope scope, AssetDepreciationTask expected) {
        AssetDepreciationTask current = taskMapper.findByPeriod(scope, expected.year(), expected.month())
            .orElseThrow(() -> new TenantLifecycleFenceException("折旧任务在阶段间消失"));
        if (current.taskId() != expected.taskId() || !current.idempotencyKey().equals(expected.idempotencyKey())
            || !"计算中".equals(current.status())) {
            throw new TenantLifecycleFenceException("折旧任务在阶段间发生并发变化");
        }
        return current;
    }

    private AssetDepreciationTask executeTask(AssetBusinessScope scope, String tenantCode, int year, int month,
        String triggerSource, String operator) {
        var existing = scope == null ? repository.findByPeriod(tenantCode, year, month)
            : requireTaskMapper().findByPeriod(scope, year, month);
        if (existing.isPresent() && "草稿已生成".equals(existing.get().status())) return existing.get();
        boolean newTask = existing.isEmpty();
        long taskId = existing.map(AssetDepreciationTask::taskId)
            .orElseGet(() -> scope == null ? repository.nextId() : requireTaskMapper().nextTaskId(scope));
        LocalDateTime startedAt = LocalDateTime.now();
        AssetDepreciationPostingResult existingBatch = postingService.listBatches(tenantCode, year, month).stream()
            .filter(batch -> "POSTED".equals(batch.status())).findFirst().orElse(null);
        if (existingBatch != null) {
            AssetDepreciationTask recovered = new AssetDepreciationTask(taskId, tenantCode, year, month,
                tenantCode + ":" + year + String.format("%02d", month) + ":ASSET_DEPRECIATION",
                triggerSource, operator, "草稿已生成", List.of(), existingBatch.batchId(), existingBatch.voucherId(),
                existingBatch.voucherInternalNo(), startedAt, LocalDateTime.now());
            saveTask(scope, recovered, newTask);
            audit(scope, tenantCode, "恢复折旧任务关联", "折旧任务", Long.toString(taskId), null, recovered,
                TenantAssetFundBusinessAudit.Snapshot.empty(), taskAuditSnapshot(recovered));
            return recovered;
        }
        AssetDepreciationTask running = new AssetDepreciationTask(taskId, tenantCode, year, month,
            tenantCode + ":" + year + String.format("%02d", month) + ":ASSET_DEPRECIATION",
            triggerSource, operator, "计算中", List.of(), null, null, "", startedAt, null);
        saveTask(scope, running, newTask);
        try {
            AssetDepreciationReadiness readiness = scope == null ? readiness(tenantCode, year, month)
                : readiness(scope, tenantCode, year, month);
            if (!readiness.ready()) return fail(scope, running, readiness.blockers());
            AssetDepreciationPostingResult result = postingService.post(
                new AssetDepreciationPostingRequest(tenantCode, year, month));
            AssetDepreciationTask completed = new AssetDepreciationTask(taskId, tenantCode, year, month,
                running.idempotencyKey(), triggerSource, operator, "草稿已生成", List.of(), result.batchId(),
                result.voucherId(), result.voucherInternalNo(), startedAt, LocalDateTime.now());
            saveTask(scope, completed, false);
            audit(scope, tenantCode, "执行折旧任务", "折旧任务", Long.toString(taskId), running, completed,
                taskAuditSnapshot(running), taskAuditSnapshot(completed));
            return completed;
        } catch (RuntimeException exception) {
            return fail(scope, running, List.of(exception.getMessage()));
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<AssetDepreciationTask> list(String tenantCode) {
        if (tableRouteService == null) return repository.findByTenant(tenantCode);
        requireTaskMapper();
        try (AssetBusinessScope scope = tableRouteService.currentAssetBusiness(tenantCode,
            AssetBusinessAction.DEPRECIATION_VIEW)) {
            return taskMapper.findTasks(scope);
        }
    }

    /** 提醒专用只读查询只返回当前签发目标的任务记录。 */
    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public List<AssetDepreciationTask> listForPendingReminder(
        DepreciationPendingReminderScheduler.TaskInvocation invocation) {
        if (invocation == null || tableRouteService == null || taskMapper == null) {
            throw new TenantLifecycleFenceException("折旧提醒只读来源未装配");
        }
        invocation.requireCurrentInvocation();
        String tenantCode = invocation.tenantCode();
        try (AssetBusinessScope scope = tableRouteService.currentDepreciationReminderRead(invocation)) {
            if (!tenantCode.equals(scope.getTenantCode())) {
                throw new TenantLifecycleFenceException("折旧提醒只读来源企业不一致");
            }
            return taskMapper.findTasks(scope);
        }
    }

    /** 由原通知主事务读取同一期间的草稿及计提条件，读取不会创建折旧任务。 */
    public boolean isPendingForReminder(TenantTableRouteService.NoticeInternalWriteScope notice,
            com.fms.notice.NoticeDeliveryService.Claim claim) {
        requireTaskMapper();
        try (AssetBusinessScope scope = tableRouteService.currentDepreciationReminderRead(notice, claim)) {
            var period = claim == null ? notice.getDepreciationReminderPeriod() : claim.depreciationReminderPeriod();
            int year = period.getYear();
            int month = period.getMonthValue();
            boolean completed = taskMapper.findTasks(scope).stream()
                .anyMatch(task -> task.year() == year && task.month() == month && "草稿已生成".equals(task.status()));
            return !completed && readiness(scope, scope.getTenantCode(), year, month).ready();
        }
    }

    public AssetDepreciationPostingResult cancel(String tenantCode, long batchId) {
        if (tableRouteService == null) {
            guardTenant(tenantCode);
            return postingService.cancel(tenantCode, batchId);
        }
        requireTaskMapper();
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            return writeTransaction.execute(status -> cancel(tenantCode, batchId, null, null));
        }
        var source = writeTransaction.execute(status -> {
            try (AssetBusinessScope scope = adjustmentScope(tenantCode)) {
                guardTenant(tenantCode);
                var target = cancellationTarget(scope, tenantCode, batchId);
                String businessNo = postingService.cancellationVoidBusinessNo(scope, target.batch());
                return new CancellationSource(target.batch().voucherId(), target.taskId(), businessNo,
                    businessNo == null ? null : new DepreciationArchiveSource(scope, new AuditEventIdentity(
                        AssetDepreciationPostingService.BATCH_CANCELLATION_SOURCE, businessNo, null)),
                    businessNo == null || target.task() == null ? null : new DepreciationArchiveSource(scope,
                        new AuditEventIdentity(AssetDepreciationPostingService.TASK_CANCELLATION_SOURCE, businessNo, null)));
            }
        });
        if (source.batchArchiveSource() == null) {
            return writeTransaction.execute(status -> cancel(tenantCode, batchId, source, null));
        }
        return writeWithArchiveRetry(() -> new CancellationArchives(prefetchDepreciationArchive(source.batchArchiveSource()),
                source.taskArchiveSource() == null ? null : prefetchDepreciationArchive(source.taskArchiveSource())),
            archives -> cancel(tenantCode, batchId, source, archives));
    }

    private AssetDepreciationPostingResult cancel(String tenantCode, long batchId, CancellationSource source,
        CancellationArchives archives) {
        try (AssetBusinessScope scope = adjustmentScope(tenantCode)) {
            guardTenant(tenantCode);
            var target = cancellationTarget(scope, tenantCode, batchId);
            if (source != null && (source.voucherId() != target.batch().voucherId()
                || !Objects.equals(source.taskId(), target.taskId()))) {
                throw new TenantLifecycleFenceException("折旧撤销的原凭证或任务已变化");
            }
            AssetDepreciationTask before = target.task();
            var pendingTaskAudit = before == null ? null : moduleAudit.beginDepreciationTaskCancellation(scope, before.taskId());

            // 实际作废/红冲结果与锁外读取的来源不符时，整笔撤销一同回滚。
            AssetDepreciationPostingService.Cancellation cancelled = postingService.cancelInScope(scope, batchId,
                archives == null ? null : archives.batch());
            if (source != null && !Objects.equals(source.businessNo(), cancelled.existingVoucherBusinessNo())) {
                throw new TenantLifecycleFenceException("折旧撤销的凭证状态或永久编号已变化");
            }
            TenantAssetFundBusinessAudit.PreparedAssetCancellation taskAudit = null;
            if (before != null) {
                ZonedDateTime finished = ZonedDateTime.now();
                AssetDepreciationTask after = new AssetDepreciationTask(before.taskId(), before.tenantCode(),
                    before.year(), before.month(), before.idempotencyKey(), before.triggerSource(), before.operator(),
                    cancelled.taskStatus(), before.blockers(), before.batchId(), before.voucherId(),
                    before.voucherInternalNo(), before.startedAt(), finished.toLocalDateTime());
                taskMapper.update(scope, AssetDepreciationTaskRow.fromTask(after));
                var written = requireTaskReadback(scope, after);
                taskAudit = pendingTaskAudit.prepare(taskAuditSnapshot(before), taskAuditSnapshot(written),
                    cancelled.prepareTaskAudit(scope, written, finished), archives == null ? null : archives.task());
            }
            cancelled.audit().append();
            if (taskAudit != null) taskAudit.append();
            return cancelled.result();
        }
    }

    private CancellationTarget cancellationTarget(AssetBusinessScope scope, String tenantCode, long batchId) {
        AssetDepreciationBatchRow batch = postingService.batchRowForAdjustment(scope, batchId);
        if (batch == null) throw new BusinessException(4637, "折旧批次不存在", HttpStatus.NOT_FOUND);
        AssetDepreciationTask task = taskMapper.findByPeriod(scope, batch.accountingYear(),
            batch.accountingMonth()).orElse(null);
        if (task != null) {
            requireLinkedTask(task, batch, tenantCode);
            if (moduleAudit == null) throw new IllegalStateException("资产企业审计写入器未装配");
        }
        return new CancellationTarget(batch, task);
    }

    private record CancellationTarget(AssetDepreciationBatchRow batch, AssetDepreciationTask task) {
        Long taskId() { return task == null ? null : task.taskId(); }
    }

    private record CancellationSource(long voucherId, Long taskId, String businessNo,
        DepreciationArchiveSource batchArchiveSource, DepreciationArchiveSource taskArchiveSource) {}

    private record CancellationArchives(TenantBusinessArchive batch, TenantBusinessArchive task) {}

    private AssetDepreciationTask requireTaskReadback(AssetBusinessScope scope, AssetDepreciationTask expected) {
        var actual = taskMapper.findByPeriod(scope, expected.year(), expected.month())
            .orElseThrow(() -> new TenantLifecycleFenceException("折旧任务读回缺失"));
        if (!expected.equals(actual)) {
            throw new TenantLifecycleFenceException("折旧任务持久化读回与实际操作事实不一致");
        }
        return actual;
    }

    private com.fms.audit.TenantBusinessAuditWriter.Context beginManualTaskAudit(AssetBusinessScope scope, String action, long taskId) {
        if (moduleAudit == null) throw new IllegalStateException("资产企业审计写入器未装配");
        return moduleAudit.beginAsset(scope, action, "折旧任务", Long.toString(taskId));
    }

    public List<AssetDepreciationAutoSetting> enabledSettings() {
        if (tableRouteService != null) {
            throw new IllegalStateException("自动折旧定时租户枚举需要可信SYSTEM_TASK调度范围");
        }
        return repository.findEnabledSettings();
    }

    private AssetDepreciationTask fail(AssetBusinessScope scope, AssetDepreciationTask running, List<String> blockers) {
        AssetDepreciationTask failed = new AssetDepreciationTask(running.taskId(), running.tenantCode(), running.year(),
            running.month(), running.idempotencyKey(), running.triggerSource(), running.operator(), "校验失败",
            blockers, null, null, "", running.startedAt(), LocalDateTime.now());
        saveTask(scope, failed, false);
        audit(scope, running.tenantCode(), "折旧任务失败", "折旧任务", Long.toString(running.taskId()), running, failed,
            taskAuditSnapshot(running), taskAuditSnapshot(failed));
        return failed;
    }

    private void saveTask(AssetBusinessScope scope, AssetDepreciationTask task, boolean insert) {
        if (scope == null) {
            repository.save(task);
            return;
        }
        AssetDepreciationTaskRow row = AssetDepreciationTaskRow.fromTask(task);
        if (insert) taskMapper.insert(scope, row);
        else taskMapper.update(scope, row);
    }

    private void guardTenant(String tenantCode) {
        if (lifecycleWriteGuard != null) {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
    }

    private AssetBusinessScope settingWriteScope(String tenantCode) {
        var route = tableRouteService.currentExclusiveWrite();
        if (!tenantCode.equals(route.getTenantCode())) {
            throw new TenantLifecycleFenceException("自动折旧设置企业与当前身份不一致");
        }
        return tableRouteService.currentAssetBusiness(route, AssetBusinessAction.DEPRECIATION_RULE_MANAGE);
    }

    private AssetBusinessScope taskWriteScope(String tenantCode) {
        var route = tableRouteService.currentExclusiveWrite();
        if (!tenantCode.equals(route.getTenantCode())) {
            throw new TenantLifecycleFenceException("折旧任务企业与当前身份不一致");
        }
        return tableRouteService.currentAssetBusiness(route, AssetBusinessAction.DEPRECIATION_EXECUTE);
    }

    private AssetBusinessScope adjustmentScope(String tenantCode) {
        var route = tableRouteService.currentExclusiveWrite();
        if (!tenantCode.equals(route.getTenantCode())) {
            throw new TenantLifecycleFenceException("折旧撤销企业与当前身份不一致");
        }
        return tableRouteService.currentAssetBusiness(route, AssetBusinessAction.DEPRECIATION_ADJUST);
    }

    private static void requireLinkedTask(AssetDepreciationTask task, AssetDepreciationBatchRow batch,
        String tenantCode) {
        String expectedKey = tenantCode + ":" + batch.accountingYear()
            + String.format("%02d", batch.accountingMonth()) + ":ASSET_DEPRECIATION";
        if (!expectedKey.equals(task.idempotencyKey()) || task.batchId() == null || task.voucherId() == null
            || !Objects.equals(task.batchId(), batch.id()) || !Objects.equals(task.voucherId(), batch.voucherId())
            || !java.util.Objects.equals(task.voucherInternalNo(), batch.voucherInternalNo())
            || !List.of("草稿已生成", "已复核", "已记账").contains(task.status())) {
            throw new TenantLifecycleFenceException("折旧批次与期间任务的企业、批次、凭证或幂等关联不一致");
        }
    }

    private void requireSettingMapper() {
        if (settingMapper == null) throw new IllegalStateException("自动折旧固定表映射器未配置");
    }

    private void audit(AssetBusinessScope scope, String tenantCode, String action, String targetType,
        String targetCode, Object legacyBefore, Object legacyAfter, TenantAssetFundBusinessAudit.Snapshot before,
        TenantAssetFundBusinessAudit.Snapshot after) {
        if (scope == null) {
            if (auditService != null) auditService.record(tenantCode, action, targetType, targetCode, legacyBefore, legacyAfter);
            return;
        }
        if (!tenantCode.equals(scope.getTenantCode())) throw new TenantLifecycleFenceException("折旧审计企业与当前作用域不一致");
        if (moduleAudit == null) throw new IllegalStateException("资产企业审计写入器未装配");
        moduleAudit.appendAsset(scope, action, targetType, targetCode, before, after);
    }

    private static TenantAssetFundBusinessAudit.Snapshot settingAuditSnapshot(AssetDepreciationAutoSetting setting) {
        return new TenantAssetFundBusinessAudit.Snapshot(Boolean.toString(setting.enabled()), null, null);
    }

    private static TenantAssetFundBusinessAudit.Snapshot taskAuditSnapshot(AssetDepreciationTask task) {
        return task == null ? TenantAssetFundBusinessAudit.Snapshot.empty()
            : new TenantAssetFundBusinessAudit.Snapshot(task.status(), null, task.voucherId());
    }

    private AssetDepreciationTaskMapper requireTaskMapper() {
        if (taskMapper == null) throw new IllegalStateException("折旧任务固定表Mapper未装配");
        return taskMapper;
    }
}
