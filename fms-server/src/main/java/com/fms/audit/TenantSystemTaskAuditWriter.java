package com.fms.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.asset.AssetDepreciationPostingService.PostedBatch;
import com.fms.asset.AssetDepreciationTask;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.fund.FundVoucherAutomationService.ScheduledFundItemAuditIntent;
import com.fms.fund.FundVoucherAutomationService.ScheduledFundTaskAuditIntent;
import com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive;
import com.fms.fund.FundVoucherAutomationTask;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.ScheduledTaskKind;
import com.fms.tenant.TenantTableRouteService.ScheduledTaskScope;
import java.math.BigInteger;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.function.Supplier;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 系统任务主体来自真实调度能力，任务结果与该阶段业务写入一起提交。 */
@Service
public final class TenantSystemTaskAuditWriter {
    public enum AssetTaskEvent {
        EXECUTE("执行折旧任务"), FAILURE("折旧任务失败"), RECOVERY("恢复折旧任务关联");
        private final String action;
        AssetTaskEvent(String action) { this.action = action; }
    }

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private final TenantSystemTaskAuditMapper mapper;
    private final TenantTableRouteService routes;
    private final SqlSessionTemplate sessions;

    public TenantSystemTaskAuditWriter(TenantSystemTaskAuditMapper mapper) {
        this(mapper, null, null);
    }

    public TenantSystemTaskAuditWriter(TenantSystemTaskAuditMapper mapper, TenantTableRouteService routes) {
        this(mapper, routes, null);
    }

    @Autowired
    public TenantSystemTaskAuditWriter(TenantSystemTaskAuditMapper mapper, TenantTableRouteService routes,
        SqlSessionTemplate sessions) {
        this.mapper = Objects.requireNonNull(mapper);
        this.routes = routes;
        this.sessions = sessions;
    }

    /** 原13到期批次内向每条真实关系source追加一条固定SYSTEM_TASK事件。 */
    public long appendCrossAuthorizationExpiration(
        com.fms.crossauth.CrossTenantAuthorizationService.AuditIntent intent) {
        if (intent == null) throw new IllegalArgumentException("模块13到期审计能力未配置");
        return appendCrossAuthorizationExpirations(List.of(intent)).getFirst();
    }

    public List<Long> appendCrossAuthorizationExpirations(
        List<com.fms.crossauth.CrossTenantAuthorizationService.AuditIntent> intents) {
        return appendCrossAuthorizationExpirations(intents, references -> { });
    }

    public List<Long> appendCrossAuthorizationExpirations(
        List<com.fms.crossauth.CrossTenantAuthorizationService.AuditIntent> intents,
        java.util.function.Consumer<List<String>> closeSource) {
        return appendCrossAuthorizationExpirations(intents, List.of(), closeSource);
    }

