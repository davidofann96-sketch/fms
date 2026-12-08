package com.fms.fund;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.audit.AuditService;
import com.fms.audit.TenantAssetFundBusinessAudit;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.audit.TenantSystemTaskAuditWriter;
import com.fms.common.exception.BusinessException;
import com.fms.subject.AccountingSubjectService;
import com.fms.tenant.PlatformCreationArchivePrefetcher;
import com.fms.tenant.PlatformCreationArchivePrefetcher.ArchiveSnapshotChanged;
import com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.FundBusinessAction;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.tenant.TenantTableRouteService.ScheduledTaskScope;
import com.fms.tenant.TenantTableRouteService.ScheduledTenantTarget;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class FundVoucherAutomationService {
    private static final ObjectMapper AUDIT_JSON = new ObjectMapper();
    private static final String SAVE_RULE_ACTION = "保存资金制证规则";
    private static final String RULE_TARGET_TYPE = "资金制证规则";
    private final FundRepository transactions;
    private final FundVoucherRuleRepository rules;
    private final FundVoucherPostingService postingService;
    private final AuditService auditService;
    private final AccountingSubjectService subjectService;
    private final BankReconciliationRepository reconciliationRepository;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final TransactionTemplate fundBusinessTransaction;
    private final TransactionTemplate scheduledWriteTransaction;
    private final TenantTableRouteService tableRoutes;
    private final FundService fundService;
    private final EnterpriseFundVoucherRuleMapper ruleMapper;
    private final EnterpriseBankReconciliationMapper enterpriseReconciliationMapper;
    private final EnterpriseFundVoucherTaskMapper taskMapper;
    private final TenantSystemTaskAuditWriter systemTaskAuditWriter;
    private final TransactionTemplate scheduledReadTransaction;
    private TenantAssetFundBusinessAudit moduleAudit;
    private PlatformCreationArchivePrefetcher archivePrefetcher;
    public FundVoucherAutomationService(FundRepository transactions, FundVoucherRuleRepository rules,
        FundVoucherPostingService postingService, AuditService auditService) {
        this(transactions, rules, postingService, auditService, null, null, null, null);
    }
    public FundVoucherAutomationService(FundRepository transactions, FundVoucherRuleRepository rules,
        FundVoucherPostingService postingService, AuditService auditService, AccountingSubjectService subjectService,
        BankReconciliationRepository reconciliationRepository, TenantLifecycleWriteGuard lifecycleWriteGuard) {
        this(transactions, rules, postingService, auditService, subjectService, reconciliationRepository,
            lifecycleWriteGuard, null);
    }
    public FundVoucherAutomationService(FundRepository transactions, FundVoucherRuleRepository rules,
        FundVoucherPostingService postingService, AuditService auditService, AccountingSubjectService subjectService,
        BankReconciliationRepository reconciliationRepository, TenantLifecycleWriteGuard lifecycleWriteGuard,
        PlatformTransactionManager transactionManager) {
        this(transactions, rules, postingService, auditService, subjectService, reconciliationRepository,
            lifecycleWriteGuard, transactionManager, null, null, null, null);
    }

    public FundVoucherAutomationService(FundRepository transactions, FundVoucherRuleRepository rules,
        FundVoucherPostingService postingService, AuditService auditService, AccountingSubjectService subjectService,
        BankReconciliationRepository reconciliationRepository, TenantLifecycleWriteGuard lifecycleWriteGuard,
        PlatformTransactionManager transactionManager, TenantTableRouteService tableRoutes, FundService fundService) {
        this(transactions, rules, postingService, auditService, subjectService, reconciliationRepository,
            lifecycleWriteGuard, transactionManager, tableRoutes, fundService, null, null, null);
    }

    public FundVoucherAutomationService(FundRepository transactions, FundVoucherRuleRepository rules,
        FundVoucherPostingService postingService, AuditService auditService, AccountingSubjectService subjectService,
        BankReconciliationRepository reconciliationRepository, TenantLifecycleWriteGuard lifecycleWriteGuard,
        PlatformTransactionManager transactionManager, TenantTableRouteService tableRoutes, FundService fundService,
        EnterpriseFundVoucherRuleMapper ruleMapper, EnterpriseBankReconciliationMapper enterpriseReconciliationMapper) {
        this(transactions, rules, postingService, auditService, subjectService, reconciliationRepository,
            lifecycleWriteGuard, transactionManager, tableRoutes, fundService, ruleMapper,
            enterpriseReconciliationMapper, null);
    }

    public FundVoucherAutomationService(FundRepository transactions, FundVoucherRuleRepository rules,
        FundVoucherPostingService postingService, AuditService auditService, AccountingSubjectService subjectService,
        BankReconciliationRepository reconciliationRepository, TenantLifecycleWriteGuard lifecycleWriteGuard,
        PlatformTransactionManager transactionManager, TenantTableRouteService tableRoutes, FundService fundService,
        EnterpriseFundVoucherRuleMapper ruleMapper, EnterpriseBankReconciliationMapper enterpriseReconciliationMapper,
        EnterpriseFundVoucherTaskMapper taskMapper) {
        this(transactions, rules, postingService, auditService, subjectService, reconciliationRepository,
            lifecycleWriteGuard, transactionManager, tableRoutes, fundService, ruleMapper,
            enterpriseReconciliationMapper, taskMapper, null);
    }

    @Autowired
    public FundVoucherAutomationService(FundRepository transactions, FundVoucherRuleRepository rules,
        FundVoucherPostingService postingService, AuditService auditService, AccountingSubjectService subjectService,
        BankReconciliationRepository reconciliationRepository, TenantLifecycleWriteGuard lifecycleWriteGuard,
        PlatformTransactionManager transactionManager, TenantTableRouteService tableRoutes, FundService fundService,
        EnterpriseFundVoucherRuleMapper ruleMapper, EnterpriseBankReconciliationMapper enterpriseReconciliationMapper,
        EnterpriseFundVoucherTaskMapper taskMapper, TenantSystemTaskAuditWriter systemTaskAuditWriter) {
        this.transactions = transactions; this.rules = rules; this.postingService = postingService;
        this.auditService = auditService; this.subjectService = subjectService;
        this.reconciliationRepository = reconciliationRepository;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.fundBusinessTransaction = transactionManager == null ? null : requiresNewTransaction(transactionManager);
        this.scheduledWriteTransaction = transactionManager == null ? null
            : requiresNewScheduledTransaction(transactionManager, false);
        this.scheduledReadTransaction = transactionManager == null ? null : requiresNewReadTransaction(transactionManager);
        this.tableRoutes = tableRoutes;
        this.fundService = fundService;
        this.ruleMapper = ruleMapper;
        this.enterpriseReconciliationMapper = enterpriseReconciliationMapper;
        this.taskMapper = taskMapper;
        this.systemTaskAuditWriter = systemTaskAuditWriter;
    }

    @Autowired
    public void setModuleAudit(TenantAssetFundBusinessAudit moduleAudit) {
        this.moduleAudit = moduleAudit;
    }

    @Autowired
    void setArchivePrefetcher(PlatformCreationArchivePrefetcher archivePrefetcher) {
        this.archivePrefetcher = Objects.requireNonNull(archivePrefetcher);
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public List<FundVoucherRule> listRules(String tenantCode) {
        try (FundBusinessScope scope = readScope(tenantCode, FundBusinessAction.RULE_VIEW)) {
            return scope == null ? rules.findRules(tenantCode) : ruleMapper().findRules(scope);
        }
    }
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public List<FundVoucherAutomationTask> listTasks(String tenantCode) {
        try (FundBusinessScope scope = readScope(tenantCode, FundBusinessAction.TASK_VIEW)) {
            return scope == null ? rules.findTasks(tenantCode) : taskMapper().findTasks(scope);
        }
    }

    public List<String> automaticTenants() {
        if (tableRoutes != null) {
            throw new IllegalStateException("企业资金制证定时租户发现需受支持的可信企业枚举路由");
        }
        return rules.findAutomaticTenants();
    }

    public void executeScheduled(FundVoucherAutomationScheduler.Invocation invocation) {
        if (invocation == null) throw new IllegalArgumentException("定时制证调用凭据不能为空");
        invocation.requireActive();
        if (tableRoutes == null) {
            executeScheduledLegacy(invocation.period());
            return;
        }
        if (scheduledReadTransaction == null || scheduledWriteTransaction == null || systemTaskAuditWriter == null) {
            throw new IllegalStateException("定时制证依赖可信路由、事务与系统任务审计");
        }
        List<ScheduledTenantTarget> targets = scheduledReadTransaction.execute(status ->
            tableRoutes.scheduledTargets(invocation));
        if (targets == null) throw new IllegalStateException("定时制证目标列表无效");
        for (ScheduledTenantTarget target : targets) executeScheduledTarget(invocation, target);
    }

    private synchronized void executeScheduledLegacy(YearMonth period) {
        automaticTenants().forEach(tenant -> executeAutomatic(tenant, period.getYear(), period.getMonthValue()));
    }

    private void executeScheduledTarget(FundVoucherAutomationScheduler.Invocation invocation,
        ScheduledTenantTarget target) {
        FundVoucherAutomationTask task = scheduledWriteTransaction.execute(status -> startScheduledTask(invocation, target));
        if (task == null) return;
        for (int index = 0; index < task.items().size(); index++) {
            executeScheduledItem(invocation, target, task.taskId(), index + 1,
                task.items().get(index).transactionNo());
        }
        finishScheduledTask(invocation, target, task.taskId());
    }

    private void withScheduledFundArchive(FundVoucherAutomationScheduler.Invocation invocation,
        ScheduledTenantTarget target, long taskId, Integer ordinal, Consumer<TenantBusinessArchive> work) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            scheduledWriteTransaction.executeWithoutResult(status -> work.accept(null));
            return;
        }
        var source = scheduledWriteTransaction.execute(status -> {
            try (ScheduledTaskScope scheduled = tableRoutes.currentScheduledTask(invocation, target);
                 FundBusinessScope scope = tableRoutes.currentScheduledFundBusiness(scheduled)) {
                var task = taskMapper().findTaskHeader(scope, taskId)
                    .orElseThrow(FundVoucherAutomationService::invalidAutomationReadback);
                YearMonth period = scheduled.getPeriod();
                if (!"SCHEDULED".equals(task.triggerSource()) || task.year() != period.getYear()
                    || task.month() != period.getMonthValue()) throw invalidAutomationReadback();
                if (ordinal == null) {
                    return task.status() == null && task.finishedAtText() == null
                        ? new ScheduledFundArchiveSource(invocation, scheduled, scheduledFundTaskIdentity(task.id(), false))
                        : null;
                }
                var item = taskMapper().requireTaskItem(scope, taskId, ordinal);
                return item.status() == null ? new ScheduledFundArchiveSource(invocation, scheduled,
                    scheduledFundItemIdentity(item.taskId(), item.ordinal())) : null;
            }
        });
        withTaskArchive(source == null ? null : () -> archivePrefetcher.prefetchScheduledFundTask(source), run -> {
            scheduledWriteTransaction.executeWithoutResult(status -> {
                run.trackCompletion();
                work.accept(run.archive());
            });
            return null;
        });
    }

    private FundVoucherAutomationTask requireScheduledFundTask(ScheduledTaskScope scheduled, FundBusinessScope scope,
        long taskId) {
        var task = taskMapper().findTask(scope, taskId).orElseThrow(FundVoucherAutomationService::invalidAutomationReadback);
        YearMonth period = scheduled.getPeriod();
        if (task.taskId() != taskId || !scheduled.getTenantCode().equals(task.tenantCode()) || task.year() != period.getYear()
            || task.month() != period.getMonthValue() || !"SCHEDULED".equals(task.triggerSource())) {
            throw invalidAutomationReadback();
        }
        return task;
    }

    private static AuditEventIdentity scheduledFundItemIdentity(long taskId, int ordinal) {
        return new AuditEventIdentity("fund.automation.item-result.v1", Long.toString(taskId), Integer.toString(ordinal));
    }

    private static AuditEventIdentity scheduledFundTaskIdentity(long taskId, boolean created) {
        return new AuditEventIdentity(created ? "fund.automation.task-created.v1" : "fund.automation.task-completed.v1",
            Long.toString(taskId), null);
    }

    public static final class ScheduledFundArchiveSource {
        private final FundVoucherAutomationScheduler.Invocation invocation;
        private final org.springframework.security.core.context.SecurityContext security =
            org.springframework.security.core.context.SecurityContextHolder.getContext();
        private final org.springframework.security.core.Authentication authentication = security.getAuthentication();
        private final long tenantId;
        private final String tenantCode;
        private final AuditEventIdentity identity;

        private ScheduledFundArchiveSource(FundVoucherAutomationScheduler.Invocation invocation, ScheduledTaskScope scope,
            AuditEventIdentity identity) {
            scope.checkCurrentAction();
            if (!invocation.period().equals(scope.getPeriod())) throw invalidAutomationReadback();
            this.invocation = invocation;
            tenantId = scope.getTenantId();
            tenantCode = scope.getTenantCode();
            this.identity = identity;
        }

        public void requireCurrent() {
            invocation.requireActive();
            if (org.springframework.security.core.context.SecurityContextHolder.getContext() != security
                || security.getAuthentication() != authentication) throw invalidAutomationReadback();
        }

        public long tenantId() { requireCurrent(); return tenantId; }
        public String tenantCode() { requireCurrent(); return tenantCode; }
        public AuditEventIdentity identity() { requireCurrent(); return identity; }
    }

    private FundVoucherAutomationTask startScheduledTask(FundVoucherAutomationScheduler.Invocation invocation,
        ScheduledTenantTarget target) {
        invocation.requireActive();
        try (ScheduledTaskScope scheduled = tableRoutes.currentScheduledTask(invocation, target);
             FundBusinessScope scope = tableRoutes.currentScheduledFundBusiness(scheduled)) {
            String tenantCode = scheduled.getTenantCode();
            YearMonth period = scheduled.getPeriod();
            List<String> transactionNos = fundService.findTransactionsWithDimensions(scope, tenantCode).stream()
                .filter(transaction -> transaction.year() == period.getYear()
                    && transaction.month() == period.getMonthValue())
                .filter(transaction -> value(transaction.voucherNo()).isBlank())
                .filter(transaction -> matchedRules(scope, transaction).stream().anyMatch(FundVoucherRule::automatic))
                .map(FundTransaction::transactionNo).toList();
            if (transactionNos.isEmpty()) return null;
            List<FundVoucherAutomationItem> pendingItems = transactionNos.stream()
                .map(no -> new FundVoucherAutomationItem(no, null, null, null, null, null, null)).toList();
            FundVoucherAutomationTask draft = new FundVoucherAutomationTask(0, tenantCode, period.getYear(),
                period.getMonthValue(), "SCHEDULED", "system", null, 0, 0, pendingItems,
                LocalDateTime.now(), null);
            TenantSystemTaskAuditWriter.Context audit = systemTaskAuditWriter.beginFund(scheduled, null);
            FundVoucherAutomationTask persisted = insertVerifiedTaskDraft(scope, draft);
            audit.appendFundTask(new ScheduledFundTaskAuditIntent(scheduled, persisted, true), null);
            return persisted;
        }
    }

    private void executeScheduledItem(FundVoucherAutomationScheduler.Invocation invocation,
        ScheduledTenantTarget target, long taskId, int ordinal, String transactionNo) {
        FundVoucherRule[] selectedRule = new FundVoucherRule[1];
        try {
            withScheduledFundArchive(invocation, target, taskId, ordinal, archive -> {
                selectedRule[0] = null;
                invocation.requireActive();
                try (ScheduledTaskScope scheduled = tableRoutes.currentScheduledTask(invocation, target);
                     FundBusinessScope scope = tableRoutes.currentScheduledFundBusiness(scheduled)) {
                    var current = requireScheduledFundTask(scheduled, scope, taskId);
                    FundVoucherAutomationItem item = scheduledItem(current, ordinal, transactionNo);
                    if (item.status() != null) return;
                    YearMonth period = scheduled.getPeriod();
                    FundTransaction transaction = fundService.findTransactionWithDimensions(scope,
                        scheduled.getTenantCode(), transactionNo).orElse(null);
                    if (transaction == null || transaction.year() != period.getYear()
                        || transaction.month() != period.getMonthValue()) {
                        completeScheduledItem(scheduled, scope, current, ordinal, null, "异常",
                            "流水不存在或不属于所选期间", null, null, archive);
                        return;
                    }
                    List<FundVoucherCandidate> candidates = postingService.candidatesForScheduled(
                        scheduled, scope, transaction);
                    if (!candidates.isEmpty()) {
                        completeScheduledItem(scheduled, scope, current, ordinal, null, "待确认关联",
                            "发现 " + candidates.size() + " 个已有凭证候选，须由用户确认关联，不自动生成第二张凭证",
                            null, null, archive);
                        return;
                    }
                    List<FundVoucherRule> matched = matchedRules(scope, transaction);
                    if (matched.isEmpty()) {
                        completeScheduledItem(scheduled, scope, current, ordinal, null, "异常",
                            "未命中启用的资金制证规则", null, null, archive);
                        return;
                    }
                    int priority = matched.get(0).priority();
                    List<FundVoucherRule> top = matched.stream().filter(rule -> rule.priority() == priority).toList();
                    if (top.size() != 1) {
                        completeScheduledItem(scheduled, scope, current, ordinal, null, "异常",
                            "相同优先级存在多条规则冲突", null, null, archive);
                        return;
                    }
                    selectedRule[0] = top.get(0);
                    FundVoucherPostingStatus created = postingService.confirmForScheduled(scheduled, scope,
                        transactionNo, new FundVoucherPostingRequest(scheduled.getTenantCode(),
                            selectedRule[0].counterpartSubjectCode()));
                    completeScheduledItem(scheduled, scope, current, ordinal, selectedRule[0], "草稿已生成",
                        "规则 v" + selectedRule[0].version(), created.voucherId(), created.voucherNo(), archive);
                }
            });
        } catch (BusinessException rejected) {
            if (!isRecognizedBusinessRejection(rejected)) throw rejected;
            completeScheduledFailure(invocation, target, taskId, ordinal, transactionNo,
                selectedRule[0], rejected.getMessage());
        }
    }

    private void completeScheduledFailure(FundVoucherAutomationScheduler.Invocation invocation,
        ScheduledTenantTarget target, long taskId, int ordinal, String transactionNo, FundVoucherRule selectedRule,
        String message) {
        withScheduledFundArchive(invocation, target, taskId, ordinal, archive -> {
            invocation.requireActive();
            try (ScheduledTaskScope scheduled = tableRoutes.currentScheduledTask(invocation, target);
                 FundBusinessScope scope = tableRoutes.currentScheduledFundBusiness(scheduled)) {
                var current = requireScheduledFundTask(scheduled, scope, taskId);
                FundVoucherAutomationItem item = scheduledItem(current, ordinal, transactionNo);
                if (item.status() != null) return;
                completeScheduledItem(scheduled, scope, current, ordinal, selectedRule, "异常", message, null, null,
                    archive);
            }
        });
    }

    private void completeScheduledItem(ScheduledTaskScope scheduled, FundBusinessScope scope,
        FundVoucherAutomationTask before, int ordinal, FundVoucherRule selectedRule, String status, String message,
        Long voucherId, String voucherNo, TenantBusinessArchive archive) {
        var mapper = taskMapper();
        var previous = mapper.requireTaskItem(scope, before.taskId(), ordinal);
        if (previous.status() != null) throw new IllegalStateException("资金制证明细已完成");
        var audit = systemTaskAuditWriter.beginFundItem(scheduled, before);
        if (selectedRule != null) mapper.selectRule(scope, previous.taskId(), previous.ordinal(), selectedRule);
        mapper.completeItem(scope, previous.taskId(), previous.ordinal(), status, message, voucherId, voucherNo);
        var written = requireWrittenTaskItem(scope,
            completedTaskItem(previous, selectedRule, status, message, voucherId, voucherNo));
        audit.appendFundItem(new ScheduledFundItemAuditIntent(scheduled, previous, written), archive);
    }

    /** 只由资金任务实际完成并读回已持久化明细后构造。 */
    public static final class ScheduledFundItemAuditIntent {
        private final ScheduledTaskScope scope;
        private final long taskId;
        private final com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity sourceIdentity;
        private final String beforeSnapshot;
        private final String afterSnapshot;
        private boolean claimed;

        private ScheduledFundItemAuditIntent(ScheduledTaskScope scope, FundVoucherTaskItemPersistenceRow previous,
            FundVoucherTaskItemPersistenceRow written) {
            this.scope = scope;
            this.taskId = written.taskId();
            this.sourceIdentity = scheduledFundItemIdentity(taskId, written.ordinal());
            this.beforeSnapshot = taskItemAuditSnapshot(previous);
            this.afterSnapshot = taskItemAuditSnapshot(written);
        }

        public void claim(ScheduledTaskScope supplied, Long expectedTaskId) {
            if (scope != supplied || claimed || expectedTaskId == null || expectedTaskId.longValue() != taskId) {
                throw new IllegalStateException("资金制证明细审计来源不一致");
            }
            scope.checkCurrentAction();
            claimed = true;
        }

        public long taskId() { return taskId; }
        public com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity sourceIdentity() { return sourceIdentity; }
        public String beforeSnapshot() { return beforeSnapshot; }
        public String afterSnapshot() { return afterSnapshot; }

    }

    private void finishScheduledTask(FundVoucherAutomationScheduler.Invocation invocation,
        ScheduledTenantTarget target, long taskId) {
        withScheduledFundArchive(invocation, target, taskId, null, archive -> {
            invocation.requireActive();
            try (ScheduledTaskScope scheduled = tableRoutes.currentScheduledTask(invocation, target);
                 FundBusinessScope scope = tableRoutes.currentScheduledFundBusiness(scheduled)) {
                var before = requireScheduledFundTask(scheduled, scope, taskId);
                if (before.items() == null || before.items().isEmpty()
                    || before.items().stream().anyMatch(item -> item.status() == null)) {
                    throw new IllegalStateException("资金自动制证任务仍有未完成明细，汇总保持未终结");
                }
                int successCount = (int) before.items().stream()
                    .filter(item -> "草稿已生成".equals(item.status())).count();
                int failureCount = before.items().size() - successCount;
                String taskStatus = successCount == before.items().size() ? "成功"
                    : successCount == 0 ? "失败" : "部分失败";
                if (before.status() != null || before.finishedAt() != null) {
                    if (before.finishedAt() == null || !taskStatus.equals(before.status())
                        || before.successCount() != successCount || before.failureCount() != failureCount) {
                        throw new IllegalStateException("已完成的资金自动制证任务与逐笔结果不一致");
                    }
                    return;
                }
                var audit = systemTaskAuditWriter.beginFund(scheduled, before);
                LocalDateTime finishedAt = LocalDateTime.now();
                FundVoucherAutomationTask after = taskMapper().finishTask(scope, taskId, taskStatus,
                    successCount, failureCount, finishedAt.toString());
                var expected = new FundVoucherAutomationTask(before.taskId(), before.tenantCode(), before.year(),
                    before.month(), before.triggerSource(), before.operator(), taskStatus, successCount, failureCount,
                    before.items(), before.startedAt(), finishedAt);
                if (!expected.equals(after)) throw new IllegalStateException("资金自动制证任务汇总事实与存储不一致");
                audit.appendFundTask(new ScheduledFundTaskAuditIntent(scheduled, after, false), archive);
            }
        });
    }

    /** 来自实际新任务或唯一一次汇总完成的写后读回。 */
    public static final class ScheduledFundTaskAuditIntent {
        private final ScheduledTaskScope scope;
        private final FundVoucherAutomationTask written;
        private final boolean created;
        private boolean claimed;

        private ScheduledFundTaskAuditIntent(ScheduledTaskScope scope, FundVoucherAutomationTask written, boolean created) {
            this.scope = scope;
            this.written = written;
            this.created = created;
        }

        public FundVoucherAutomationTask claim(ScheduledTaskScope supplied, Long previousTaskId) {
            if (scope != supplied || claimed || created != (previousTaskId == null)
                || previousTaskId != null && previousTaskId.longValue() != written.taskId()) {
                throw new IllegalStateException("资金自动制证任务审计来源不一致");
            }
            scope.checkCurrentAction();
            claimed = true;
            return written;
        }

        public AuditEventIdentity sourceIdentity() { return scheduledFundTaskIdentity(written.taskId(), created); }
    }

    private FundVoucherAutomationItem scheduledItem(FundVoucherAutomationTask task, int ordinal,
        String transactionNo) {
        if (task.taskId() <= 0 || task.items() == null || ordinal <= 0 || ordinal > task.items().size()) {
            throw new IllegalStateException("资金自动制证任务明细索引无效");
        }
        FundVoucherAutomationItem item = task.items().get(ordinal - 1);
        if (item == null || !transactionNo.equals(item.transactionNo())) {
            throw new IllegalStateException("资金自动制证任务明细顺序不一致");
        }
        return item;
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public List<FundVoucherRecommendation> recommendations(String tenantCode) {
        try (FundBusinessScope scope = readScope(tenantCode, FundBusinessAction.RECOMMEND)) {
            List<FundTransaction> rows = scope == null ? transactions.findTransactions(tenantCode)
                : fundService.findTransactionsWithDimensions(scope, tenantCode);
            return rows.stream().map(transaction -> recommend(scope, transaction)).toList();
        }
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public FundVoucherRecommendation ignore(String tenantCode, String transactionNo, String reason, String operator) {
        try (FundBusinessScope scope = writableScope(tenantCode, FundBusinessAction.IGNORE)) {
            guard(tenantCode);
            FundTransaction current = (scope == null ? transactions.findTransaction(tenantCode, transactionNo)
                : fundService.findTransactionWithDimensions(scope, tenantCode, transactionNo))
                .orElseThrow(() -> bad(4733, "资金流水不存在"));
            if (!value(current.voucherNo()).isBlank()) throw bad(4767, "已生成或关联凭证的资金流水不能忽略");
            if (scope != null && (reason == null || reason.isBlank())) throw bad(4768, "忽略原因不能为空");
            if (scope != null && "已忽略".equals(current.status())) return recommend(scope, current);
            FundTransaction ignored = withStatus(current, "已忽略");
            if (scope == null) {
                transactions.saveTransaction(ignored);
                if (auditService != null) auditService.record(tenantCode, "忽略资金流水制证", "资金流水", transactionNo,
                    current.status(), "已忽略；原因：" + value(reason) + "；操作人：" + value(operator));
                return recommend(null, ignored);
            }
            var audit = requireModuleAudit().beginFund(scope, "忽略资金流水制证", "资金流水", Long.toString(current.transactionId()));
            fundService.saveTransaction(scope, ignored);
            FundTransaction written = fundService.findTransactionWithDimensions(scope, tenantCode, transactionNo)
                .orElseThrow(FundVoucherAutomationService::invalidAutomationReadback);
            if (written.transactionId() != current.transactionId() || written.year() != current.year()
                || written.month() != current.month() || !ignored.status().equals(written.status())
                || !Objects.equals(current.voucherNo(), written.voucherNo())) throw invalidAutomationReadback();
            FundVoucherRecommendation result = recommend(scope, written);
            audit.appendSuccess(ignoreAuditFacts(current).toString(), ignoreAuditFacts(written).put("reason", reason).toString());
            return result;
        }
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public FundVoucherRule saveRule(FundVoucherRuleRequest request) {
        try (FundBusinessScope scope = writableScope(request.tenantCode(), FundBusinessAction.RULE_MANAGE)) {
            guard(request.tenantCode());
            if (request.minAmount() != null && request.maxAmount() != null
                && request.minAmount().compareTo(request.maxAmount()) > 0) {
                throw bad(4760, "最小金额不能大于最大金额");
            }
            if (YearMonth.parse(request.effectiveStart()).isAfter(YearMonth.parse(request.effectiveEnd()))) {
                throw bad(4761, "规则生效起始期间不能晚于结束期间");
            }
            if (request.automatic() && !request.enabled()) throw bad(4763, "次月自动生成规则必须先启用");
            if (!value(request.accountCode()).isBlank()) {
                FundAccount account = (scope == null ? transactions.findAccount(request.tenantCode(), request.accountCode())
                    : fundService.findAccount(request.tenantCode(), request.accountCode(), scope))
                    .orElseThrow(() -> bad(4764, "资金账户不存在"));
                if (!account.enabled()) throw bad(4765, "资金账户已停用");
            }
            if (subjectService != null) {
                int year = YearMonth.parse(request.effectiveStart()).getYear();
                var subject = scope == null
                    ? subjectService.find(request.tenantCode(), year, request.counterpartSubjectCode())
                    : subjectService.findForFundBusiness(scope, year, request.counterpartSubjectCode());
                if (!subject.enabled() || !subject.leaf()) throw bad(4766, "对方科目必须是生效年度的启用末级科目");
            }
            List<FundVoucherRule> existing = scope == null ? rules.findRules(request.tenantCode()) : ruleMapper().findRules(scope);
            FundVoucherRule current = existing.stream().filter(rule -> rule.ruleName().equals(request.ruleName()))
                .max(Comparator.comparingInt(FundVoucherRule::version)).orElse(null);
            String settlementCode = value(request.settlementMethodCode());
            if (!settlementCode.isBlank() && (current == null || !settlementCode.equals(current.settlementMethodCode())
                || (!current.enabled() && request.enabled()))) {
                fundService.enabledMethod(scope, request.tenantCode(), settlementCode);
            }
            int version = current == null ? 1 : current.version() + 1;
            FundVoucherRule candidate = new FundVoucherRule(0, request.tenantCode(), request.ruleName(), version,
                value(request.accountCode()), request.direction(), settlementCode,
                value(request.counterpartyKeyword()), value(request.summaryKeyword()), zero(request.minAmount()),
                request.maxAmount(), request.effectiveStart(), request.effectiveEnd(), request.priority(),
                request.counterpartSubjectCode(), request.enabled(), request.automatic(), LocalDateTime.now());
            if (scope == null) {
                FundVoucherRule saved = rules.save(candidate);
                if (auditService != null) auditService.record(request.tenantCode(), SAVE_RULE_ACTION,
                    RULE_TARGET_TYPE, Long.toString(saved.ruleId()), null, saved);
                return saved;
            }
            var auditWriter = requireModuleAudit();
            var pending = FundService.reserveFundAuditAtCommit();
            FundVoucherRule saved = ruleMapper().insert(scope, candidate);
            var proof = new RuleVersionAuditProof(scope, saved);
            var audit = auditWriter.beginFund(scope, SAVE_RULE_ACTION, RULE_TARGET_TYPE, proof.sourceIdentity.eventKey());
            pending.prepare(() -> audit.appendFundRuleVersion(proof));
            return saved;
        }
    }

    public FundVoucherAutomationTask execute(String tenantCode, int year, int month, List<String> transactionNos,
        String source, String operator) {
        if (transactionNos == null || transactionNos.isEmpty()) throw bad(4762, "请至少选择一笔资金流水");
        if (tableRoutes != null) return executeRouted(tenantCode, year, month, transactionNos, source, operator);
        return executeLegacy(tenantCode, year, month, transactionNos, source, operator);
    }

    private synchronized FundVoucherAutomationTask executeLegacy(String tenantCode, int year, int month,
        List<String> transactionNos, String source, String operator) {
        long taskId = rules.nextTaskId();
        LocalDateTime started = LocalDateTime.now();
        List<FundVoucherAutomationItem> items = new ArrayList<>();
        for (String no : transactionNos.stream().distinct().toList()) {
            FundTransaction transaction = transactions.findTransaction(tenantCode, no).orElse(null);
            if (transaction == null || transaction.year() != year || transaction.month() != month) {
                items.add(new FundVoucherAutomationItem(no, "异常", "流水不存在或不属于所选期间", null, null, null, ""));
                continue;
            }
            List<FundVoucherCandidate> candidates = postingService.candidates(no, tenantCode);
            if (!candidates.isEmpty()) {
                items.add(new FundVoucherAutomationItem(no, "待确认关联",
                    "发现 " + candidates.size() + " 个已有凭证候选，须由用户确认关联，不自动生成第二张凭证",
                    null, null, null, ""));
                continue;
            }
            List<FundVoucherRule> matched = matchedRules(transaction);
            if (matched.isEmpty()) {
                items.add(new FundVoucherAutomationItem(no, "异常", "未命中启用的资金制证规则", null, null, null, ""));
                continue;
            }
            int priority = matched.get(0).priority();
            List<FundVoucherRule> top = matched.stream().filter(rule -> rule.priority() == priority).toList();
            if (top.size() != 1) {
                items.add(new FundVoucherAutomationItem(no, "异常", "相同优先级存在多条规则冲突", null, null, null, ""));
                continue;
            }
            FundVoucherRule rule = top.get(0);
            try {
                FundVoucherPostingStatus status = postingService.confirm(no,
                    new FundVoucherPostingRequest(tenantCode, rule.counterpartSubjectCode()));
                items.add(new FundVoucherAutomationItem(no, "草稿已生成", "规则 v" + rule.version(), rule.ruleId(), rule.version(),
                    status.voucherId(), status.voucherNo()));
            } catch (RuntimeException exception) {
                items.add(new FundVoucherAutomationItem(no, "异常", exception.getMessage(), rule.ruleId(), rule.version(), null, ""));
            }
        }
        int success = (int) items.stream().filter(item -> "草稿已生成".equals(item.status())).count();
        FundVoucherAutomationTask task = new FundVoucherAutomationTask(taskId, tenantCode, year, month, source, operator,
            success == items.size() ? "成功" : success == 0 ? "失败" : "部分失败", success, items.size() - success,
            items, started, LocalDateTime.now());
        return saveTaskAndAudit(tenantCode, task);
    }

    public FundVoucherAutomationTask executeAutomatic(String tenantCode, int year, int month) {
        if (tableRoutes != null) {
            throw new IllegalStateException("企业资金定时制证只能使用可信调度调用凭据");
        }
        List<String> selected = transactions.findTransactions(tenantCode).stream()
            .filter(tx -> tx.year() == year && tx.month() == month).filter(tx -> value(tx.voucherNo()).isBlank())
            .filter(tx -> matchedRules(tx).stream().anyMatch(FundVoucherRule::automatic)).map(FundTransaction::transactionNo).toList();
        if (selected.isEmpty()) return new FundVoucherAutomationTask(0, tenantCode, year, month, "SCHEDULED", "system",
            "无待处理流水", 0, 0, List.of(), LocalDateTime.now(), LocalDateTime.now());
        return execute(tenantCode, year, month, selected, "SCHEDULED", "system");
    }

    private FundVoucherAutomationTask executeRouted(String tenantCode, int year, int month,
        List<String> transactionNos, String source, String operator) {
        List<String> uniqueTransactionNos = transactionNos.stream().distinct().toList();
        if (uniqueTransactionNos.stream().anyMatch(no -> no == null || no.isBlank())) {
            throw bad(4762, "资金流水编号不能为空");
        }
        ZonedDateTime started = ZonedDateTime.now();
        List<FundVoucherAutomationItem> pendingItems = uniqueTransactionNos.stream()
            .map(no -> new FundVoucherAutomationItem(no, null, null, null, null, null, null)).toList();
        FundVoucherAutomationTask draft = new FundVoucherAutomationTask(0, tenantCode, year, month, source,
            operator, null, 0, 0, pendingItems, started.toLocalDateTime(), null);
        FundVoucherAutomationTask persisted = executeInNewWriteTransaction(tenantCode,
            FundBusinessAction.AUTO_VOUCHER_EXECUTE, scope -> startRoutedTask(scope, draft, started.toInstant()));

        for (int index = 0; index < uniqueTransactionNos.size(); index++) {
            String transactionNo = uniqueTransactionNos.get(index);
            int ordinal = index + 1;
            FundVoucherRule selectedRule = null;
            try {
                FundTransaction transaction = executeInNewWriteTransaction(tenantCode,
                    FundBusinessAction.AUTO_VOUCHER_EXECUTE,
                    scope -> fundService.findTransactionWithDimensions(scope, tenantCode, transactionNo).orElse(null));
                if (transaction == null || transaction.year() != year || transaction.month() != month) {
                    completeTaskItemInNewTransaction(tenantCode, persisted.taskId(), ordinal, "异常",
                        "流水不存在或不属于所选期间", null, null);
                    continue;
                }
                List<FundVoucherCandidate> candidates = postingService.candidates(transactionNo, tenantCode);
                if (!candidates.isEmpty()) {
                    completeTaskItemInNewTransaction(tenantCode, persisted.taskId(), ordinal, "待确认关联",
                        "发现 " + candidates.size() + " 个已有凭证候选，须由用户确认关联，不自动生成第二张凭证",
                        null, null);
                    continue;
                }
                List<FundVoucherRule> matched = executeInNewWriteTransaction(tenantCode,
                    FundBusinessAction.AUTO_VOUCHER_EXECUTE, scope -> matchedRules(scope, transaction));
                if (matched.isEmpty()) {
                    completeTaskItemInNewTransaction(tenantCode, persisted.taskId(), ordinal, "异常",
                        "未命中启用的资金制证规则", null, null);
                    continue;
                }
                int priority = matched.get(0).priority();
                List<FundVoucherRule> top = matched.stream().filter(rule -> rule.priority() == priority).toList();
                if (top.size() != 1) {
                    completeTaskItemInNewTransaction(tenantCode, persisted.taskId(), ordinal, "异常",
                        "相同优先级存在多条规则冲突", null, null);
                    continue;
                }
                selectedRule = top.get(0);
                FundVoucherRule ruleToPersist = selectedRule;
                executeInNewWriteTransaction(tenantCode, FundBusinessAction.AUTO_VOUCHER_EXECUTE, scope -> {
                    var mapper = taskMapper();
                    var before = mapper.requireTaskItem(scope, persisted.taskId(), ordinal);
                    if (before.status() != null || !transactionNo.equals(before.transactionNo())) {
                        throw invalidAutomationReadback();
                    }
                    mapper.selectRule(scope, persisted.taskId(), ordinal, ruleToPersist);
                    requireWrittenTaskItem(scope, new FundVoucherTaskItemPersistenceRow(before.taskId(), before.ordinal(),
                        before.transactionNo(), before.status(), before.message(), ruleToPersist.ruleId(),
                        ruleToPersist.version(), before.voucherId(), before.voucherNo()));
                    return null;
                });
                var postingRequest = new FundVoucherPostingRequest(tenantCode, selectedRule.counterpartSubjectCode());
                withManualTaskArchive(tenantCode, persisted.taskId(), ordinal, run ->
                    postingService.confirm(transactionNo, postingRequest, status -> {
                        run.trackCompletion();
                        String message = "规则 v" + ruleToPersist.version();
                        completeTaskItemInCurrentTransaction(tenantCode, persisted.taskId(), ordinal,
                            "草稿已生成", message, status.voucherId(), status.voucherNo(), run.archive());
                    }));
            } catch (BusinessException rejected) {
                if (!isRecognizedBusinessRejection(rejected)) throw rejected;
                completeTaskItemInNewTransaction(tenantCode, persisted.taskId(), ordinal, "异常",
                    rejected.getMessage(), null, null);
            }
        }
        return summarizeRoutedTask(tenantCode, persisted.taskId());
    }

    private FundVoucherAutomationTask saveTaskAndAudit(String tenantCode, FundVoucherAutomationTask task) {
        if (fundBusinessTransaction == null) {
            if (lifecycleWriteGuard != null) {
                throw new IllegalStateException("资金自动制证汇总事务未配置");
            }
            rules.saveTask(task);
            auditService.record(tenantCode, "执行资金自动制证任务", "资金制证任务", Long.toString(task.taskId()), null, task);
            return task;
        }
        fundBusinessTransaction.executeWithoutResult(status -> {
            guard(tenantCode);
            rules.saveTask(task);
            auditService.record(tenantCode, "执行资金自动制证任务", "资金制证任务", Long.toString(task.taskId()), null, task);
        });
        return task;
    }

    private TransactionTemplate requiresNewTransaction(PlatformTransactionManager transactionManager) {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return transaction;
    }

    private TransactionTemplate requiresNewScheduledTransaction(PlatformTransactionManager transactionManager,
        boolean readOnly) {
        TransactionTemplate transaction = requiresNewTransaction(transactionManager);
        transaction.setReadOnly(readOnly);
        return transaction;
    }

    private TransactionTemplate requiresNewReadTransaction(PlatformTransactionManager transactionManager) {
        return requiresNewScheduledTransaction(transactionManager, true);
    }

    private <T> T executeInNewWriteTransaction(String tenantCode, FundBusinessAction action,
        java.util.function.Function<FundBusinessScope, T> operation) {
        if (fundBusinessTransaction == null) {
            throw new IllegalStateException("资金制证受保护事务未配置");
        }
        return fundBusinessTransaction.execute(status -> {
            try (FundBusinessScope scope = writableScope(tenantCode, action)) {
                guard(tenantCode);
                return operation.apply(scope);
            }
        });
    }

    private <T> T withManualTaskArchive(String tenantCode, long taskId, Integer ordinal,
        Function<TaskArchiveRun, T> work) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            return work.apply(new TaskArchiveRun(null));
        }
        var source = executeInNewWriteTransaction(tenantCode, FundBusinessAction.AUTO_VOUCHER_EXECUTE, scope -> {
            if (ordinal == null) {
                var task = taskMapper().findTaskHeader(scope, taskId)
                    .orElseThrow(FundVoucherAutomationService::invalidAutomationReadback);
                return task.finishedAtText() == null && task.status() == null
                    ? new ManualTaskArchiveSource(scope, manualTaskIdentity(ManualTaskEvent.COMPLETED, task.id(), null))
                    : null;
            }
            var item = taskMapper().requireTaskItem(scope, taskId, ordinal);
            return item.status() == null ? new ManualTaskArchiveSource(scope,
                manualTaskIdentity(ManualTaskEvent.ITEM_RESULT, item.taskId(), item.ordinal())) : null;
        });
        return withTaskArchive(source == null ? null : () -> archivePrefetcher.prefetchManualFundTask(source), work);
    }

    private <T> T withTaskArchive(Supplier<TenantBusinessArchive> prefetch, Function<TaskArchiveRun, T> work) {
        if (prefetch == null) return work.apply(new TaskArchiveRun(null));
        if (archivePrefetcher == null) throw new IllegalStateException("资金制证任务归档读取未装配");
        for (int attempt = 1; ; attempt++) {
            var run = new TaskArchiveRun(prefetch.get());
            try {
                return work.apply(run);
            } catch (ArchiveSnapshotChanged changed) {
                if (run.completion().get() != TransactionSynchronization.STATUS_ROLLED_BACK || attempt == 3) throw changed;
            }
        }
    }

    private record TaskArchiveRun(TenantBusinessArchive archive, AtomicInteger completion) {
        private TaskArchiveRun(TenantBusinessArchive archive) { this(archive, new AtomicInteger(-1)); }

        private void trackCompletion() {
            if (archive == null) return;
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) { completion.set(status); }
            });
        }
    }

    public static final class ManualTaskArchiveSource {
        private final Thread owner = Thread.currentThread();
        private final org.springframework.security.core.context.SecurityContext security =
            org.springframework.security.core.context.SecurityContextHolder.getContext();
        private final org.springframework.security.core.Authentication authentication = security.getAuthentication();
        private final org.springframework.web.context.request.RequestAttributes request =
            org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        private final long tenantId;
        private final String tenantCode;
        private final AuditEventIdentity identity;

        private ManualTaskArchiveSource(FundBusinessScope scope, AuditEventIdentity identity) {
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
                || servlet.getRequest() == null) throw new TenantLifecycleFenceException("资金制证任务归档来源已失效");
        }

        public long tenantId() { requireCurrent(); return tenantId; }
        public String tenantCode() { requireCurrent(); return tenantCode; }
        public AuditEventIdentity identity() { requireCurrent(); return identity; }
    }

    private void completeTaskItemInNewTransaction(String tenantCode, long taskId, int ordinal,
        String status, String message, Long voucherId, String voucherNo) {
        withManualTaskArchive(tenantCode, taskId, ordinal, run -> executeInNewWriteTransaction(tenantCode,
            FundBusinessAction.AUTO_VOUCHER_EXECUTE, scope -> {
                run.trackCompletion();
                completeRoutedTaskItem(scope, taskId, ordinal, status, message, voucherId, voucherNo, run.archive());
                return null;
            }));
    }

    private void completeTaskItemInCurrentTransaction(String tenantCode, long taskId, int ordinal,
        String status, String message, Long voucherId, String voucherNo, TenantBusinessArchive archive) {
        try (FundBusinessScope scope = writableScope(tenantCode, FundBusinessAction.AUTO_VOUCHER_EXECUTE)) {
            guard(tenantCode);
            completeRoutedTaskItem(scope, taskId, ordinal, status, message, voucherId, voucherNo, archive);
        }
    }

    private FundVoucherAutomationTask startRoutedTask(FundBusinessScope scope, FundVoucherAutomationTask draft, Instant started) {
        var writer = requireModuleAudit();
        var completion = new TransactionSynchronization() {
            private boolean suspended;
            private boolean appended;
            @Override public void suspend() { suspended = true; }
            @Override public void beforeCommit(boolean readOnly) {
                if (readOnly || suspended || !appended) throw invalidAutomationReadback();
            }
        };
        TransactionSynchronizationManager.registerSynchronization(completion);
        var persisted = insertVerifiedTaskDraft(scope, draft);
        writer.beginFund(scope, ManualTaskEvent.CREATED.action, "资金制证任务", Long.toString(persisted.taskId()))
            .appendFundManualTask(new ManualTaskAuditProof(scope, ManualTaskEvent.CREATED, persisted.taskId(), null,
                "{}", taskAuditSnapshot(persisted), started));
        completion.appended = true;
        return persisted;
    }

    private FundVoucherAutomationTask insertVerifiedTaskDraft(FundBusinessScope scope, FundVoucherAutomationTask draft) {
        var persisted = taskMapper().insertDraft(scope, draft);
        var expected = FundVoucherTaskPersistenceRow.fromTask(draft).withId(persisted.taskId());
        if (!expected.equals(FundVoucherTaskPersistenceRow.fromTask(persisted))
            || !Objects.equals(draft.items(), persisted.items()) || !draft.tenantCode().equals(persisted.tenantCode())) {
            throw invalidAutomationReadback();
        }
        return persisted;
    }

    private void completeRoutedTaskItem(FundBusinessScope scope, long taskId, int ordinal,
        String status, String message, Long voucherId, String voucherNo, TenantBusinessArchive archive) {
        var mapper = taskMapper();
        var before = mapper.requireTaskItem(scope, taskId, ordinal);
        var expected = completedTaskItem(before, null, status, message, voucherId, voucherNo);
        if (before.status() != null) {
            if (!before.equals(expected)) throw invalidAutomationReadback();
            return;
        }
        var audit = requireModuleAudit().beginFund(scope, ManualTaskEvent.ITEM_RESULT.action, "资金制证任务", Long.toString(taskId));
        Instant occurredAt = Instant.now();
        mapper.completeItem(scope, before.taskId(), before.ordinal(), status, message, voucherId, voucherNo);
        var written = requireWrittenTaskItem(scope, expected);
        scope.checkCurrentAction();
        audit.appendFundManualTask(new ManualTaskAuditProof(scope, ManualTaskEvent.ITEM_RESULT, written.taskId(), written.ordinal(),
            taskItemAuditSnapshot(before), taskItemAuditSnapshot(written), occurredAt), archive);
    }

    private static FundVoucherTaskItemPersistenceRow completedTaskItem(FundVoucherTaskItemPersistenceRow before,
        FundVoucherRule selectedRule, String status, String message, Long voucherId, String voucherNo) {
        Long ruleId = selectedRule == null ? before.ruleId() : Long.valueOf(selectedRule.ruleId());
        Integer ruleVersion = selectedRule == null ? before.ruleVersion() : Integer.valueOf(selectedRule.version());
        return new FundVoucherTaskItemPersistenceRow(before.taskId(), before.ordinal(), before.transactionNo(),
            status, message, ruleId, ruleVersion, voucherId, voucherNo);
    }

    private FundVoucherTaskItemPersistenceRow requireWrittenTaskItem(FundBusinessScope scope,
        FundVoucherTaskItemPersistenceRow expected) {
        var actual = taskMapper().requireTaskItem(scope, expected.taskId(), expected.ordinal());
        if (!expected.equals(actual)) throw invalidAutomationReadback();
        return actual;
    }

    private FundVoucherAutomationTask summarizeRoutedTask(String tenantCode, long taskId) {
        return withManualTaskArchive(tenantCode, taskId, null, run -> executeInNewWriteTransaction(tenantCode,
            FundBusinessAction.AUTO_VOUCHER_EXECUTE, scope -> {
                run.trackCompletion();
                return summarizeRoutedTask(scope, taskId, run.archive());
            }));
    }

    private FundVoucherAutomationTask summarizeRoutedTask(FundBusinessScope scope, long taskId, TenantBusinessArchive archive) {
        FundVoucherAutomationTask current = taskMapper().findTask(scope, taskId)
            .orElseThrow(FundVoucherAutomationService::invalidAutomationReadback);
        var items = current.items();
        if (items == null || items.isEmpty() || items.stream().anyMatch(item -> item.status() == null)) {
            throw new IllegalStateException("资金自动制证任务仍有未完成明细，汇总保持未终结");
        }
        int successCount = (int) items.stream().filter(item -> "草稿已生成".equals(item.status())).count();
        int failureCount = items.size() - successCount;
        String status = successCount == items.size() ? "成功" : successCount == 0 ? "失败" : "部分失败";
        if (current.finishedAt() != null || current.status() != null) {
            if (current.finishedAt() == null || !status.equals(current.status())
                || current.successCount() != successCount || current.failureCount() != failureCount) {
                throw invalidAutomationReadback();
            }
            return current;
        }
        var audit = requireModuleAudit().beginFund(scope, ManualTaskEvent.COMPLETED.action, "资金制证任务", Long.toString(taskId));
        ZonedDateTime completedAt = ZonedDateTime.now();
        LocalDateTime finishedAt = completedAt.toLocalDateTime();
        FundVoucherAutomationTask completed = taskMapper().finishTask(scope, taskId, status, successCount,
            failureCount, finishedAt.toString());
        var expected = new FundVoucherAutomationTask(current.taskId(), current.tenantCode(), current.year(),
            current.month(), current.triggerSource(), current.operator(), status, successCount, failureCount,
            items, current.startedAt(), finishedAt);
        if (!expected.equals(completed)) throw invalidAutomationReadback();
        audit.appendFundManualTask(new ManualTaskAuditProof(scope, ManualTaskEvent.COMPLETED, completed.taskId(), null,
            taskAuditSnapshot(current), taskAuditSnapshot(completed), completedAt.toInstant()), archive);
        return completed;
    }

    private enum ManualTaskEvent {
        CREATED("开始手工资金制证任务", "fund.manual.task-created.v1"),
        ITEM_RESULT("记录手工资金制证明细结果", "fund.manual.item-result.v1"),
        COMPLETED("执行资金自动制证任务", "fund.manual.task-completed.v1");

        private final String action;
        private final String namespace;

        ManualTaskEvent(String action, String namespace) {
            this.action = action;
            this.namespace = namespace;
        }
    }

    private static AuditEventIdentity manualTaskIdentity(ManualTaskEvent event, long taskId, Integer ordinal) {
        return new AuditEventIdentity(event.namespace, Long.toString(taskId), ordinal == null ? null : Integer.toString(ordinal));
    }

    /** 资金制证规则由本企规则表发号，实际新增且读回后才能签发来源。 */
    public static final class RuleVersionAuditProof {
        private final FundBusinessScope sourceScope;
        private final AuditEventIdentity sourceIdentity;
        private final String afterSnapshot;
        private boolean claimed;

        private RuleVersionAuditProof(FundBusinessScope scope, FundVoucherRule written) {
            scope.checkCurrentAction();
            if (written.ruleId() <= 0 || !scope.getTenantCode().equals(written.tenantCode())) {
                throw invalidAutomationReadback();
            }
            this.sourceScope = scope;
            this.sourceIdentity = new AuditEventIdentity("fund.rule-version.v1", Long.toString(written.ruleId()), null);
            this.afterSnapshot = ruleAuditSnapshot(written);
        }

        public FundBusinessScope sourceScope() { return sourceScope; }
        public String afterSnapshot() { return afterSnapshot; }

        public boolean matches(String actionType, String targetType, String targetCode) {
            return SAVE_RULE_ACTION.equals(actionType) && RULE_TARGET_TYPE.equals(targetType)
                && sourceIdentity.eventKey().equals(targetCode);
        }

        public AuditEventIdentity claimAuditSource() {
            if (claimed) throw invalidAutomationReadback();
            claimed = true;
            return sourceIdentity;
        }
    }

    /** 手工资金制证已核实持久化结果的一次性审计来源。 */
    public static final class ManualTaskAuditProof {
        private final FundBusinessScope sourceScope;
        private final String action;
        private final AuditEventIdentity sourceIdentity;
        private final String beforeSnapshot;
        private final String afterSnapshot;
        private final String occurredAtIso;
        private boolean claimed;

        private ManualTaskAuditProof(FundBusinessScope scope, ManualTaskEvent event, long taskId, Integer ordinal,
            String beforeSnapshot, String afterSnapshot, Instant occurredAt) {
            if (scope == null || taskId <= 0 || (event == ManualTaskEvent.ITEM_RESULT) != (ordinal != null)
                || ordinal != null && ordinal <= 0) throw invalidAutomationReadback();
            this.sourceScope = scope;
            this.action = event.action;
            this.sourceIdentity = manualTaskIdentity(event, taskId, ordinal);
            this.beforeSnapshot = beforeSnapshot;
            this.afterSnapshot = afterSnapshot;
            this.occurredAtIso = occurredAt.truncatedTo(ChronoUnit.SECONDS).toString();
        }

        public FundBusinessScope sourceScope() { return sourceScope; }
        public String beforeSnapshot() { return beforeSnapshot; }
        public String afterSnapshot() { return afterSnapshot; }
        public String occurredAtIso() { return occurredAtIso; }
        public boolean isNewTask() { return ManualTaskEvent.CREATED.namespace.equals(sourceIdentity.sourceNamespace()); }

        public boolean matches(String actionType, String targetType, String targetCode) {
            return "资金制证任务".equals(targetType) && action.equals(actionType) && sourceIdentity.eventKey().equals(targetCode);
        }

        public AuditEventIdentity claimAuditSource() {
            if (claimed) throw invalidAutomationReadback();
            sourceScope.checkCurrentAction();
            claimed = true;
            return sourceIdentity;
        }
    }

    private TenantAssetFundBusinessAudit requireModuleAudit() {
        if (moduleAudit == null) throw new TenantLifecycleFenceException("资金制证审计依赖不可用");
        return moduleAudit;
    }

    private static TenantLifecycleFenceException invalidAutomationReadback() {
        return new TenantLifecycleFenceException("资金自动制证写入与实际读回不一致");
    }

    private static ObjectNode ignoreAuditFacts(FundTransaction transaction) {
        return AUDIT_JSON.createObjectNode().put("transactionId", Long.toString(transaction.transactionId()))
            .put("transactionNo", transaction.transactionNo()).put("year", transaction.year())
            .put("month", transaction.month()).put("status", transaction.status());
    }

    private static String ruleAuditSnapshot(FundVoucherRule rule) {
        return AUDIT_JSON.createObjectNode().put("ruleId", Long.toString(rule.ruleId())).put("ruleName", rule.ruleName())
            .put("version", rule.version()).put("accountCode", rule.accountCode()).put("direction", rule.direction())
            .put("settlementMethodCode", rule.settlementMethodCode()).put("minAmount", rule.minAmount())
            .put("maxAmount", rule.maxAmount()).put("effectiveStart", rule.effectiveStart()).put("effectiveEnd", rule.effectiveEnd())
            .put("priority", rule.priority()).put("counterpartSubjectCode", rule.counterpartSubjectCode())
            .put("enabled", rule.enabled()).put("automatic", rule.automatic()).toString();
    }

    private static String taskAuditSnapshot(FundVoucherAutomationTask task) {
        return AUDIT_JSON.createObjectNode().put("taskId", Long.toString(task.taskId())).put("year", task.year())
            .put("month", task.month()).put("triggerSource", task.triggerSource()).put("status", task.status())
            .put("successCount", task.successCount()).put("failureCount", task.failureCount())
            .put("itemCount", task.items() == null ? 0 : task.items().size())
            .put("startedAt", Objects.toString(task.startedAt(), null))
            .put("finishedAt", Objects.toString(task.finishedAt(), null)).toString();
    }

    private static String taskItemAuditSnapshot(FundVoucherTaskItemPersistenceRow item) {
        return AUDIT_JSON.createObjectNode()
            .put("taskId", item.taskId().toString())
            .put("itemOrdinal", item.ordinal())
            .put("transactionNo", item.transactionNo())
            .put("status", item.status())
            .put("ruleId", Objects.toString(item.ruleId(), null))
            .put("ruleVersion", item.ruleVersion())
            .put("voucherId", Objects.toString(item.voucherId(), null))
            .put("voucherNo", item.voucherNo())
            .toString();
    }

    private boolean isRecognizedBusinessRejection(BusinessException exception) {
        return exception.status() == HttpStatus.BAD_REQUEST || exception.status() == HttpStatus.NOT_FOUND
            || exception.status() == HttpStatus.CONFLICT;
    }

    private List<FundVoucherRule> matchedRules(FundTransaction tx) {
        return matchedRules(null, tx);
    }

    private List<FundVoucherRule> matchedRules(FundBusinessScope scope, FundTransaction tx) {
        YearMonth period = YearMonth.of(tx.year(), tx.month());
        String direction = "收款".equals(tx.businessType()) ? "收入" : "付款".equals(tx.businessType()) ? "支出" : "内部转账";
        List<FundVoucherRule> availableRules = scope == null ? rules.findRules(tx.tenantCode()) : ruleMapper().findRules(scope);
        return availableRules.stream().filter(FundVoucherRule::enabled)
            .filter(rule -> rule.direction().equals(direction))
            .filter(rule -> value(rule.accountCode()).isBlank() || rule.accountCode().equals(tx.accountCode()))
            .filter(rule -> value(rule.settlementMethodCode()).isBlank() || rule.settlementMethodCode().equals(tx.settlementMethodCode()))
            .filter(rule -> value(rule.counterpartyKeyword()).isBlank() || value(tx.counterparty()).contains(rule.counterpartyKeyword()))
            .filter(rule -> value(rule.summaryKeyword()).isBlank() || value(tx.summary()).contains(rule.summaryKeyword()))
            .filter(rule -> tx.amount().compareTo(zero(rule.minAmount())) >= 0)
            .filter(rule -> rule.maxAmount() == null || tx.amount().compareTo(rule.maxAmount()) <= 0)
            .filter(rule -> !period.isBefore(YearMonth.parse(rule.effectiveStart())) && !period.isAfter(YearMonth.parse(rule.effectiveEnd())))
            .sorted(Comparator.comparingInt(FundVoucherRule::priority)).toList();
    }

    private FundVoucherRecommendation recommend(FundTransaction tx) {
        return recommend(null, tx);
    }

    private FundVoucherRecommendation recommend(FundBusinessScope scope, FundTransaction tx) {
        if ("已忽略".equals(tx.status())) {
            return recommendation(scope, tx, "已处理", "无需处理", "无（已忽略）", "用户已确认忽略", "", 0, null);
        }
        if (!value(tx.voucherNo()).isBlank()) {
            String source = "已关联已有凭证".equals(tx.status()) ? "已有凭证" : "资金流水";
            return recommendation(scope, tx, "已处理", "查看凭证", source, "唯一凭证关联：" + tx.voucherNo(), "", 0, null);
        }
        List<FundVoucherCandidate> candidates = postingService.candidates(tx.transactionNo(), tx.tenantCode());
        if (!candidates.isEmpty()) {
            String basis = candidates.stream().map(candidate -> candidate.voucherNo() + "（" +
                    String.join("、", candidate.matchReasons()) + "）")
                .collect(java.util.stream.Collectors.joining("；"));
            return recommendation(scope, tx, "待确认关联", "确认关联已有凭证", "待确认", basis, "", candidates.size(), null);
        }
        List<FundVoucherRule> matched = matchedRules(scope, tx);
        if (matched.isEmpty()) {
            return recommendation(scope, tx, "资料不全/异常", "补充制证资料", "待确定", "未发现已有凭证候选",
                "未命中完整有效的资金制证规则", 0, null);
        }
        int priority = matched.get(0).priority();
        List<FundVoucherRule> top = matched.stream().filter(rule -> rule.priority() == priority).toList();
        if (top.size() != 1) {
            return recommendation(scope, tx, "资料不全/异常", "处理规则冲突", "待确定", "相同优先级命中 " + top.size() + " 条规则",
                "规则冲突，禁止自动制证", 0, null);
        }
        FundVoucherRule rule = top.get(0);
        String basis = "唯一命中规则：" + rule.ruleName() + " v" + rule.version();
        return recommendation(scope, tx, rule.automatic() ? "可自动处理" : "待生成草稿",
            rule.automatic() ? "按唯一规则自动生成草稿" : "生成草稿", "资金流水", basis, "", 0, rule);
    }

    private FundVoucherRecommendation recommendation(FundBusinessScope scope, FundTransaction tx, String group, String action, String source,
        String basis, String blocker, int candidateCount, FundVoucherRule rule) {
        String voucherStatus = value(tx.voucherNo()).isBlank() ? ("已忽略".equals(tx.status()) ? "已忽略" : "未制证") : tx.status();
        return new FundVoucherRecommendation(tx.transactionNo(), group, action, source, basis, blocker, voucherStatus,
            reconciliationStatus(scope, tx), evidenceSummary(scope, tx), candidateCount,
            rule == null ? null : rule.ruleId(), rule == null ? null : rule.version());
    }

    private String reconciliationStatus(FundBusinessScope scope, FundTransaction tx) {
        if (scope == null && reconciliationRepository == null) return "待对账";
        List<BankReconciliation> source = scope == null ? reconciliationRepository.findByTenant(tx.tenantCode())
            : reconciliationMapper().findAll(scope, false);
        List<BankReconciliation> periodRows = source.stream()
            .filter(row -> row.year() == tx.year() && row.month() == tx.month())
            .filter(row -> value(tx.accountCode()).isBlank() || row.accountCode().equals(tx.accountCode()))
            .toList();
        boolean matched = periodRows.stream().filter(row -> row.statementLines() != null)
            .flatMap(row -> row.statementLines().stream())
            .anyMatch(line -> tx.transactionNo().equals(value(line.matchedTransactionNo())));
        if (matched) return "已匹配";
        if (periodRows.stream().anyMatch(BankReconciliation::completed)) return "对账已完成·未匹配";
        if (!periodRows.isEmpty()) return "未匹配";
        return "待对账";
    }

    private String evidenceSummary(FundBusinessScope scope, FundTransaction tx) {
        List<String> evidence = new ArrayList<>();
        if (!value(tx.settlementNo()).isBlank()) evidence.add("结算号：" + tx.settlementNo());
        if (scope != null || reconciliationRepository != null) {
            List<BankReconciliation> source = scope == null ? reconciliationRepository.findByTenant(tx.tenantCode())
                : reconciliationMapper().findAll(scope, false);
            source.stream()
                .filter(row -> row.year() == tx.year() && row.month() == tx.month())
                .filter(row -> value(tx.accountCode()).isBlank() || row.accountCode().equals(tx.accountCode()))
                .filter(row -> row.statementLines() != null)
                .flatMap(row -> row.statementLines().stream())
                .filter(line -> tx.transactionNo().equals(value(line.matchedTransactionNo())))
                .forEach(line -> {
                    if (!value(line.bankSerialNo()).isBlank()) evidence.add("银行流水号：" + line.bankSerialNo());
                    if (!value(line.summary()).isBlank()) evidence.add("银行摘要：" + line.summary());
                });
        }
        if (evidence.isEmpty()) return "暂无独立对账证据";
        return evidence.stream().distinct().collect(java.util.stream.Collectors.joining("；"));
    }

    private FundTransaction withStatus(FundTransaction source, String status) {
        return new FundTransaction(source.transactionId(), source.tenantCode(), source.transactionNo(), source.year(), source.month(),
            source.transactionDate(), source.businessType(), source.accountCode(), source.accountName(), source.fromAccountCode(),
            source.fromAccountName(), source.toAccountCode(), source.toAccountName(), source.settlementMethodCode(),
            source.settlementMethodName(), source.amount(), source.settlementNo(), source.summary(), source.counterparty(),
            source.supplierValueCode(), source.remark(), source.voucherNo(), status, source.createdAt(), LocalDateTime.now());
    }
    private BigDecimal zero(BigDecimal value) { return value == null ? BigDecimal.ZERO : value; }
    private String value(String value) { return value == null ? "" : value.trim(); }
    private BusinessException bad(int code, String message) { return new BusinessException(code, message, HttpStatus.BAD_REQUEST); }

    private void guard(String tenantCode) {
        if (lifecycleWriteGuard != null) {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
    }

    private FundBusinessScope readScope(String tenantCode, FundBusinessAction action) {
        if (tableRoutes == null) return null;
        FundBusinessScope scope = tableRoutes.currentFundBusiness(tenantCode, action);
        if (!tenantCode.equals(scope.getTenantCode())) {
            scope.close();
            throw new BusinessException(4404, "不能访问其他企业的资金流水", HttpStatus.FORBIDDEN);
        }
        return scope;
    }

    private FundBusinessScope writableScope(String tenantCode, FundBusinessAction action) {
        if (tableRoutes == null) return null;
        FundBusinessScope scope = tableRoutes.currentFundBusiness(tableRoutes.currentExclusiveWrite(), action);
        if (!tenantCode.equals(scope.getTenantCode())) {
            scope.close();
            throw new BusinessException(4404, "不能访问其他企业的资金流水", HttpStatus.FORBIDDEN);
        }
        return scope;
    }

    private EnterpriseFundVoucherRuleMapper ruleMapper() {
        if (ruleMapper == null) throw new IllegalStateException("企业资金制证规则固定Mapper未装配");
        return ruleMapper;
    }

    private EnterpriseBankReconciliationMapper reconciliationMapper() {
        if (enterpriseReconciliationMapper == null) throw new IllegalStateException("企业银行对账固定Mapper未装配");
        return enterpriseReconciliationMapper;
    }

    private EnterpriseFundVoucherTaskMapper taskMapper() {
        if (taskMapper == null) throw new IllegalStateException("企业资金制证任务固定Mapper未装配");
        return taskMapper;
    }
}