    public List<Long> appendCrossAuthorizationExpirations(
        List<com.fms.crossauth.CrossTenantAuthorizationService.AuditIntent> intents,
        List<TenantBusinessArchive> archives,
        java.util.function.Consumer<List<String>> closeSource) {
        if (intents == null || routes == null) throw new IllegalArgumentException("模块13到期审计能力未配置");
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalStateException("模块13到期审计需要原批次可写事务");
        }
        var inputs = List.copyOf(intents);
        var preparedArchives = List.copyOf(archives);
        if (!preparedArchives.isEmpty() && preparedArchives.size() != inputs.size()) {
            throw new IllegalArgumentException("模块13到期审计归档范围不完整");
        }
        if (inputs.isEmpty()) return List.of();
        List<TenantTableRouteService.CrossAuthorizationExpirationAuditAppendScope> acquired = new ArrayList<>();
        var appended = new java.util.concurrent.atomic.AtomicBoolean();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void beforeCommit(boolean readOnly) {
                if (readOnly || !appended.get()) throw new IllegalStateException("模块13到期审计未完成，禁止提交");
            }
            @Override public void afterCompletion(int status) {
                acquired.forEach(TenantTableRouteService.CrossAuthorizationExpirationAuditAppendScope::close);
            }
        });
        try {
            List<PreparedExpirationAudit> prepared = new ArrayList<>();
            var domains = new TreeMap<Long, String>();
            for (var intent : inputs) {
                var scope = Objects.requireNonNull(routes.currentCrossAuthorizationExpirationAuditAppend(intent));
                acquired.add(scope);
                scope.requireAuditSession(sessions);
                Long tenantId = scope.getTenantId();
                if (tenantId == null || tenantId <= 0) throw new IllegalStateException("模块13到期审计域身份无效");
                String previous = domains.putIfAbsent(tenantId, scope.getTenantCode());
                if (previous != null && !previous.equals(scope.getTenantCode())) {
                    throw new IllegalStateException("模块13到期审计域身份与编码不一致");
                }
                var currentMapper = sessions.getMapper(TenantSystemTaskAuditMapper.class);
                BigInteger allocated = withSql(scope, () -> currentMapper.allocateCrossAuthorizationId(scope));
                if (allocated == null || allocated.signum() <= 0 || allocated.bitLength() > 63) {
                    throw new IllegalStateException("模块13到期审计事件编号无效");
                }
                String occurredAt = scope.getOccurredAtIso();
                if (occurredAt == null) occurredAt = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
                var row = new TenantAuditEventRow(allocated.longValueExact(), scope.getTenantCode(), scope.getTenantName(),
                    "SYSTEM_TASK", null, "system", null, null, "13", scope.getActionType(), "跨企业授权",
                    scope.getTargetCode(), scope.getChangeSummary(), scope.getBeforeSnapshot(), scope.getAfterSnapshot(),
                    0, null, occurredAt);
                var archive = preparedArchives.isEmpty() ? null : preparedArchives.get(prepared.size());
                Long originalEventId = archive == null ? findExpirationEvent(currentMapper, scope, row)
                    : archive.previewReference(scope, row,
                        cursor -> withSql(scope, () -> currentMapper.findExpirationSourceCandidates(scope, cursor)));
                prepared.add(new PreparedExpirationAudit(scope, row, originalEventId, archive));
            }
            // 关系历史及通知先按候选编号收尾，取齐审计锚后再核对编号。
            closeSource.accept(prepared.stream().map(event -> {
                var row = event.row();
                long eventId = event.eventId();
                String reference = AuditEventReference.tenant(row.tenantCode(), eventId);
                var location = AuditEventReference.parse(reference);
                if (location.source() != AuditEventReference.Source.TENANT || !row.tenantCode().equals(location.owner())
                    || eventId != location.eventId() || reference.length() > 128) {
                    throw new IllegalStateException("模块13到期审计引用不可核");
                }
                return reference;
            }).toList());
            var lockOrder = new ArrayList<>(prepared);
            lockOrder.sort(java.util.Comparator.comparing(event -> event.scope().getTenantId()));
            for (var event : lockOrder) {
                var scope = event.scope();
                scope.requireAuditSession(sessions);
                var currentMapper = sessions.getMapper(TenantSystemTaskAuditMapper.class);
                scope.confirmIdentityLock(withSql(scope, () -> currentMapper.lockCrossAuthorizationIdentity(scope)));
            }
            List<Long> ids = new ArrayList<>();
            for (var event : prepared) {
                var scope = event.scope();
                scope.requireAuditSession(sessions);
                var currentMapper = sessions.getMapper(TenantSystemTaskAuditMapper.class);
                Long originalEventId = event.archive() == null ? findExpirationEvent(currentMapper, scope, event.row())
                    : event.archive().reusable(scope, event.row(),
                        cursor -> withSql(scope, () -> currentMapper.findExpirationSourceCandidates(scope, cursor)));
                if (!Objects.equals(event.originalEventId(), originalEventId)) {
                    throw new IllegalStateException("模块13到期审计引用已变化，原事务不得提交");
                }
                if (originalEventId == null && withSql(scope, () -> currentMapper.appendCrossAuthorization(scope, event.row())) != 1) {
                    throw new IllegalStateException("模块13到期审计追加行数不符");
                }
                ids.add(event.eventId());
            }
            appended.set(true);
            return List.copyOf(ids);
        } catch (RuntimeException | Error failure) {
            acquired.forEach(TenantTableRouteService.CrossAuthorizationExpirationAuditAppendScope::close);
            throw failure;
        }
    }

    private static Long findExpirationEvent(TenantSystemTaskAuditMapper mapper,
        TenantTableRouteService.CrossAuthorizationExpirationAuditAppendScope scope, TenantAuditEventRow row) {
        var source = scope.sourceForComparison();
        if (source == null) return null;
        return TenantAuditSourceComparison.findReusableEvent(row, source,
            cursor -> withSql(scope, () -> mapper.findArchivedExpirationSources(scope, cursor)),
            cursor -> withSql(scope, () -> mapper.findExpirationSourceCandidates(scope, cursor)));
    }

    private record PreparedExpirationAudit(TenantTableRouteService.CrossAuthorizationExpirationAuditAppendScope scope,
        TenantAuditEventRow row, Long originalEventId, TenantBusinessArchive archive) {
        long eventId() { return originalEventId == null ? row.eventId() : originalEventId; }
    }

    public Context beginAsset(ScheduledTaskScope scope, AssetDepreciationTask before) {
        return beginAsset(scope, before, AssetTaskEvent.EXECUTE);
    }

    public Context beginAsset(ScheduledTaskScope scope, AssetDepreciationTask before, AssetTaskEvent event) {
        var prepared = registerRequiredAudit();
        requireKind(scope, ScheduledTaskKind.ASSET_DEPRECIATION);
        Objects.requireNonNull(event, "折旧任务事件不能为空");
        if (before != null) validateTask(scope, before.taskId(), before.tenantCode(), before.year(), before.month());
        return begin(scope, before == null ? "{\"task\":null}" : encode(before),
            before == null ? null : before.taskId(), event, prepared);
    }

    public Context beginFund(ScheduledTaskScope scope, FundVoucherAutomationTask before) {
        var prepared = registerRequiredAudit();
        requireKind(scope, ScheduledTaskKind.FUND_AUTO_VOUCHER);
        if (before != null) validateTask(scope, before.taskId(), before.tenantCode(), before.year(), before.month());
        return begin(scope, before == null ? "{\"task\":null}" : encode(before),
            before == null ? null : before.taskId(), null, prepared);
    }

    public Context beginFundItem(ScheduledTaskScope scope, FundVoucherAutomationTask task) {
        var prepared = registerRequiredAudit();
        requireKind(scope, ScheduledTaskKind.FUND_AUTO_VOUCHER);
        Objects.requireNonNull(task, "资金制证明细所属任务不能为空");
        validateTask(scope, task.taskId(), task.tenantCode(), task.year(), task.month());
        return begin(scope, null, task.taskId(), null, prepared);
    }

    public void appendPeriodBackfill(ScheduledTaskScope scope,
        com.fms.period.AccountingPeriodService.ScheduledCreation creation) {
        requireKind(scope, ScheduledTaskKind.ACCOUNTING_PERIOD_BACKFILL);
        var facts = Objects.requireNonNull(creation, "定时补期审计缺少写入事实").claimAuditFacts(scope);
        String periodId = facts.path("periodId").asText();
        var context = begin(scope, "{}", null, null, registerRequiredAudit());
        // 合法删除后同一自然月可能重建，每次真实创建保留独立的审计事件。
        context.append(periodId, "08", "定时补齐会计期间", "会计期间", "{}", facts.toString(),
            null, Instant.now(), false, null);
    }

    public void requireVoucherSourceSession(SqlSessionTemplate sourceSessions) {
        if (sessions == null || sessions != sourceSessions) {
            throw new IllegalStateException("定时凭证审计与来源必须使用同一主会话");
        }
    }

    /** 原任务链创建的凭证仍单独留痕，不伪装成普通用户。 */
    public void appendVoucherDraft(ScheduledTaskScope scope,
        com.fms.voucher.VoucherService.ScheduledVoucherAuditIntent intent) {
        var prepared = registerRequiredAudit();
        if (scope == null || (scope.getTaskKind() != ScheduledTaskKind.ASSET_DEPRECIATION
            && scope.getTaskKind() != ScheduledTaskKind.FUND_AUTO_VOUCHER) || intent == null) {
            throw new IllegalArgumentException("系统任务凭证审计用途无效");
        }
        scope.checkCurrentAction();
        long voucherId = intent.voucherId(scope);
        String internalNo = intent.internalNo(scope);
        String before = intent.beforeSnapshot(scope);
        String after = intent.afterSnapshot(scope);
        AuditEventIdentity sourceIdentity = intent.sourceIdentity(scope);
        if (voucherId <= 0 || internalNo == null || internalNo.isBlank() || internalNo.length() > 128
            || sourceIdentity == null) {
            throw new IllegalArgumentException("系统任务实际创建的凭证标识无效");
        }
        intent.consume(scope);
        Context context = begin(scope, before, null, null, prepared);
        context.append(voucherId, "07", "新增凭证", "凭证", before, after, sourceIdentity, Instant.now(), true, null);
    }

    private java.util.concurrent.atomic.AtomicReference<Context> registerRequiredAudit() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalStateException("系统任务审计需要原阶段可写事务");
        }
        var prepared = new java.util.concurrent.atomic.AtomicReference<Context>();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void beforeCommit(boolean readOnly) {
                Context context = prepared.get();
                if (readOnly || context == null || !context.appended || context.failed) {
                    throw new IllegalStateException("系统任务本阶段审计未成功追加，禁止提交");
                }
                context.scope.requireAuditSession(sessions);
            }

            @Override public void afterCompletion(int status) {
                Context context = prepared.get();
                if (context != null) context.finished = true;
            }
        });
        return prepared;
    }

    private Context begin(ScheduledTaskScope scope, String before, Long beforeTaskId, AssetTaskEvent assetEvent,
        java.util.concurrent.atomic.AtomicReference<Context> prepared) {
        scope.checkCurrentAction();
        scope.requireAuditSession(sessions);
        var currentMapper = sessions.getMapper(TenantSystemTaskAuditMapper.class);
        BigInteger allocated = withSql(scope, () -> currentMapper.allocateId(scope));
        if (allocated == null || allocated.signum() <= 0 || allocated.bitLength() > 63) {
            throw new IllegalStateException("系统任务审计事件编号无效");
        }
        Context context = new Context(scope, allocated.longValueExact(), before, beforeTaskId, assetEvent);
        prepared.set(context);
        return context;
    }

    private static void requireKind(ScheduledTaskScope scope, ScheduledTaskKind kind) {
        if (scope == null || scope.getTaskKind() != kind) {
            throw new IllegalArgumentException("系统任务审计用途不匹配");
        }
        scope.checkCurrentAction();
    }

    private static void validateTask(ScheduledTaskScope scope, long id, String tenant, int year, int month) {
        if (id <= 0 || !scope.getTenantCode().equals(tenant)
            || scope.getPeriod().getYear() != year || scope.getPeriod().getMonthValue() != month) {
            throw new IllegalArgumentException("系统任务结果不属于当前企业和期间");
        }
    }

    private static String encode(AssetDepreciationTask task) {
        try { return JSON.writeValueAsString(task); }
        catch (JsonProcessingException invalid) { throw new IllegalArgumentException("折旧任务审计事实无法编码"); }
    }

    private static String encode(FundVoucherAutomationTask task) {
        try { return JSON.writeValueAsString(task); }
        catch (JsonProcessingException invalid) { throw new IllegalArgumentException("资金任务审计事实无法编码"); }
    }

    private static <T> T withSql(ScheduledTaskScope scope, Supplier<T> operation) {
        scope.beforeSql();
        Throwable failure = null;
        try { return operation.get(); }
        catch (RuntimeException | Error thrown) { failure = thrown; throw thrown; }
        finally {
            try { scope.afterSql(); }
            catch (RuntimeException | Error cleanupFailure) {
                if (failure == null) throw cleanupFailure;
                if (failure != cleanupFailure) failure.addSuppressed(cleanupFailure);
            }
        }
    }

    private static <T> T withSql(TenantTableRouteService.CrossAuthorizationExpirationAuditAppendScope scope,
        Supplier<T> operation) {
        scope.beforeSql();
        Throwable failure = null;
        try { return operation.get(); }
        catch (RuntimeException | Error thrown) { failure = thrown; throw thrown; }
        finally {
            try { scope.afterSql(); }
            catch (RuntimeException | Error cleanupFailure) {
                if (failure == null) throw cleanupFailure;
                if (failure != cleanupFailure) failure.addSuppressed(cleanupFailure);
            }
        }
    }

    public final class Context {
        private final ScheduledTaskScope scope;
        private final long eventId;
        private final String before;
        private final Long beforeTaskId;
        private final AssetTaskEvent assetEvent;
        private final Thread owner = Thread.currentThread();
        private boolean attempted;
        private boolean appended;
        private boolean failed;
        private boolean finished;

        private Context(ScheduledTaskScope scope, long eventId, String before, Long beforeTaskId, AssetTaskEvent assetEvent) {
            this.scope = scope;
            this.eventId = eventId;
            this.before = before;
            this.beforeTaskId = beforeTaskId;
            this.assetEvent = assetEvent;
        }

        public long appendResult(AssetDepreciationTask after) {
            requireKind(scope, ScheduledTaskKind.ASSET_DEPRECIATION);
            Objects.requireNonNull(after, "折旧任务结果不能为空");
            validateTask(scope, after.taskId(), after.tenantCode(), after.year(), after.month());
            if (assetEvent == AssetTaskEvent.FAILURE && !"校验失败".equals(after.status())) {
                throw new IllegalArgumentException("折旧失败审计须保存真实失败结果");
            }
            append(after.taskId(), "11", assetEvent.action, "折旧任务", before, encode(after), null);
            return eventId;
        }

        public void appendAssetCompletion(AssetDepreciationTask after, PostedBatch posted, ZonedDateTime finished) {
            requireKind(scope, ScheduledTaskKind.ASSET_DEPRECIATION);
            if (assetEvent != AssetTaskEvent.EXECUTE || beforeTaskId == null || after == null || posted == null
                || finished == null || !finished.toLocalDateTime().equals(after.finishedAt())) {
                throw new IllegalStateException("自动折旧任务完成审计缺少真实结果或完成时间");
            }
            validateTask(scope, after.taskId(), after.tenantCode(), after.year(), after.month());
            append(after.taskId(), "11", assetEvent.action, "折旧任务", before, encode(after),
                posted.claimTaskResult(scope, after), finished.toInstant(), true, null);
        }

        long appendResult(FundVoucherAutomationTask after) {
            requireKind(scope, ScheduledTaskKind.FUND_AUTO_VOUCHER);
            Objects.requireNonNull(after, "资金任务结果不能为空");
            if (before == null) throw new IllegalStateException("资金制证明细必须使用逐笔读回的结果");
            validateTask(scope, after.taskId(), after.tenantCode(), after.year(), after.month());
            append(after.taskId(), "12", "执行资金自动制证任务", "资金制证任务", before, encode(after), null);
            return eventId;
        }

        public void appendFundTask(ScheduledFundTaskAuditIntent intent, TenantBusinessArchive archive) {
            requireKind(scope, ScheduledTaskKind.FUND_AUTO_VOUCHER);
            if (before == null || intent == null) throw new IllegalStateException("资金制证任务审计上下文无效");
            var written = intent.claim(scope, beforeTaskId);
            validateTask(scope, written.taskId(), written.tenantCode(), written.year(), written.month());
            append(written.taskId(), "12", "执行资金自动制证任务", "资金制证任务", before, encode(written),
                intent.sourceIdentity(), Instant.now(), beforeTaskId == null, archive);
        }

        public void appendFundItem(ScheduledFundItemAuditIntent intent, TenantBusinessArchive archive) {
            requireKind(scope, ScheduledTaskKind.FUND_AUTO_VOUCHER);
            if (before != null || intent == null) throw new IllegalStateException("资金制证明细审计上下文无效");
            intent.claim(scope, beforeTaskId);
            append(intent.taskId(), "12", "执行资金自动制证任务", "资金制证任务",
                intent.beforeSnapshot(), intent.afterSnapshot(), intent.sourceIdentity(), Instant.now(), false, archive);
        }

        private void append(long taskId, String module, String action, String target, String beforeSnapshot, String after,
            AuditEventIdentity sourceIdentity) {
            append(taskId, module, action, target, beforeSnapshot, after, sourceIdentity, Instant.now());
        }

        private void append(long taskId, String module, String action, String target, String beforeSnapshot, String after,
            AuditEventIdentity sourceIdentity, Instant occurredAt) {
            append(taskId, module, action, target, beforeSnapshot, after, sourceIdentity, occurredAt, false, null);
        }

        private void append(long taskId, String module, String action, String target, String beforeSnapshot, String after,
            AuditEventIdentity sourceIdentity, Instant occurredAt, boolean requireNewSource, TenantBusinessArchive archive) {
            append(Long.toString(taskId), module, action, target, beforeSnapshot, after, sourceIdentity, occurredAt,
                requireNewSource, archive);
        }

        private void append(String targetCode, String module, String action, String target, String beforeSnapshot, String after,
            AuditEventIdentity sourceIdentity, Instant occurredAt, boolean requireNewSource, TenantBusinessArchive archive) {
            if (Thread.currentThread() != owner || attempted || finished
                || beforeTaskId != null && !beforeTaskId.toString().equals(targetCode)) {
                throw new IllegalStateException("系统任务审计上下文已失效或不属于该任务");
            }
            attempted = true;
            try {
                TenantAuditEventRow row = new TenantAuditEventRow(eventId, scope.getTenantCode(), scope.getTenantName(),
                    "SYSTEM_TASK", null, "system", null, null, module, action, target, targetCode,
                    action, beforeSnapshot, after, 0, null, occurredAt.truncatedTo(ChronoUnit.SECONDS).toString());
                scope.requireAuditSession(sessions);
                scope.deferAudit(new PreparedAudit(scope, row, this, sourceIdentity, requireNewSource, archive));
            } catch (RuntimeException | Error failure) {
                failed = true;
                throw failure;
            }
        }
    }

    /** 由本次真实定时任务事实生成，随原事务在业务收尾后追加。 */
    public final class PreparedAudit {
        private final ScheduledTaskScope scope;
        private final TenantAuditEventRow row;
        private final Context context;
        private final AuditEventIdentity sourceIdentity;
        private final boolean requireNewSource;
        private final TenantBusinessArchive archive;
        private boolean registered;
        private boolean attempted;
        private boolean completed;

        private PreparedAudit(ScheduledTaskScope scope, TenantAuditEventRow row, Context context,
            AuditEventIdentity sourceIdentity, boolean requireNewSource, TenantBusinessArchive archive) {
            this.scope = scope;
            this.row = row;
            this.context = context;
            this.sourceIdentity = sourceIdentity;
            this.requireNewSource = requireNewSource;
            this.archive = archive;
        }

        public void registerFor(ScheduledTaskScope supplied) {
            if (supplied != scope || registered || context.failed || context.finished) {
                throw new IllegalStateException("系统任务审计登记无效");
            }
            registered = true;
        }

        public void requireRow(ScheduledTaskScope supplied, TenantAuditEventRow suppliedRow) {
            if (supplied != scope || suppliedRow != row || !registered || !attempted || completed
                || context.failed || context.finished || Thread.currentThread() != context.owner) {
                throw new IllegalStateException("系统任务审计事实绑定无效");
            }
        }

        public AuditEventIdentity sourceIdentity(ScheduledTaskScope supplied) {
            requireRow(supplied, row);
            return sourceIdentity;
        }

        public void appendFor(ScheduledTaskScope supplied) {
            if (supplied != scope || !registered || attempted || completed || context.failed || context.finished
                || Thread.currentThread() != context.owner) throw new IllegalStateException("系统任务审计收尾无效");
            attempted = true;
            try {
                scope.requireAuditSession(sessions);
                var currentMapper = sessions.getMapper(TenantSystemTaskAuditMapper.class);
                if (!scope.auditIdentityLocked()) {
                    if (!List.of(1).equals(withSql(scope, () -> currentMapper.lockIdentity(scope)))) {
                        throw new IllegalStateException("系统任务审计身份锁锚缺失或事实不一致");
                    }
                    scope.confirmAuditIdentityLock();
                }
                scope.beginPreparedAudit(this);
                var source = scope.sourceForComparison();
                Long previousEventId = null;
                if (archive != null) {
                    previousEventId = archive.reusable(scope, row,
                        cursor -> withSql(scope, () -> currentMapper.findSourceCandidates(scope, cursor)));
                } else if (source != null) {
                    previousEventId = TenantAuditSourceComparison.findReusableEvent(row, source,
                        cursor -> withSql(scope, () -> currentMapper.findArchivedSources(scope, cursor)),
                        cursor -> withSql(scope, () -> currentMapper.findSourceCandidates(scope, cursor)));
                }
                if (requireNewSource && previousEventId != null) {
                    throw new IllegalStateException("系统任务新建业务对象已存在同源审计");
                }
                if (previousEventId == null && withSql(scope, () -> currentMapper.append(scope, row)) != 1) {
                    throw new IllegalStateException("系统任务审计追加行数不符");
                }
                scope.finishPreparedAudit(this);
                scope.requireAuditSession(sessions);
                completed = true;
                context.appended = true;
            } catch (RuntimeException | Error failure) {
                context.failed = true;
                throw failure;
            }
        }
    }
}
