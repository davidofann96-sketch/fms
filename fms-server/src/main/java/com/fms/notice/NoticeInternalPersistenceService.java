package com.fms.notice;

import com.fms.asset.AssetDepreciationTaskService;
import com.fms.asset.FixedAssetMapper;
import com.fms.auth.TenantUserFactsRow;
import com.fms.auth.PrimaryTransactionContexts;
import com.fms.period.AccountingPeriodMapper;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.NoticeInternalWriteScope;
import com.fms.tenant.TenantTableRouteService.NoticePublishIntent;
import com.fms.tenant.TenantTableRouteService.NoticePublishSource;
import com.fms.tenant.TenantTableRouteService.NoticeTenantTarget;
import com.fms.wecom.WecomNoticeBindingService;
import com.fms.voucher.VoucherService;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 独立通知表组的内部发布和90日保留能力；不授予本人或平台身份通用写权限。 */
@Service
public class NoticeInternalPersistenceService {
    private final TenantTableRouteService routes;
    private final NoticeInternalMapper notices;
    private final NoticeRecipientMapper recipients;
    private final AccountingPeriodMapper accountingPeriods;
    private final NoticeReliableMapper reliableNotices;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final PrimaryTransactionContexts transactionContexts;
    private final TransactionTemplate noticeTransaction;
    private final WecomNoticeBindingService wecomBindings;
    private final ObjectProvider<AssetDepreciationTaskService> depreciationTasks;
    private final ObjectProvider<VoucherService> voucherServices;
    private final FixedAssetMapper fixedAssets;

    public NoticeInternalPersistenceService(TenantTableRouteService routes, NoticeInternalMapper notices,
        NoticeRecipientMapper recipients) {
        this(routes, notices, recipients, null);
    }

    public NoticeInternalPersistenceService(TenantTableRouteService routes, NoticeInternalMapper notices,
        NoticeRecipientMapper recipients, AccountingPeriodMapper accountingPeriods) {
        this(routes, notices, recipients, accountingPeriods, null);
    }

    public NoticeInternalPersistenceService(TenantTableRouteService routes, NoticeInternalMapper notices,
        NoticeRecipientMapper recipients, AccountingPeriodMapper accountingPeriods, NoticeReliableMapper reliableNotices) {
        this(routes, notices, recipients, accountingPeriods, reliableNotices, null);
    }

    public NoticeInternalPersistenceService(TenantTableRouteService routes, NoticeInternalMapper notices,
        NoticeRecipientMapper recipients, AccountingPeriodMapper accountingPeriods, NoticeReliableMapper reliableNotices,
        TenantLifecycleWriteGuard lifecycleWriteGuard) {
        this(routes, notices, recipients, accountingPeriods, reliableNotices, lifecycleWriteGuard, null, null);
    }

    public NoticeInternalPersistenceService(TenantTableRouteService routes, NoticeInternalMapper notices,
        NoticeRecipientMapper recipients, AccountingPeriodMapper accountingPeriods, NoticeReliableMapper reliableNotices,
        TenantLifecycleWriteGuard lifecycleWriteGuard, PrimaryTransactionContexts transactionContexts,
        PlatformTransactionManager transactionManager) {
        this(routes, notices, recipients, accountingPeriods, reliableNotices, lifecycleWriteGuard,
            transactionContexts, transactionManager, null);
    }

    public NoticeInternalPersistenceService(TenantTableRouteService routes, NoticeInternalMapper notices,
        NoticeRecipientMapper recipients, AccountingPeriodMapper accountingPeriods, NoticeReliableMapper reliableNotices,
        TenantLifecycleWriteGuard lifecycleWriteGuard, PrimaryTransactionContexts transactionContexts,
        PlatformTransactionManager transactionManager, WecomNoticeBindingService wecomBindings) {
        this(routes, notices, recipients, accountingPeriods, reliableNotices, lifecycleWriteGuard, transactionContexts,
            transactionManager, wecomBindings, null, null, null);
    }

    @Autowired
    public NoticeInternalPersistenceService(TenantTableRouteService routes, NoticeInternalMapper notices,
        NoticeRecipientMapper recipients, AccountingPeriodMapper accountingPeriods, NoticeReliableMapper reliableNotices,
        TenantLifecycleWriteGuard lifecycleWriteGuard, PrimaryTransactionContexts transactionContexts,
        PlatformTransactionManager transactionManager, WecomNoticeBindingService wecomBindings,
        ObjectProvider<AssetDepreciationTaskService> depreciationTasks, ObjectProvider<VoucherService> voucherServices,
        FixedAssetMapper fixedAssets) {
        this.routes = routes;
        this.notices = notices;
        this.recipients = recipients;
        this.accountingPeriods = accountingPeriods;
        this.reliableNotices = reliableNotices;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.transactionContexts = transactionContexts;
        this.wecomBindings = wecomBindings;
        this.depreciationTasks = depreciationTasks;
        this.voucherServices = voucherServices;
        this.fixedAssets = fixedAssets;
        this.noticeTransaction = transactionManager == null ? null : new TransactionTemplate(transactionManager);
        if (noticeTransaction != null) noticeTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public boolean isClosingReminderPeriodClosed(ClosingReminderScheduler.TaskInvocation invocation) {
        if (invocation == null) throw new TenantLifecycleFenceException("结账提醒任务来源缺失");
        invocation.requireCurrentInvocation();
        if (accountingPeriods == null) throw new TenantLifecycleFenceException("固定期间表映射未装配");
        try (NoticeInternalWriteScope scope = routes.currentClosingReminderPeriodRead(invocation)) {
            return accountingPeriods.findClosingReminderPeriod(scope, invocation.year(), invocation.month());
        }
    }

    int publishMonthlyReminder(NoticePublishIntent intent, String eventKey, NoticeClosure reminder) {
        if (intent == null || !reminder.monthlyReminder() || intent.getPublishSource() != reminder.source
            || lifecycleWriteGuard == null || transactionContexts == null
            || noticeTransaction == null) throw inconsistent();
        intent.requireEventKey(eventKey);
        return transactionContexts.execute(noticeTransaction, status -> {
            lifecycleWriteGuard.lockForExclusiveEnabledTenant(intent.getTenantCode());
            try (var scope = routes.currentNoticeInternalWrite(intent, eventKey)) {
                java.time.YearMonth period;
                if (reminder == NoticeClosure.CLOSING_REMINDER) {
                    if (accountingPeriods == null) throw inconsistent();
                    period = scope.getClosingReminderPeriod();
                    if (!closingReminderIsDue(period) || !closingReminderIsOpen(accountingPeriods.lockClosingReminderStatuses(scope))) return 0;
                } else {
                    var today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
                    period = scope.getDepreciationReminderPeriod();
                    if (today.getDayOfMonth() != 1 || !java.time.YearMonth.from(today).equals(period)
                        || !currentDepreciationTasks().isPendingForReminder(scope, null)) return 0;
                }
                // 事件只生成一次，来源对象用会计期间年月固定表示。
                long periodRef = period.getYear() * 100L + period.getMonthValue();
                var event = new ClosureEvent(scope, reminder, periodRef, 1, null);
                if (!eventKey.equals(event.getEventKey())) throw inconsistent();
                return persistClosure(event);
            }
        });
    }

    boolean depreciationReminderStillApplicable(NoticeInternalWriteScope scope, NoticeDeliveryService.Claim claim) {
        NoticeDeliveryService.Claim.requireDepreciationReminderSource(claim, scope);
        var period = java.time.YearMonth.now(java.time.ZoneId.of("Asia/Shanghai"));
        return period.equals(claim.depreciationReminderPeriod()) && currentDepreciationTasks().isPendingForReminder(scope, claim);
    }

    private AssetDepreciationTaskService currentDepreciationTasks() {
        var service = depreciationTasks == null ? null : depreciationTasks.getIfAvailable();
        if (service == null) throw inconsistent();
        return service;
    }

    static boolean closingReminderIsDue(java.time.YearMonth period) {
        var date = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        return java.time.YearMonth.from(date).equals(period) && ClosingReminderScheduler.isInLastThreeDays(date);
    }

    static boolean closingReminderIsOpen(List<String> statuses) {
        if (statuses == null || statuses.size() > 1) throw inconsistent();
        if (statuses.isEmpty()) return false;
        String status = statuses.getFirst();
        if (!knownPeriodStatus(status)) throw inconsistent();
        return !"已结账".equals(status) && !"停用".equals(status);
    }

    static boolean knownPeriodStatus(String status) {
        return switch (status) {
            // 旧行的“停用”表示早于企业启用期间。
            case "进行中", "已结转", "已关账", "已结账", "停用" -> true;
            case null, default -> false;
        };
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public Notice publish(NoticePublishIntent intent, long userId, String eventKey,
        NoticeType type, String title, String content, String targetPath) {
        if (intent == null) throw new TenantLifecycleFenceException("通知发布来源意图缺失");
        intent.requireEventKey(eventKey);
        requirePublishIntent(intent.getPublishSource(), type, userId, eventKey, title, content, targetPath);
        try (NoticeInternalWriteScope scope = routes.currentNoticeInternalWrite(intent, eventKey)) {
            return publish(scope, userId, eventKey, type, title, content, targetPath);
        }
    }

    /** 撤销／到期通知只消费跨授权服务在双方锁后签发的当前事务令牌。 */
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public Notice publishCrossAuthorizationNotice(
        com.fms.crossauth.CrossTenantAuthorizationService.NoticeInvocation invocation,
        long userId, String eventKey, NoticeType type, String title, String content, String targetPath) {
        if (invocation == null || (type != NoticeType.CROSS_AUTHORIZATION_REVOKED
            && type != NoticeType.CROSS_AUTHORIZATION_EXPIRED)) {
            throw new TenantLifecycleFenceException("跨企业授权通知来源或类型缺失");
        }
        requirePublishContent(NoticePublishSource.CROSS_AUTHORIZATION, type, eventKey, title, content, targetPath);
        try (NoticeInternalWriteScope scope = routes.currentCrossAuthorizationNoticeWrite(invocation)) {
            return publish(scope, userId, eventKey, type, title, content, targetPath);
        }
    }

    public void prepareCrossAuthorizationClosureQualification(PrimaryTransactionContexts.CurrentTransaction transaction,
            org.mybatis.spring.SqlSessionTemplate sessions, long sourceTenantId, long targetTenantId) {
        if (wecomBindings == null) throw inconsistent();
        wecomBindings.prepareCrossAuthorizationQualification(transaction, sessions, sourceTenantId, targetTenantId);
    }

    public void persistCrossAuthorizationClosure(com.fms.crossauth.CrossTenantAuthorizationService.NoticeInvocation invocation) {
        try (var scope = routes.currentCrossAuthorizationNoticeWrite(invocation)) {
            persistClosure(crossClosure(scope, invocation));
        }
    }

    public boolean hasCrossAuthorizationClosure(com.fms.crossauth.CrossTenantAuthorizationService.NoticeInvocation invocation) {
        try (var scope = routes.currentCrossAuthorizationNoticeWrite(invocation)) {
            return findClosure(crossClosure(scope, invocation)) != null;
        }
    }

    public void persistTenantInitializationCompleted(NoticeInternalWriteScope scope, String operationId, long actorId) {
        // 01 仅在必需组件首次从未就绪转为就绪时签发范围，意图、收据和渠道任务须随该次原操作提交。
        scope.requireTenantInitializationCompleted(operationId, actorId);
        persistClosure(new ClosureEvent(scope, operationId, actorId));
    }

    private ClosureEvent crossClosure(NoticeInternalWriteScope scope,
            com.fms.crossauth.CrossTenantAuthorizationService.NoticeInvocation invocation) {
        return new ClosureEvent(scope, invocation.expiration() ? NoticeClosure.CROSS_AUTHORIZATION_EXPIRED
            : NoticeClosure.CROSS_AUTHORIZATION_REVOKED, invocation.authorizationId(), invocation.revision(), invocation.initiatorUserId());
    }

    public void publishWecomBindingPendingReview(com.fms.wecom.WecomManualReview.PendingResult proof) {
        try (var scope = routes.currentWecomBindingReviewNoticeWrite(proof)) {
            persistClosure(new ClosureEvent(scope, NoticeClosure.WECOM_BINDING_PENDING_REVIEW, proof.pendingId(), proof.revision(), null));
        }
    }

    public void publishVoucherNotice(VoucherService.VoucherNoticeProof proof) {
        try (var scope = routes.currentVoucherNoticeWrite(proof)) {
            var type = NoticeClosure.of(proof.noticeType().name());
            if (type == null || !type.voucherSource()) throw inconsistent();
            var event = new ClosureEvent(scope, type, proof.voucherId(),
                proof.submissionVersion(), proof.actorUserId());
            if (!event.getEventKey().equals(proof.eventKey())) throw inconsistent();
            persistClosure(event);
        }
    }

    private NoticeReliableMapper.Intent findClosure(ClosureEvent event) {
        if (reliableNotices == null) throw inconsistent();
        var rows = reliableNotices.findIntent(event.scope, event.getEventKey(), event.getNoticeType(), event.scope.getTenantId());
        if (rows == null || rows.size() > 1) throw inconsistent();
        if (rows.isEmpty()) return null;
        var row = rows.getFirst();
        if (row == null || row.intentId() == null || row.intentId() <= 0 || !event.scope.getTenantId().equals(row.ownerId())
            || !event.getEventKey().equals(row.eventKey()) || !event.getNoticeType().equals(row.noticeType())
            || !event.getSource().equals(row.sourceCode()) || !event.getObjectRef().equals(row.sourceObjectRef())
            || !event.getResultRevision().equals(row.resultRevision()) || !event.getInitiatorKind().equals(row.initiatorKind())
            || !java.util.Objects.equals(event.getInitiatorId(), row.initiatorId())
            || !java.util.Objects.equals(event.getSourceProofRef(), row.sourceProofRef())) throw inconsistent();
        return row;
    }

    private int persistClosure(ClosureEvent event) {
        var scope = event.scope;
        if (findClosure(event) != null) return 0;
        boolean creatorResult = event.type.creatorResult();
        Long creator = creatorResult ? scope.getVoucherNoticeProof().creatorUserId() : null;
        if (creator != null && creator <= 0) throw inconsistent();
        List<NoticeRecipientMapper.RecipientFacts> members = List.of();
        if (scope.isRecipientTenantEnabled()) {
            if (!creatorResult) members = recipients.findAllMemberFacts(scope);
            else if (creator != null) members = recipients.findMemberFacts(scope, creator);
        }
        if (members == null || (creatorResult && members.size() > 1)) throw inconsistent();
        var eligible = new java.util.ArrayList<Long>();
        var seen = new HashSet<Long>();
        boolean unproven = creatorResult && creator == null;
        for (var row : members) {
            if (row == null || row.userId() == null || row.userId() <= 0 || !seen.add(row.userId())) throw inconsistent();
            long user = row.userId();
            if (creatorResult && !row.userId().equals(creator)) throw inconsistent();
            var locked = recipients.lockPasswordExpirationIdentity(user);
            if (locked == null || locked.size() > 1 || !locked.isEmpty() && !Long.valueOf(user).equals(locked.getFirst())) throw inconsistent();
            if (locked.isEmpty()) { unproven = true; continue; }
            var current = recipients.findMemberFacts(scope, user);
            if (current == null || current.size() > 1) throw inconsistent();
            if (current.isEmpty()) continue;
            var eligibility = closureEligibility(scope, current.getFirst(), event.type);
            if (eligibility == PeriodEligibility.ELIGIBLE) eligible.add(user);
            else if (eligibility == PeriodEligibility.UNPROVEN) unproven = true;
        }
        String reason = eligible.isEmpty() ? (unproven ? "SOURCE_UNPROVEN" : "NO_ELIGIBLE_RECIPIENT") : null;
        if (reliableNotices.insertClosureIntent(scope, event, reason) != 1) throw inconsistent();
        var intent = findClosure(event);
        if (intent == null) throw inconsistent();
        if (eligible.isEmpty()) {
            if (creatorResult && creator != null) persistIneligibleCreatorReceipt(event, intent.intentId(), creator, unproven);
            return 0;
        }
        String eventKey = event.getEventKey(), typeCode = event.getNoticeType();
        NoticeType type = NoticeType.valueOf(typeCode);
        var preferences = new LinkedHashMap<Long, EffectiveNoticePreference>();
        for (long user : eligible) {
            var existing = reliableNotices.findReceipt(scope, user, eventKey, typeCode);
            if (!preserveExistingNotice(scope, intent.intentId(), user, eventKey, typeCode, existing)) {
                preferences.put(user, effectivePreference(scope, user, type));
            }
        }
        // 只有本次需要新建企微任务的接收人依赖应用及绑定资格。
        boolean needsWecom = preferences.values().stream().anyMatch(EffectiveNoticePreference::wecomEnabled);
        if (needsWecom && wecomBindings == null) throw inconsistent();
        int created = 0;
        try (var channel = needsWecom ? wecomBindings.openFixedEvent(scope) : null) {
            for (var recipient : preferences.entrySet()) {
                if (persistClosureRecipient(event, intent.intentId(), recipient.getKey(), recipient.getValue(), channel)) created++;
            }
        }
        return created;
    }

    private void persistIneligibleCreatorReceipt(ClosureEvent event, long intentId, long creator, boolean unproven) {
        var scope = event.scope;
        String eventKey = event.getEventKey(), type = event.getNoticeType();
        var existing = reliableNotices.findReceipt(scope, creator, eventKey, type);
        if (preserveExistingNotice(scope, intentId, creator, eventKey, type, existing)) return;
        String outcome = unproven ? "SOURCE_UNPROVEN" : "RECIPIENT_INELIGIBLE";
        insertAndVerifyReceipt(scope, intentId, creator, eventKey, type, null, null, outcome, outcome);
    }

    private PeriodEligibility closureEligibility(NoticeInternalWriteScope scope,
            NoticeRecipientMapper.RecipientFacts facts, NoticeClosure type) {
        if (scope.getPublishSource() != type.source || facts == null || facts.userId() == null || facts.userId() <= 0) {
            throw inconsistent();
        }
        return evaluateRecipientEligibility(scope, facts, () -> recipients.lockRecipientRoles(scope, facts.userId()), current -> {
            if (type == NoticeClosure.TENANT_INITIALIZATION_COMPLETED) return initializationEligibility(current);
            if (type == NoticeClosure.WECOM_BINDING_PENDING_REVIEW) {
                // shortcut: 03实际待审处理资格尚未接入，原BE-06提供对象资格后使用其结论。
                return PeriodEligibility.UNPROVEN;
            }
            if (type == NoticeClosure.CLOSING_REMINDER) return closingReminderEligibility(current);
            if (type == NoticeClosure.DEPRECIATION_PENDING) return depreciationReminderEligibility(current);
            if (type == NoticeClosure.VOUCHER_PENDING_REVIEW) {
                var proof = scope.getVoucherNoticeProof();
                return pendingVoucherReviewEligibility(current, proof.creatorUserId(), proof.sameAuditorAllowed());
            }
            if (type.creatorResult()) {
                var proof = scope.getVoucherNoticeProof();
                return current.userId().equals(proof.creatorUserId()) && current.forAction("voucher:view").isPresent()
                    ? PeriodEligibility.ELIGIBLE : PeriodEligibility.INELIGIBLE;
            }
            return crossAuthorizationEligibility(current);
        });
    }

    PeriodEligibility pendingVoucherDeliveryEligible(NoticeInternalWriteScope scope, NoticeDeliveryService.Claim claim,
            NoticeRecipientMapper.RecipientFacts facts, Long creatorUserId) {
        NoticeDeliveryService.Claim.requirePendingVoucherSource(claim, scope);
        if (facts == null || !Long.valueOf(claim.recipientUserId()).equals(facts.userId()) || voucherServices == null) {
            throw inconsistent();
        }
        var service = voucherServices.getIfAvailable();
        if (service == null) throw inconsistent();
        boolean sameAuditorAllowed = service.allowSameAuditorForPendingReviewNotice(scope, claim);
        return evaluateRecipientEligibility(scope, facts, () -> recipients.lockRecipientRoles(scope, facts.userId()),
            current -> pendingVoucherReviewEligibility(current, creatorUserId, sameAuditorAllowed));
    }

    private static PeriodEligibility pendingVoucherReviewEligibility(
            com.fms.auth.CurrentTenantEffectivePermissionsReader.CurrentHomePermissions permissions, Long creatorUserId,
            boolean sameAuditorAllowed) {
        var view = permissions.forAction("voucher:view");
        var review = permissions.forAction("voucher:review");
        if (view.isEmpty() || review.isEmpty()) return PeriodEligibility.INELIGIBLE;
        boolean coversAll = view.get().dataScope() == com.fms.role.DataScope.ALL
            && review.get().dataScope() == com.fms.role.DataScope.ALL;
        if (creatorUserId == null && (!coversAll || !sameAuditorAllowed)) return PeriodEligibility.UNPROVEN;
        boolean isCreator = permissions.userId().equals(creatorUserId);
        return (coversAll || isCreator) && (!isCreator || sameAuditorAllowed)
            ? PeriodEligibility.ELIGIBLE : PeriodEligibility.INELIGIBLE;
    }

    PeriodEligibility depreciationReminderDeliveryEligible(NoticeInternalWriteScope scope, NoticeDeliveryService.Claim claim,
            NoticeRecipientMapper.RecipientFacts facts) {
        NoticeDeliveryService.Claim.requireDepreciationReminderSource(claim, scope);
        if (facts == null || !Long.valueOf(claim.recipientUserId()).equals(facts.userId())) throw inconsistent();
        return evaluateRecipientEligibility(scope, facts, () -> recipients.lockRecipientRoles(scope, facts.userId()),
            NoticeInternalPersistenceService::depreciationReminderEligibility);
    }

    private static PeriodEligibility depreciationReminderEligibility(
        com.fms.auth.CurrentTenantEffectivePermissionsReader.CurrentHomePermissions permissions) {
        return permissions.forAction("asset_depreciation:view").isPresent()
                && permissions.forAction("asset_depreciation:execute").isPresent() && permissions.forAction("voucher:create").isPresent()
            ? PeriodEligibility.ELIGIBLE : PeriodEligibility.INELIGIBLE;
    }

    PeriodEligibility closingReminderDeliveryEligible(NoticeInternalWriteScope scope, NoticeDeliveryService.Claim claim,
            NoticeRecipientMapper.RecipientFacts facts) {
        NoticeDeliveryService.Claim.requireClosingReminderSource(claim, scope);
        if (facts == null || !Long.valueOf(claim.recipientUserId()).equals(facts.userId())) throw inconsistent();
        return evaluateRecipientEligibility(scope, facts, () -> recipients.lockRecipientRoles(scope, facts.userId()),
            NoticeInternalPersistenceService::closingReminderEligibility);
    }

    private static PeriodEligibility closingReminderEligibility(
        com.fms.auth.CurrentTenantEffectivePermissionsReader.CurrentHomePermissions permissions) {
        return permissions.forAction("period:view").map(grant -> grant.dataScope() == com.fms.role.DataScope.ALL).orElse(false)
            ? PeriodEligibility.ELIGIBLE : PeriodEligibility.INELIGIBLE;
    }

    PeriodEligibility crossAuthorizationDeliveryEligible(NoticeInternalWriteScope scope, NoticeDeliveryService.Claim claim,
        NoticeRecipientMapper.RecipientFacts facts) {
        NoticeDeliveryService.Claim.requireCrossAuthorizationSource(claim, scope);
        if (facts == null || !Long.valueOf(claim.recipientUserId()).equals(facts.userId())) throw inconsistent();
        return evaluateRecipientEligibility(scope, facts, () -> recipients.lockRecipientRoles(scope, facts.userId()),
            NoticeInternalPersistenceService::crossAuthorizationEligibility);
    }

    private static PeriodEligibility crossAuthorizationEligibility(
        com.fms.auth.CurrentTenantEffectivePermissionsReader.CurrentHomePermissions permissions) {
        return permissions.forAction("cross:assign").map(grant -> grant.dataScope() == com.fms.role.DataScope.ALL).orElse(false)
            ? PeriodEligibility.ELIGIBLE : PeriodEligibility.INELIGIBLE;
    }

    private static PeriodEligibility initializationEligibility(
            com.fms.auth.CurrentTenantEffectivePermissionsReader.CurrentHomePermissions permissions) {
        return permissions.forAction("tenant:initialize_view").isPresent() ? PeriodEligibility.ELIGIBLE : PeriodEligibility.INELIGIBLE;
    }

    PeriodEligibility initializationDeliveryEligible(NoticeInternalWriteScope scope, NoticeDeliveryService.Claim claim,
            NoticeRecipientMapper.RecipientFacts facts) {
        NoticeDeliveryService.Claim.requireInitializationSource(claim, scope);
        if (facts == null || !Long.valueOf(claim.recipientUserId()).equals(facts.userId())) throw inconsistent();
        return evaluateRecipientEligibility(scope, facts, () -> recipients.lockRecipientRoles(scope, facts.userId()),
            NoticeInternalPersistenceService::initializationEligibility);
    }

    private boolean persistClosureRecipient(ClosureEvent event, long intentId, long user,
            EffectiveNoticePreference preference, WecomNoticeBindingService.FixedEventSnapshot channel) {
        var scope = event.scope;
        String eventKey = event.getEventKey(), type = event.getNoticeType();
        boolean inApp = preference.inAppEnabled();
        boolean wecom = preference.wecomEnabled();
        WecomNoticeBindingService.Binding binding = null;
        if (wecom && channel != null) {
            var employees = recipients.lockClosureEmployee(scope, user, channel);
            if (employees == null || employees.size() > 2) throw inconsistent();
            if (employees.size() == 1) binding = channel.qualify(scope, user, eventKey, employees.getFirst());
        }
        Long noticeId = null;
        if (inApp) {
            if (notices.insert(scope, user, eventKey, type, event.type.title, event.getSummary(), event.getTarget(),
                NoticeRowValues.encodeTime(LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai")), "通知生成时间")) != 1) throw inconsistent();
            var saved = notices.findForRecipientTypeEvent(scope, user, eventKey, type);
            if (saved == null || saved.size() != 1) throw inconsistent();
            var savedNotice = checkedRecipientEvent(saved.getFirst(), user, eventKey);
            if (!type.equals(savedNotice.noticeType())) throw inconsistent();
            noticeId = savedNotice.noticeId();
        }
        String outcome = binding != null ? "QUEUED" : wecom ? "CHANNEL_UNPROVEN" : inApp ? "CREATED" : "SKIPPED_PREFERENCE";
        String reason = wecom && binding == null ? "CHANNEL_CONTEXT_UNPROVEN" : null;
        var receipt = insertAndVerifyReceipt(scope, intentId, user, eventKey, type,
            preference.typePreferenceRevision(), noticeId, outcome, reason);
        if (binding != null && reliableNotices.insertClosureTask(scope, event, receipt.receiptId(), binding) != 1) throw inconsistent();
        return noticeId != null;
    }

    /** 同接收人、类型和完整事件键已有历史收据时，保留原发布结果。 */
    private boolean preserveExistingNotice(NoticeInternalWriteScope scope, long intentId, long user,
            String eventKey, String type, List<NoticeReliableMapper.Receipt> receipts) {
        if (receipts == null || receipts.size() > 1) throw inconsistent();
        var previous = notices.findForRecipientTypeEvent(scope, user, eventKey, type);
        if (previous == null || previous.size() > 1) throw inconsistent();
        Long noticeId = previous.isEmpty() ? null
            : checkedPublishedNotice(previous.getFirst(), user, eventKey, NoticeType.valueOf(type)).noticeId();
        if (!receipts.isEmpty()) {
            var receipt = checkedReceipt(receipts.getFirst(), user, eventKey, type);
            if (!"HISTORICAL_UNKNOWN".equals(receipt.outcome()) || receipt.noticeId() == null
                || receipt.noticeId() <= 0 || noticeId != null && !noticeId.equals(receipt.noticeId())) throw inconsistent();
            return true;
        }
        if (noticeId == null) return false;
        insertAndVerifyReceipt(scope, intentId, user, eventKey, type, null, noticeId, "HISTORICAL_UNKNOWN", null);
        return true;
    }

    private NoticeReliableMapper.Receipt insertAndVerifyReceipt(NoticeInternalWriteScope scope, long intentId, long user,
            String eventKey, String type, String preferenceRevision, Long noticeId, String outcome, String reason) {
        if (reliableNotices.insertReceipt(scope, intentId, user, eventKey, type, preferenceRevision,
            noticeId, outcome, reason) != 1) throw inconsistent();
        var saved = reliableNotices.findReceipt(scope, user, eventKey, type);
        if (saved == null || saved.size() != 1) throw inconsistent();
        var receipt = checkedReceipt(saved.getFirst(), user, eventKey, type);
        if (!Long.valueOf(intentId).equals(receipt.intentId()) || !outcome.equals(receipt.outcome())
            || !java.util.Objects.equals(noticeId, receipt.noticeId())
            || !java.util.Objects.equals(preferenceRevision, receipt.preferenceRevision())
            || !java.util.Objects.equals(reason, receipt.reasonCode())) throw inconsistent();
        return receipt;
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class ClosureEvent {
        private final NoticeInternalWriteScope scope;
        private final NoticeClosure type;
        private final long objectId;
        private final Long revision;
        private final Long initiator;
        private final String initializationOperationId;

        private ClosureEvent(NoticeInternalWriteScope scope, NoticeClosure type, long objectId, long revision, Long initiator) {
            this.scope = scope; this.type = type; this.objectId = objectId; this.revision = revision; this.initiator = initiator;
            this.initializationOperationId = null;
            require(scope);
        }
        private ClosureEvent(NoticeInternalWriteScope scope, String operationId, long actorId) {
            this.scope = scope;
            this.type = NoticeClosure.TENANT_INITIALIZATION_COMPLETED;
            this.objectId = scope.getTenantId();
            this.revision = null;
            this.initiator = actorId;
            this.initializationOperationId = operationId;
            require(scope);
        }
        void require(NoticeInternalWriteScope expected) {
            if (scope == null || scope != expected || scope.isPlatformIdentity() || scope.getPublishSource() != type.source
                || objectId <= 0
                || (!type.voucherSource()
                    && (type.systemInitiated() ? initiator != null : initiator == null || initiator <= 0))) throw inconsistent();
            if (type == NoticeClosure.TENANT_INITIALIZATION_COMPLETED) {
                scope.requireTenantInitializationCompleted(initializationOperationId, initiator);
                return;
            }
            if (revision == null || revision < 0 || (revision == 0 && !type.creatorResult())) throw inconsistent();
            if (type.monthlyReminder()) {
                var expectedPeriod = type == NoticeClosure.CLOSING_REMINDER
                    ? scope.getClosingReminderPeriod() : scope.getDepreciationReminderPeriod();
                if (revision != 1 || !expectedPeriod.equals(NoticeClosure.reminderPeriod(objectId))) throw inconsistent();
            }
            if (type.voucherSource()) {
                var proof = scope.getVoucherNoticeProof();
                if (!type.name().equals(proof.noticeType().name()) || objectId != proof.voucherId() || revision != proof.submissionVersion()
                    || proof.resultRevision() == null || !java.util.Objects.equals(initiator, proof.actorUserId())) {
                    throw inconsistent();
                }
            }
        }
        public static ClosureEvent requireForSql(ClosureEvent event, NoticeInternalWriteScope scope) {
            if (event == null) throw inconsistent();
            event.require(scope);
            return event;
        }
        public String getSource() { return type.source.name(); }
        public String getEventKey() { return type.eventKey(scope.getTenantCode(), objectId, getResultRevision()); }
        public String getNoticeType() { return type.name(); }
        public String getObjectRef() { return Long.toString(objectId); }
        public String getResultRevision() {
            if (type == NoticeClosure.TENANT_INITIALIZATION_COMPLETED) return initializationOperationId;
            return type.voucherSource() ? scope.getVoucherNoticeProof().resultRevision() : Long.toString(revision);
        }
        public String getInitiatorKind() {
            if (type.voucherSource()) return scope.getVoucherNoticeProof().actorKind();
            return type.systemInitiated() ? "SYSTEM" : "USER";
        }
        public Long getInitiatorId() { return initiator; }
        public String getSourceProofRef() {
            if (type == NoticeClosure.TENANT_INITIALIZATION_COMPLETED) return scope.getTenantInitializationRequestKey();
            return type.voucherSource() ? scope.getVoucherNoticeProof().sourceProofRef() : null;
        }
        public String getSummary() { return type.summary; }
        public String getTarget() { return type.target(objectId); }
        byte[] payloadDigest(long userId) { return type.payloadDigest(userId, objectId); }
    }

    /** Outbox通知在markDelivered之前与原投递事务共同提交或回滚。 */
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public int publishExternalOutboxNotice(
        com.fms.external.ExternalOutboxDispatcher.NoticeInvocation invocation,
        NoticeType type, String title, String content, String targetPath) {
        if (invocation == null || type == null
            || ("EXTERNAL_DOCUMENT_ACCEPTED".equals(invocation.eventType())
                && type != NoticeType.VOUCHER_PENDING_REVIEW)
            || ("EXTERNAL_MAPPING_SUGGESTION_REJECTED".equals(invocation.eventType())
                && type != NoticeType.EXTERNAL_CODE_PENDING_MAPPING)) {
            throw new TenantLifecycleFenceException("外部outbox通知来源与类型不匹配");
        }
        requirePublishContent(NoticePublishSource.EXTERNAL_OUTBOX, type, invocation.eventKey(), title, content,
            targetPath);
        try (NoticeInternalWriteScope scope = routes.currentExternalOutboxNoticeWrite(invocation)) {
            List<NoticeRecipientMapper.RecipientFacts> rows = recipients.findAllMemberFacts(scope);
            if (rows == null) throw inconsistent();
            Set<Long> seen = new HashSet<>();
            List<String> required = requiredRoles(NoticePublishSource.EXTERNAL_OUTBOX, type);
            int published = 0;
            for (var facts : rows) {
                if (facts == null || facts.userId() == null || facts.userId() <= 0 || !seen.add(facts.userId())) {
                    throw inconsistent();
                }
                if (!Integer.valueOf(1).equals(facts.enabled()) || !Integer.valueOf(0).equals(facts.deleted())
                    || !Integer.valueOf(1).equals(facts.membershipEnabled())
                    || !Integer.valueOf(0).equals(facts.membershipDeleted())) continue;
                List<String> roles = TenantUserFactsRow.parseStringArrayStrict(facts.roleCodes());
                if (roles == null || required.stream().noneMatch(roles::contains)) continue;
                String eventKey = invocation.eventKey() + ":" + facts.userId();
                if (publish(scope, facts.userId(), eventKey, type, title, content, targetPath) != null) published++;
            }
            return published;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public int publishToCurrentMembers(NoticePublishIntent intent, String eventKey, NoticeType type,
        String title, String content, String targetPath) {
        if (intent == null) throw new TenantLifecycleFenceException("通知发布来源意图缺失");
        intent.requireEventKey(eventKey);
        requireCurrentMemberContent(intent.getPublishSource(), type, eventKey, title, content, targetPath);
        try (NoticeInternalWriteScope scope = routes.currentNoticeInternalWrite(intent, eventKey)) {
            return publishToCurrentMembers(scope, eventKey, type, title, content, targetPath);
        }
    }

    /** 只消费08命令在当前原主事务读回的真实结账结果。 */
    public int persistPeriodCloseResult(com.fms.period.AccountingPeriodCloseCoordinator.ResultProof proof,
            com.fms.wecom.WecomNoticeBindingService.PeriodSnapshot channel) {
        if(proof==null || reliableNotices==null)throw inconsistent();
        proof.requireCurrent();
        try(NoticeInternalWriteScope scope=routes.currentPeriodCloseNoticeWrite(proof)) {
            PeriodCandidate.requireSource(proof,scope);
            if(channel!=null)channel.bind(scope,proof);
            NoticeType type = proof.succeeded() ? NoticeType.CLOSING_COMPLETED : NoticeType.CLOSING_FAILED;
            int created = persistPeriodNotice(scope, proof, channel, type);
            if (proof.succeeded() && hasAgedAssets(proof)) {
                created += persistPeriodNotice(scope, proof, channel, NoticeType.AGED_ASSET_REMINDER);
            }
            return created;
        }
    }

    private boolean hasAgedAssets(com.fms.period.AccountingPeriodCloseCoordinator.ResultProof proof) {
        if (fixedAssets == null || !proof.succeeded()) throw inconsistent();
        var intent = routes.issuePeriodClosedNoticeIntent(proof.sourceScope());
        try (var scope = routes.currentPeriodCloseAgedAssetRead(intent)) {
            scope.beforeSql();
            try { return fixedAssets.countFullyDepreciatedInUse(scope) > 0; }
            finally { scope.afterSql(); }
        }
    }

    private int persistPeriodNotice(NoticeInternalWriteScope scope,
            com.fms.period.AccountingPeriodCloseCoordinator.ResultProof proof,
            WecomNoticeBindingService.PeriodSnapshot channel, NoticeType type) {
        // 同一原命令和类型保留第一次确定的接收结果。
        if (findPeriodIntent(scope, proof, type) != null) return 0;
        String eventKey = proof.eventKey();
        String title = switch (type) {
            case CLOSING_COMPLETED -> "结账完成";
            case CLOSING_FAILED -> "结账失败";
            case AGED_ASSET_REMINDER -> "逾龄资产提醒";
            default -> throw inconsistent();
        };
        String content = NoticeReliableMapper.periodSummary(type.name());
        String target = NoticeReliableMapper.periodTarget(type.name());
        List<NoticeRecipientMapper.RecipientFacts> rows=recipients.lockPeriodCandidates(scope,proof);
        if(rows==null)throw inconsistent();
        var evaluated=new java.util.ArrayList<PeriodEvaluated>();var seen=new HashSet<Long>();
        for(var facts:rows) {
            if(facts==null || facts.userId()==null || facts.userId()<=0 || !seen.add(facts.userId()))throw inconsistent();
            var candidate=new PeriodCandidate(scope,proof,facts);
            evaluated.add(new PeriodEvaluated(candidate,periodEligible(candidate,type)));
        }
        boolean noEligible=evaluated.stream().noneMatch(item->item.eligibility()==PeriodEligibility.ELIGIBLE);
        String noEligibleReason=noEligible?(evaluated.stream().anyMatch(item->item.eligibility()==PeriodEligibility.UNPROVEN)
            ?"SOURCE_UNPROVEN":"NO_ELIGIBLE_RECIPIENT"):null;
        if (reliableNotices.insertPeriodIntent(scope, proof, type, noEligibleReason) != 1) throw inconsistent();
        var intent = findPeriodIntent(scope, proof, type);
        if (intent == null) throw inconsistent();
        int created=0;
        for(var item:evaluated) {
            var candidate=item.candidate();long userId=candidate.getUserId();
            var old=reliableNotices.findReceipt(scope,userId,eventKey,type.name());
            if (preserveExistingNotice(scope, intent.intentId(), userId, eventKey, type.name(), old)) continue;
            if(item.eligibility()!=PeriodEligibility.ELIGIBLE) {
                String reason=item.eligibility()==PeriodEligibility.UNPROVEN?"SOURCE_UNPROVEN":"RECIPIENT_INELIGIBLE";
                insertPeriodReceipt(scope, intent, userId, null, null, reason, reason);
                continue;
            }
            var preferences=notices.findSavedPreference(scope,userId,type.name());
            if(preferences==null || preferences.size()>1)throw inconsistent();
            NoticePreferenceRow preference=preferences.isEmpty()?null:preferences.getFirst();
            if(preference!=null && (!binary(preference.inAppEnabled()) || !binary(preference.wecomEnabled())))throw inconsistent();
            NoticeChannelPreference channelPreference=channelPreference(scope,userId);
            boolean inApp=channelPreference.inAppEnabled() && (preference==null || preference.inAppEnabled()==1);
            boolean wecom=channelPreference.wecomEnabled() && (preference==null || preference.wecomEnabled()==1);
            WecomNoticeBindingService.Binding binding=null;
            if(wecom && channel!=null) {
                var employees=recipients.lockPeriodEmployee(scope,candidate,channel);
                if(employees==null || employees.size()>2)throw inconsistent();
                if(employees.size()==1) {
                    var employee=employees.getFirst();
                    if(employee!=null && employee.employeeId()!=null && employee.employeeId()>0
                            && Long.valueOf(userId).equals(employee.userId()) && Integer.valueOf(1).equals(employee.status())
                            && Integer.valueOf(1).equals(employee.wxQualificationUnchanged()))
                        binding=channel.qualify(new PeriodEmployeeProof(candidate,channel,employee));
                }
            }
            NoticeRow saved=null;
            if(inApp) {
                if(notices.insert(scope,userId,eventKey,type.name(),title,content,target,
                        NoticeRowValues.encodeTime(LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai")),"通知生成时间"))!=1)throw inconsistent();
                var existing=notices.findForRecipientTypeEvent(scope,userId,eventKey,type.name());
                if(existing==null || existing.size()!=1)throw inconsistent();
                saved=checkedRecipientEvent(existing.getFirst(),userId,eventKey);
                if(!type.name().equals(saved.noticeType()))throw inconsistent();created++;
            }
            String outcome=wecom && binding!=null?"QUEUED":wecom?"CHANNEL_UNPROVEN":inApp?"CREATED":"SKIPPED_PREFERENCE";
            String reason=wecom && binding==null?"CHANNEL_CONTEXT_UNPROVEN":null;
            var receipt = insertPeriodReceipt(scope, intent, userId, preference == null ? null : preference.changedAtIso(),
                saved == null ? null : saved.noticeId(), outcome, reason);
            if(binding!=null) {
                if(reliableNotices.insertPeriodChannelTask(scope, proof, type, receipt.receiptId(), binding)!=1)throw inconsistent();
            }
        }
        return created;
    }

    private NoticeReliableMapper.Intent findPeriodIntent(NoticeInternalWriteScope scope,
        com.fms.period.AccountingPeriodCloseCoordinator.ResultProof proof, NoticeType type) {
        var intents = reliableNotices.findIntent(scope, proof.eventKey(), type.name(), proof.tenantId());
        if (intents == null || intents.size() > 1) throw inconsistent();
        if (intents.isEmpty()) return null;
        var intent = intents.getFirst();
        if (intent == null || intent.intentId() == null || intent.intentId() <= 0
            || !Long.valueOf(proof.tenantId()).equals(intent.ownerId()) || !proof.eventKey().equals(intent.eventKey())
            || !type.name().equals(intent.noticeType()) || !scope.getPublishSource().name().equals(intent.sourceCode())
            || !proof.periodId().equals(intent.sourceObjectRef()) || !proof.commandReference().equals(intent.resultRevision())
            || !proof.commandReference().equals(intent.sourceProofRef()) || !"USER".equals(intent.initiatorKind())
            || !Long.valueOf(proof.actorUserId()).equals(intent.initiatorId())) throw inconsistent();
        return intent;
    }

    private NoticeReliableMapper.Receipt insertPeriodReceipt(NoticeInternalWriteScope scope,
        NoticeReliableMapper.Intent intent, long userId, String preferenceRevision, Long noticeId, String outcome, String reason) {
        return insertAndVerifyReceipt(scope, intent.intentId(), userId, intent.eventKey(), intent.noticeType(),
            preferenceRevision, noticeId, outcome, reason);
    }

    PeriodEligibility periodDeliveryEligible(NoticeInternalWriteScope scope,NoticeDeliveryService.Claim claim,
            NoticeRecipientMapper.RecipientFacts facts,NoticeType type) {
        if(claim==null || facts==null || type==null || !type.name().equals(claim.getTask().noticeType()))throw inconsistent();
        return periodEligible(new PeriodCandidate(scope,claim,facts),type);
    }
    private PeriodEligibility periodEligible(PeriodCandidate candidate,NoticeType type) {
        candidate.requireCurrent(candidate.scope);
        return evaluateRecipientEligibility(candidate.scope, candidate.facts,
            () -> recipients.lockPeriodRoles(candidate.scope, candidate), current -> {
                if (type == NoticeType.AGED_ASSET_REMINDER) {
                    return current.forAction("asset:view").map(grant -> grant.dataScope() == com.fms.role.DataScope.ALL).orElse(false)
                        ? PeriodEligibility.ELIGIBLE : PeriodEligibility.INELIGIBLE;
                }
                boolean view=current.forAction("period:view").map(grant->grant.dataScope()==com.fms.role.DataScope.ALL).orElse(false);
                boolean allowed=view && (type!=NoticeType.CLOSING_FAILED || current.forAction("period:close")
                    .map(grant->grant.dataScope()==com.fms.role.DataScope.ALL).orElse(false));
                return allowed?PeriodEligibility.ELIGIBLE:PeriodEligibility.INELIGIBLE;
            });
    }

    private PeriodEligibility evaluateRecipientEligibility(NoticeInternalWriteScope scope, NoticeRecipientMapper.RecipientFacts facts,
            java.util.function.Supplier<List<NoticeRecipientMapper.PeriodRole>> roles,
            java.util.function.Function<com.fms.auth.CurrentTenantEffectivePermissionsReader.CurrentHomePermissions, PeriodEligibility> qualification) {
        if(!binary(facts.enabled()) || !binary(facts.deleted()) || !binary(facts.membershipEnabled())
                || !binary(facts.membershipDeleted()))return PeriodEligibility.UNPROVEN;
        if(facts.enabled()!=1 || facts.deleted()!=0 || facts.membershipEnabled()!=1 || facts.membershipDeleted()!=0)return PeriodEligibility.INELIGIBLE;
        List<String> references;
        try {references=TenantUserFactsRow.parseStringArrayStrict(facts.roleCodes());}
        catch(IllegalArgumentException invalid){return PeriodEligibility.UNPROVEN;}
        if(references==null)return PeriodEligibility.UNPROVEN;
        var expected=new java.util.HashSet<>(references);
        var rows=roles.get();
        if(rows==null)throw inconsistent();
        var seenCodes=new java.util.HashSet<String>();var seenIds=new java.util.HashSet<Long>();
        var grants=new java.util.ArrayList<com.fms.auth.CurrentTenantEffectivePermissionsReader.RoleGrant>();
        for(var role:rows) {
            if(role==null || role.roleId()==null || role.roleId()<=0 || role.roleCode()==null
                    || role.roleCode().length==0 || role.roleCode().length>256 || !binary(role.enabled()) || role.revision()==null || role.revision()<=0
                    || !("ALL".equals(role.dataScope()) || "SELF".equals(role.dataScope())))return PeriodEligibility.UNPROVEN;
            String code;
            try {code=java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(role.roleCode())).toString();}
            catch(java.nio.charset.CharacterCodingException invalid){return PeriodEligibility.UNPROVEN;}
            List<String> permissions;
            try {permissions=TenantUserFactsRow.parseStringArrayStrict(role.permissions());}
            catch(IllegalArgumentException invalid){return PeriodEligibility.UNPROVEN;}
            if(permissions==null || !expected.contains(code) || !seenCodes.add(code) || !seenIds.add(role.roleId()))return PeriodEligibility.UNPROVEN;
            grants.add(new com.fms.auth.CurrentTenantEffectivePermissionsReader.RoleGrant(role.roleId(),code,role.enabled()==1,
                permissions,com.fms.role.DataScope.valueOf(role.dataScope()),role.revision()));
        }
        if(!seenCodes.equals(expected))return PeriodEligibility.UNPROVEN;
        var current=new com.fms.auth.CurrentTenantEffectivePermissionsReader.CurrentHomePermissions(
            scope.getTenantCode(),facts.userId(),grants);
        return qualification.apply(current);
    }
    private static boolean binary(Integer value){return Integer.valueOf(0).equals(value) || Integer.valueOf(1).equals(value);}
    enum PeriodEligibility { ELIGIBLE, INELIGIBLE, UNPROVEN }
    private record PeriodEvaluated(PeriodCandidate candidate,PeriodEligibility eligibility) { }

    /** 只由原结账结果下已锁候选创建，不提供任意用户鉴权入口。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class PeriodCandidate {
        private final NoticeInternalWriteScope scope;
        private final com.fms.period.AccountingPeriodCloseCoordinator.ResultProof proof;
        private final NoticeDeliveryService.Claim claim;
        private final NoticeRecipientMapper.RecipientFacts facts;
        private PeriodCandidate(NoticeInternalWriteScope scope,
                com.fms.period.AccountingPeriodCloseCoordinator.ResultProof proof,NoticeRecipientMapper.RecipientFacts facts) {
            this.scope=scope;this.proof=proof;this.claim=null;this.facts=facts;requireCurrent(scope);
        }
        private PeriodCandidate(NoticeInternalWriteScope scope,NoticeDeliveryService.Claim claim,
                NoticeRecipientMapper.RecipientFacts facts) {
            this.scope=scope;this.proof=null;this.claim=claim;this.facts=facts;requireCurrent(scope);
        }
        public void requireCurrent(NoticeInternalWriteScope expected) {
            if(expected!=scope || facts==null || facts.userId()==null || facts.userId()<=0)throw inconsistent();
            if(proof!=null)requireSource(proof,scope);
            else {
                if(claim==null)throw inconsistent();claim.requireCandidateScope(scope);
                if(claim.recipientUserId()!=facts.userId())throw inconsistent();
            }
        }
        public long getUserId(){requireCurrent(scope);return facts.userId();}
        public static PeriodCandidate requireForSql(PeriodCandidate candidate,NoticeInternalWriteScope scope) {
            if(candidate==null)throw inconsistent();candidate.requireCurrent(scope);return candidate;
        }
        public static com.fms.period.AccountingPeriodCloseCoordinator.ResultProof requireSource(
                com.fms.period.AccountingPeriodCloseCoordinator.ResultProof proof,NoticeInternalWriteScope scope) {
            if(proof==null || scope==null)throw inconsistent();proof.requireCurrent();
            if(scope.isPlatformIdentity() || !Long.valueOf(proof.tenantId()).equals(scope.getTenantId())
                || scope.getPublishSource()!=(proof.succeeded()?NoticePublishSource.PERIOD_CLOSED:NoticePublishSource.PERIOD_CLOSE_FAILED))throw inconsistent();
            return proof;
        }
        public static String requireNoticeType(com.fms.period.AccountingPeriodCloseCoordinator.ResultProof proof,
                NoticeInternalWriteScope scope, NoticeType type) {
            requireSource(proof, scope);
            if (proof.succeeded() ? type != NoticeType.CLOSING_COMPLETED && type != NoticeType.AGED_ASSET_REMINDER
                    : type != NoticeType.CLOSING_FAILED) throw inconsistent();
            return type.name();
        }
        @Override public String toString(){return "结账通知原接收候选";}
    }

    /** 只消费07实际退回并回读的结果；所有通知事实在原A/B事务及审计锚前完成。 */
    public void persistCrossVoucherReturn(com.fms.voucher.VoucherService.VoucherReviewReturnProof proof,
            WecomNoticeBindingService.CrossVoucherPrepared prepared) {
        if(proof==null || reliableNotices==null)throw inconsistent();proof.requireCurrent();
        proof.requireNoticePreparation(prepared);
        try(NoticeInternalWriteScope scope=routes.currentCrossVoucherReturnNoticeWrite(proof);
            var channel=prepared==null?null:prepared.open(scope,proof)) {
            VoucherCandidate.requireSource(proof,scope);
            String eventKey="voucher:"+proof.voucherId()+":review-returned:"+proof.submissionVersion();
            String type=NoticeType.VOUCHER_REVIEW_RETURNED.name();Long creator=proof.creatorUserId();
            VoucherCandidate candidate=null;PeriodEligibility eligibility=PeriodEligibility.UNPROVEN;
            if(creator!=null && creator>0) {
                var locked=recipients.lockPasswordExpirationIdentity(creator);
                if(locked==null || locked.size()>1)throw inconsistent();
                if(!locked.isEmpty()) {
                    if(!creator.equals(locked.getFirst()))throw inconsistent();
                    var rows=recipients.findMemberFacts(scope,creator);
                    if(rows==null || rows.size()>1)throw inconsistent();
                    if(!rows.isEmpty()) {candidate=new VoucherCandidate(scope,proof,null,rows.getFirst());eligibility=voucherEligible(candidate);}
                }
            }
            String reason=eligibility==PeriodEligibility.ELIGIBLE?null:
                eligibility==PeriodEligibility.INELIGIBLE?"NO_ELIGIBLE_RECIPIENT":"SOURCE_UNPROVEN";
            var intents=reliableNotices.findIntent(scope,eventKey,type,proof.tenantId());
            if(intents==null || intents.size()>1)throw inconsistent();
            if(intents.isEmpty()) {
                if(reliableNotices.insertVoucherReturnIntent(scope,proof,reason)!=1)throw inconsistent();
                intents=reliableNotices.findIntent(scope,eventKey,type,proof.tenantId());
            }
            if(intents==null || intents.size()!=1)throw inconsistent();var intent=intents.getFirst();
            if(intent==null || intent.intentId()==null || intent.intentId()<=0 || !"VOUCHER".equals(intent.sourceCode())
                    || !Long.valueOf(proof.tenantId()).equals(intent.ownerId()) || !eventKey.equals(intent.eventKey())
                    || !type.equals(intent.noticeType()) || !Long.toString(proof.voucherId()).equals(intent.sourceObjectRef())
                    || !Integer.toString(proof.submissionVersion()).equals(intent.resultRevision())
                    || !java.util.Objects.equals(proof.getSourceProofRef(),intent.sourceProofRef())
                    || !"USER".equals(intent.initiatorKind()) || !Long.valueOf(proof.actorUserId()).equals(intent.initiatorId()))throw inconsistent();
            if(creator==null || creator<=0)return;
            var existing=reliableNotices.findReceipt(scope,creator,eventKey,type);
            if(existing==null || existing.size()>1)throw inconsistent();
            if(!existing.isEmpty()) {
                var receipt=checkedReceipt(existing.getFirst(),creator,eventKey,type);
                if (intent.intentId().equals(receipt.intentId()) && !"HISTORICAL_UNKNOWN".equals(receipt.outcome())) return;
            }
            if (preserveExistingNotice(scope, intent.intentId(), creator, eventKey, type, existing)) return;
            if(eligibility!=PeriodEligibility.ELIGIBLE) {
                String outcome=eligibility==PeriodEligibility.INELIGIBLE?"RECIPIENT_INELIGIBLE":"SOURCE_UNPROVEN";
                insertAndVerifyReceipt(scope, intent.intentId(), creator, eventKey, type, null, null, outcome, outcome);
                return;
            }
            var preferences=notices.findSavedPreference(scope,creator,type);
            if(preferences==null || preferences.size()>1)throw inconsistent();
            var preference=preferences.isEmpty()?null:preferences.getFirst();
            if(preference!=null && (!binary(preference.inAppEnabled()) || !binary(preference.wecomEnabled())))throw inconsistent();
            var channels=channelPreference(scope,creator);
            boolean inApp=channels.inAppEnabled() && (preference==null || preference.inAppEnabled()==1);
            boolean wecom=channels.wecomEnabled() && (preference==null || preference.wecomEnabled()==1);
            WecomNoticeBindingService.Binding binding=null;
            if(wecom && channel!=null) {
                var employees=recipients.lockVoucherEmployee(scope,candidate,channel);
                if(employees==null || employees.size()>2)throw inconsistent();
                if(employees.size()==1) {
                    var employee=employees.getFirst();
                    if(employee!=null && employee.employeeId()!=null && employee.employeeId()>0
                            && creator.equals(employee.userId()) && Integer.valueOf(1).equals(employee.status())
                            && Integer.valueOf(1).equals(employee.wxQualificationUnchanged()))
                        binding=channel.qualify(new VoucherEmployeeProof(candidate,channel,employee));
                }
            }
            NoticeRow saved=null;String target=NoticeReliableMapper.voucherReturnTarget(proof.voucherId());
            if(inApp) {
                if(notices.insert(scope,creator,eventKey,type,"凭证复核退回",NoticeReliableMapper.VOUCHER_RETURN_SUMMARY,target,
                        NoticeRowValues.encodeTime(LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai")),"通知生成时间"))!=1)throw inconsistent();
                var rows=notices.findForRecipientTypeEvent(scope,creator,eventKey,type);
                if(rows==null || rows.size()!=1)throw inconsistent();saved=checkedRecipientEvent(rows.getFirst(),creator,eventKey);
                if(!type.equals(saved.noticeType()))throw inconsistent();
            }
            String outcome=wecom && binding!=null?"QUEUED":wecom?"CHANNEL_UNPROVEN":inApp?"CREATED":"SKIPPED_PREFERENCE";
            String channelReason=wecom && binding==null?"CHANNEL_CONTEXT_UNPROVEN":null;
            var receipt = insertAndVerifyReceipt(scope, intent.intentId(), creator, eventKey, type,
                preference == null ? null : preference.changedAtIso(), saved == null ? null : saved.noticeId(), outcome, channelReason);
            if(binding!=null && reliableNotices.insertVoucherReturnTask(scope,proof,receipt.receiptId(),binding)!=1)throw inconsistent();
        }
    }
    PeriodEligibility voucherDeliveryEligible(NoticeInternalWriteScope scope,NoticeDeliveryService.Claim claim,
            NoticeRecipientMapper.RecipientFacts facts) {
        NoticeDeliveryService.Claim.requireVoucherSource(claim, scope);
        if (facts == null) throw inconsistent();
        return voucherEligible(new VoucherCandidate(scope,null,claim,facts));
    }
    private PeriodEligibility voucherEligible(VoucherCandidate candidate) {
        candidate.requireCurrent(candidate.scope);var facts=candidate.facts;
        if(!binary(facts.enabled()) || !binary(facts.deleted()) || !binary(facts.membershipEnabled()) || !binary(facts.membershipDeleted()))return PeriodEligibility.UNPROVEN;
        if(facts.enabled()!=1 || facts.deleted()!=0 || facts.membershipEnabled()!=1 || facts.membershipDeleted()!=0)return PeriodEligibility.INELIGIBLE;
        List<String> references;
        try{references=TenantUserFactsRow.parseStringArrayStrict(facts.roleCodes());}catch(IllegalArgumentException invalid){return PeriodEligibility.UNPROVEN;}
        if(references==null)return PeriodEligibility.UNPROVEN;
        var expected=new java.util.HashSet<>(references);var roles=recipients.lockVoucherRoles(candidate.scope,candidate);
        if(roles==null)throw inconsistent();var seenCodes=new java.util.HashSet<String>();var seenIds=new java.util.HashSet<Long>();
        var grants=new java.util.ArrayList<com.fms.auth.CurrentTenantEffectivePermissionsReader.RoleGrant>();
        for(var role:roles) {
            if(role==null || role.roleId()==null || role.roleId()<=0 || role.roleCode()==null || role.roleCode().length==0
                    || role.roleCode().length>256 || !binary(role.enabled()) || role.revision()==null || role.revision()<=0
                    || !("ALL".equals(role.dataScope()) || "SELF".equals(role.dataScope())))return PeriodEligibility.UNPROVEN;
            String code;try {code=java.nio.charset.StandardCharsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(role.roleCode())).toString();}
            catch(java.nio.charset.CharacterCodingException invalid){return PeriodEligibility.UNPROVEN;}
            List<String> permissions;try{permissions=TenantUserFactsRow.parseStringArrayStrict(role.permissions());}
            catch(IllegalArgumentException invalid){return PeriodEligibility.UNPROVEN;}
            if(permissions==null || !expected.contains(code) || !seenCodes.add(code) || !seenIds.add(role.roleId()))return PeriodEligibility.UNPROVEN;
            grants.add(new com.fms.auth.CurrentTenantEffectivePermissionsReader.RoleGrant(role.roleId(),code,role.enabled()==1,permissions,
                com.fms.role.DataScope.valueOf(role.dataScope()),role.revision()));
        }
        if(!seenCodes.equals(expected))return PeriodEligibility.UNPROVEN;
        var current=new com.fms.auth.CurrentTenantEffectivePermissionsReader.CurrentHomePermissions(candidate.scope.getTenantCode(),facts.userId(),grants);
        return current.forAction("voucher:view").isPresent()?PeriodEligibility.ELIGIBLE:PeriodEligibility.INELIGIBLE;
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class VoucherCandidate {
        private final NoticeInternalWriteScope scope;private final com.fms.voucher.VoucherService.VoucherReviewReturnProof proof;
        private final NoticeDeliveryService.Claim claim;private final NoticeRecipientMapper.RecipientFacts facts;
        private VoucherCandidate(NoticeInternalWriteScope scope,com.fms.voucher.VoucherService.VoucherReviewReturnProof proof,
                NoticeDeliveryService.Claim claim,NoticeRecipientMapper.RecipientFacts facts) {
            this.scope=scope;this.proof=proof;this.claim=claim;this.facts=facts;requireCurrent(scope);
        }
        public void requireCurrent(NoticeInternalWriteScope expected) {
            if(expected!=scope || facts==null || facts.userId()==null || facts.userId()<=0)throw inconsistent();
            if(proof!=null){requireSource(proof,scope);if(!Long.valueOf(facts.userId()).equals(proof.creatorUserId()))throw inconsistent();}
            else {
                NoticeDeliveryService.Claim.requireVoucherSource(claim, scope);
                if (claim.recipientUserId() != facts.userId()) throw inconsistent();
            }
        }
        public long getUserId(){requireCurrent(scope);return facts.userId();}
        public static VoucherCandidate requireForSql(VoucherCandidate candidate,NoticeInternalWriteScope scope) {
            if(candidate==null)throw inconsistent();candidate.requireCurrent(scope);return candidate;
        }
        public static com.fms.voucher.VoucherService.VoucherReviewReturnProof requireSource(
                com.fms.voucher.VoucherService.VoucherReviewReturnProof proof,NoticeInternalWriteScope scope) {
            if(proof==null || scope==null)throw inconsistent();proof.requireCurrent();
            if(scope.isPlatformIdentity() || scope.getPublishSource()!=NoticePublishSource.VOUCHER
                    || !Long.valueOf(proof.tenantId()).equals(scope.getTenantId()) || !proof.tenantCode().equals(scope.getTenantCode())
                    || proof.voucherId()<=0 || proof.submissionVersion()<0 || proof.actorUserId()<=0)throw inconsistent();return proof;
        }
        @Override public String toString(){return "凭证退回通知原接收候选";}
    }
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class VoucherEmployeeProof {
        private final VoucherCandidate candidate;private final WecomNoticeBindingService.CrossVoucherSnapshot snapshot;
        private final NoticeRecipientMapper.EmployeeBinding employee;
        private VoucherEmployeeProof(VoucherCandidate candidate,WecomNoticeBindingService.CrossVoucherSnapshot snapshot,
                NoticeRecipientMapper.EmployeeBinding employee) {this.candidate=candidate;this.snapshot=snapshot;this.employee=employee;requireSource(candidate.scope,snapshot);}
        public void requireSource(NoticeInternalWriteScope scope,WecomNoticeBindingService.CrossVoucherSnapshot expected) {
            candidate.requireCurrent(scope);
            if(snapshot!=expected || employee==null || employee.employeeId()==null || employee.employeeId()<=0
                    || !Long.valueOf(candidate.getUserId()).equals(employee.userId()) || !Integer.valueOf(1).equals(employee.status())
                    || !Integer.valueOf(1).equals(employee.wxQualificationUnchanged()))throw inconsistent();
        }
        public long userId(){requireSource(candidate.scope,snapshot);return employee.userId();}
        public long employeeId(){requireSource(candidate.scope,snapshot);return employee.employeeId();}
        public boolean wxQualificationUnchanged(){requireSource(candidate.scope,snapshot);return true;}
    }
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public Notice publishToCurrentMemberByUsername(NoticePublishIntent intent, String username,
        String eventKey, NoticeType type, String title, String content, String targetPath) {
        if (intent == null) throw new TenantLifecycleFenceException("通知发布来源意图缺失");
        intent.requireEventKey(eventKey);
        requireUsernameRecipientContent(intent.getPublishSource(), type, eventKey, title, content, targetPath);
        try (NoticeInternalWriteScope scope = routes.currentNoticeInternalWrite(intent, eventKey)) {
            return publishToCurrentMemberByUsername(scope, username, eventKey, type, title, content, targetPath);
        }
    }

    /** 密码提醒接收事实由专用调度候选及锁后的公共身份行签发。 */
    public Notice publishPasswordExpiration(PasswordExpirationReminderScheduler.TaskInvocation invocation) {
        if (invocation == null) throw new TenantLifecycleFenceException("密码提醒任务来源缺失");
        invocation.requireCurrentInvocation();
        if (transactionContexts == null || noticeTransaction == null) {
            throw new TenantLifecycleFenceException("密码提醒主事务边界不可用");
        }
        return transactionContexts.execute(noticeTransaction, status -> persistPasswordExpiration(invocation));
    }

    private Notice persistPasswordExpiration(PasswordExpirationReminderScheduler.TaskInvocation invocation) {
        invocation.requireCurrentInvocation();
        String candidateTenant = invocation.defaultTenantCode();
        if (candidateTenant != null && !candidateTenant.isBlank() && !"system".equalsIgnoreCase(candidateTenant)) {
            if (lifecycleWriteGuard == null) throw new TenantLifecycleFenceException("密码提醒企业锁不可用");
            try (var prepared = wecomBindings == null ? null : wecomBindings.prepare(invocation)) {
                lifecycleWriteGuard.lockForExclusiveEnabledTenant(candidateTenant);
                try (NoticeInternalWriteScope scope = routes.currentPasswordExpirationTenantNoticeWrite(
                        invocation, candidateTenant)) {
                    var preference = effectivePreference(scope, invocation.identityId(), NoticeType.PASSWORD_EXPIRING);
                    try (var application = prepared == null || !preference.wecomEnabled() ? null : prepared.open(scope)) {
                        List<NoticeRecipientMapper.EmployeeBinding> employees = application == null ? List.of()
                            : recipients.lockEmployeeBinding(scope, invocation.identityId(), application);
                        if (employees == null || employees.size() > 2) throw inconsistent();
                        var current = lockedPasswordSubject(invocation);
                        if (current == null) return null;
                        String eventKey = passwordEventKey(current);
                        WecomNoticeBindingService.Binding binding = null;
                        if (application != null && employees.size() == 1) {
                            var employee = employees.getFirst();
                            if (employee != null && employee.employeeId() != null && employee.employeeId() > 0
                                && employee.userId() != null && employee.userId() == invocation.identityId()
                                && Integer.valueOf(1).equals(employee.status())
                                && Integer.valueOf(1).equals(employee.wxQualificationUnchanged())) {
                                binding = application.qualify(new PasswordEmployeeProof(scope, invocation, employee, eventKey));
                            }
                        }
                        return persistPasswordNotice(scope, current.userId(), eventKey, current.passwordChangedAt(), binding, preference);
                    }
                }
            }
        }
        if (!invocation.platformNoticeCandidate()) return null;
        var current = lockedPasswordSubject(invocation);
        if (current == null || !isActivePlatformIdentity(current)) return null;
        try (NoticeInternalWriteScope scope = routes.currentPlatformPasswordNoticeWrite(invocation)) {
            if (scope.getIdentityId() != current.userId() || !scope.isPlatformIdentity()) {
                throw new TenantLifecycleFenceException("密码提醒平台身份来源不匹配");
            }
            return persistPasswordNotice(scope, current.userId(), passwordEventKey(current), current.passwordChangedAt(), null,
                effectivePreference(scope, current.userId(), NoticeType.PASSWORD_EXPIRING));
        }
    }

    private NoticeRecipientMapper.PasswordExpirationSubject lockedPasswordSubject(
            PasswordExpirationReminderScheduler.TaskInvocation invocation) {
        List<Long> locked = recipients.lockPasswordExpirationIdentity(invocation.identityId());
        if (locked == null || locked.size() != 1 || !Long.valueOf(invocation.identityId()).equals(locked.getFirst())) {
            throw new TenantLifecycleFenceException("密码提醒公共身份缺失或不唯一");
        }
        List<NoticeRecipientMapper.PasswordExpirationSubject> rows =
            recipients.findPasswordExpirationSubject(invocation.identityId());
        if (rows == null || rows.size() != 1) throw new TenantLifecycleFenceException("密码提醒公共身份资料缺失或不唯一");
        var current = rows.getFirst();
        if (!validPasswordSubject(current) || !invocation.matches(current)) {
            throw new TenantLifecycleFenceException("密码提醒公共身份事实已变化");
        }
        var expiresOn = PasswordExpirationReminderScheduler.expiryDate(current.passwordChangedAt());
        if (!expiresOn.minusDays(PasswordExpirationReminderScheduler.REMINDER_LEAD_DAYS).equals(invocation.runDate())) return null;
        return current;
    }

    private String passwordEventKey(NoticeRecipientMapper.PasswordExpirationSubject subject) {
        return PasswordExpirationReminderScheduler.eventKey(subject.userId(),
            PasswordExpirationReminderScheduler.expiryDate(subject.passwordChangedAt()));
    }

    public List<NoticeRecipientMapper.PasswordExpirationSubject> passwordExpirationSubjects() {
        List<NoticeRecipientMapper.PasswordExpirationSubject> rows = recipients.findPasswordExpirationSubjects();
        if (rows == null) throw new TenantLifecycleFenceException("密码提醒公共身份查询不可用");
        return List.copyOf(rows);
    }

    /** 只处理目录和生命周期注册仍一致的企业及真实有效的平台身份；未知归属保全。 */
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public int purgeReadBefore(NoticeRetentionScheduler.TaskInvocation invocation) {
        if (invocation == null) throw new TenantLifecycleFenceException("通知保留任务来源缺失");
        invocation.requireCurrentInvocation();
        LocalDateTime cutoff = invocation.cutoff();
        NoticeRowValues.required(cutoff, "通知保留截止时间");
        String cutoffIso = NoticeRowValues.encodeTime(cutoff, "通知保留截止时间");
        int purged = 0;
        for (NoticeTenantTarget target : routes.noticeRetentionTenantTargets(invocation)) {
            try (NoticeInternalWriteScope scope = routes.currentNoticeRetentionWrite(target, invocation)) {
                purged += purge(scope, cutoff, cutoffIso, null);
            }
        }
        for (var candidate : passwordExpirationSubjects()) {
            if (!isActivePlatformIdentity(candidate)) continue;
            List<Long> locked = recipients.lockPasswordExpirationIdentity(candidate.userId());
            if (locked == null || locked.size() != 1 || !candidate.userId().equals(locked.getFirst())) continue;
            List<NoticeRecipientMapper.PasswordExpirationSubject> currentRows =
                recipients.findPasswordExpirationSubject(candidate.userId());
            if (currentRows == null || currentRows.size() != 1 || !candidate.equals(currentRows.getFirst())
                || !isActivePlatformIdentity(currentRows.getFirst())) continue;
            try (NoticeInternalWriteScope scope = routes.currentPlatformNoticeRetentionWrite(
                invocation, candidate.userId())) {
                purged += purge(scope, cutoff, cutoffIso, candidate.userId());
            }
        }
        return purged;
    }

    public Notice publish(NoticeInternalWriteScope scope, long userId, String eventKey, NoticeType type,
        String title, String content, String targetPath) {
        if (scope == null) throw new TenantLifecycleFenceException("内部通知来源范围缺失");
        requirePublishIntent(scope.getPublishSource(), type, userId, eventKey, title, content, targetPath);
        if (scope.isPlatformIdentity() && (scope.getPublishSource() != NoticePublishSource.PASSWORD_EXPIRATION
            || scope.getIdentityId() != userId || type != NoticeType.PASSWORD_EXPIRING)) {
            throw new TenantLifecycleFenceException("平台通知来源超出密码提醒范围");
        }
        if (scope.isPlatformIdentity()) throw new TenantLifecycleFenceException("平台密码通知缺少原始改密事实");
        var lockedIdentity=recipients.lockPasswordExpirationIdentity(userId);
        if(lockedIdentity==null || lockedIdentity.size()!=1 || !Long.valueOf(userId).equals(lockedIdentity.getFirst()))throw inconsistent();
        requireRecipient(scope, userId, requiredRoles(scope.getPublishSource(), type));
        if(!channelPreference(scope,userId).inAppEnabled())return null;
        List<NoticePreferenceRow> preferenceRows = notices.findSavedPreference(scope, userId, type.name());
        if (preferenceRows == null || preferenceRows.size() > 1) throw inconsistent();
        if (!preferenceRows.isEmpty() && preferenceRows.getFirst().inAppEnabled() != 1) return null;
        NoticeReliableMapper.Receipt receipt = null;
        if (reliableNotices != null) {
            var receipts = reliableNotices.findReceipt(scope, userId, eventKey, type.name());
            if (receipts == null || receipts.size() > 1) throw inconsistent();
            if (!receipts.isEmpty()) receipt = checkedReceipt(receipts.getFirst(), userId, eventKey, type.name());
        }
        List<NoticeRow> existing = findPublishedNotice(scope, userId, eventKey, type);
        if (existing == null || existing.size() > 1) throw inconsistent();
        if (!existing.isEmpty()) {
            var original = checkedPublishedNotice(existing.getFirst(), userId, eventKey, type);
            if (receipt != null && !original.noticeId().equals(receipt.noticeId())) throw inconsistent();
            return original.toNotice(scope.getTenantCode());
        }
        // 展示内容清理后，仍以完整来源键的收据阻止重复发布。
        if (receipt != null) return null;
        LocalDateTime now = LocalDateTime.now();
        int inserted = notices.insert(scope, userId, eventKey, type.name(), title, content, targetPath,
            NoticeRowValues.encodeTime(now, "通知生成时间"));
        if (inserted != 1) throw inconsistent();
        List<NoticeRow> saved = findPublishedNotice(scope, userId, eventKey, type);
        if (saved == null || saved.size() != 1) throw inconsistent();
        return checkedPublishedNotice(saved.getFirst(), userId, eventKey, type).toNotice(scope.getTenantCode());
    }

    private List<NoticeRow> findPublishedNotice(NoticeInternalWriteScope scope, long userId, String eventKey, NoticeType type) {
        return reliableNotices == null ? notices.findForRecipientEvent(scope, userId, eventKey)
            : notices.findForRecipientTypeEvent(scope, userId, eventKey, type.name());
    }

    private NoticeRow checkedPublishedNotice(NoticeRow row, long userId, String eventKey, NoticeType type) {
        var checked = checkedRecipientEvent(row, userId, eventKey);
        if (!type.name().equals(checked.noticeType())) throw inconsistent();
        return checked;
    }

    private EffectiveNoticePreference effectivePreference(NoticeInternalWriteScope scope, long userId, NoticeType type) {
        List<NoticePreferenceRow> rows = notices.findSavedPreference(scope, userId, type.name());
        if (rows == null || rows.size() > 1) throw inconsistent();
        NoticePreferenceRow saved = rows.isEmpty() ? null : rows.getFirst();
        if (saved != null && (!binary(saved.inAppEnabled()) || !binary(saved.wecomEnabled()))) throw inconsistent();
        NoticeChannelPreference channels = channelPreference(scope, userId);
        return new EffectiveNoticePreference(
            channels.inAppEnabled() && (saved == null || saved.inAppEnabled() == 1),
            channels.wecomEnabled() && (saved == null ? NoticePreference.defaultWecomEnabled(type) : saved.wecomEnabled() == 1),
            saved == null ? null : saved.changedAtIso());
    }

    private record EffectiveNoticePreference(boolean inAppEnabled, boolean wecomEnabled, String typePreferenceRevision) { }

    /** 密码提醒以已锁定身份和真实改密事实作为同事务来源。 */
    private Notice persistPasswordNotice(NoticeInternalWriteScope scope, long userId, String eventKey,
        String passwordChangedAt, WecomNoticeBindingService.Binding binding, EffectiveNoticePreference preference) {
        NoticeType type = NoticeType.PASSWORD_EXPIRING;
        if (reliableNotices == null
            || scope.getPublishSource() != NoticePublishSource.PASSWORD_EXPIRATION
            || (scope.isPlatformIdentity() && scope.getIdentityId() != userId)
            || (!scope.isPlatformIdentity() && (scope.getTenantId() == null || scope.getTenantId() <= 0))
            || passwordChangedAt == null || passwordChangedAt.isBlank()) {
            throw new TenantLifecycleFenceException("密码通知来源事实不可用");
        }
        requirePublishIntent(scope.getPublishSource(), type, userId, eventKey,
            "密码即将过期", "您的登录密码将在 7 天后过期，请及时修改。", "/change-password");
        requireRecipient(scope, userId, List.of());
        List<NoticeReliableMapper.Receipt> receipts = reliableNotices.findReceipt(scope, userId, eventKey, type.name());
        if (receipts == null || receipts.size() > 1) throw inconsistent();
        List<NoticeRow> existing = notices.findForRecipientTypeEvent(scope, userId, eventKey, type.name());
        if (existing == null || existing.size() > 1) throw inconsistent();
        if (!receipts.isEmpty()) {
            NoticeReliableMapper.Receipt receipt = checkedReceipt(receipts.getFirst(), userId, eventKey, type.name());
            if (existing.isEmpty()) return null;
            NoticeRow row = checkedRecipientEvent(existing.getFirst(), userId, eventKey);
            if (!row.noticeType().equals(type.name()) || !row.noticeId().equals(receipt.noticeId())) throw inconsistent();
            return row.toNotice(scope.getTenantCode());
        }
        if (!existing.isEmpty()) throw inconsistent();

        boolean inAppEnabled = preference.inAppEnabled();
        boolean wecomEnabled = preference.wecomEnabled();
        long ownerId = scope.isPlatformIdentity() ? userId : scope.getTenantId();
        List<NoticeReliableMapper.Intent> intents = reliableNotices.findIntent(scope, eventKey, type.name(), ownerId);
        if (intents == null || intents.size() > 1) throw inconsistent();
        if (intents.isEmpty()) {
            if (reliableNotices.insertIntent(scope, eventKey, type.name(), ownerId,
                Long.toString(userId), passwordChangedAt) != 1) throw inconsistent();
            intents = reliableNotices.findIntent(scope, eventKey, type.name(), ownerId);
        }
        if (intents == null || intents.size() != 1) throw inconsistent();
        NoticeReliableMapper.Intent intent = intents.getFirst();
        if (intent == null || intent.intentId() == null || intent.intentId() <= 0
            || !Long.valueOf(ownerId).equals(intent.ownerId()) || !eventKey.equals(intent.eventKey())
            || !type.name().equals(intent.noticeType()) || !NoticePublishSource.PASSWORD_EXPIRATION.name().equals(intent.sourceCode())
            || !Long.toString(userId).equals(intent.sourceObjectRef()) || !passwordChangedAt.equals(intent.resultRevision())
            || !"SYSTEM".equals(intent.initiatorKind()) || intent.initiatorId()!=null) throw inconsistent();

        NoticeRow row = null;
        if (inAppEnabled) {
            if (notices.insert(scope, userId, eventKey, type.name(), "密码即将过期",
                "您的登录密码将在 7 天后过期，请及时修改。", "/change-password",
                NoticeRowValues.encodeTime(LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai")), "通知生成时间")) != 1) {
                throw inconsistent();
            }
            List<NoticeRow> inserted = notices.findForRecipientTypeEvent(scope, userId, eventKey, type.name());
            if (inserted == null || inserted.size() != 1) throw inconsistent();
            row = checkedRecipientEvent(inserted.getFirst(), userId, eventKey);
            if (!type.name().equals(row.noticeType())) throw inconsistent();
        }
        String outcome = wecomEnabled && binding != null ? "QUEUED"
            : wecomEnabled ? "CHANNEL_UNPROVEN" : inAppEnabled ? "CREATED" : "SKIPPED_PREFERENCE";
        String reason = wecomEnabled && binding == null ? "CHANNEL_CONTEXT_UNPROVEN" : null;
        var receipt = insertAndVerifyReceipt(scope, intent.intentId(), userId, eventKey, type.name(),
            preference.typePreferenceRevision(), row == null ? null : row.noticeId(), outcome, reason);
        if (wecomEnabled && binding != null
            && reliableNotices.insertPasswordChannelTask(scope, receipt.receiptId(), binding) != 1) throw inconsistent();
        return row == null ? null : row.toNotice(scope.getTenantCode());
    }

    private NoticeChannelPreference channelPreference(NoticeInternalWriteScope scope,long userId) {
        var rows=notices.findChannelPreference(scope,userId);
        if(rows==null || rows.size()>1)throw inconsistent();
        return rows.isEmpty()?NoticeChannelPreference.defaults():rows.getFirst().toPreference(userId);
    }
    private NoticeReliableMapper.Receipt checkedReceipt(NoticeReliableMapper.Receipt receipt, long userId,
        String eventKey, String noticeType) {
        if (receipt == null || receipt.receiptId() == null || receipt.receiptId() <= 0
            || receipt.intentId() == null || receipt.intentId() <= 0
            || !Long.valueOf(userId).equals(receipt.recipientUserId()) || !eventKey.equals(receipt.eventKey())
            || !noticeType.equals(receipt.noticeType()) || receipt.outcome() == null || receipt.outcome().isBlank()) {
            throw inconsistent();
        }
        return receipt;
    }

    private NoticeRow checkedRecipientEvent(NoticeRow row, long userId, String eventKey) {
        if (row == null || row.noticeId() == null || row.noticeId() <= 0
            || !Long.valueOf(userId).equals(row.userId()) || !eventKey.equals(row.eventKey())) {
            throw inconsistent();
        }
        return row;
    }

    /** 按当前公共成员关系和企业资料投影筛选既有角色，不读取旧认证缓存作为收件人来源。 */
    public int publishToCurrentMembers(NoticeInternalWriteScope scope, String eventKey, NoticeType type,
        String title, String content, String targetPath) {
        if (scope == null || scope.isPlatformIdentity()) {
            throw new TenantLifecycleFenceException("企业成员通知来源范围缺失");
        }
        requireCurrentMemberContent(scope.getPublishSource(), type, eventKey, title, content, targetPath);
        List<NoticeRecipientMapper.RecipientFacts> rows = recipients.findAllMemberFacts(scope);
        if (rows == null) throw inconsistent();
        Set<Long> seen = new HashSet<>();
        List<String> requiredRoles = requiredRoles(scope.getPublishSource(), type);
        int published = 0;
        for (var facts : rows) {
            if (facts == null || facts.userId() == null || facts.userId() <= 0 || !seen.add(facts.userId())) {
                throw inconsistent();
            }
            if (!Integer.valueOf(1).equals(facts.enabled()) || !Integer.valueOf(0).equals(facts.deleted())
                || !Integer.valueOf(1).equals(facts.membershipEnabled())
                || !Integer.valueOf(0).equals(facts.membershipDeleted())) continue;
            List<String> roleCodes = TenantUserFactsRow.parseStringArrayStrict(facts.roleCodes());
            if (roleCodes == null || (!requiredRoles.isEmpty()
                && requiredRoles.stream().noneMatch(roleCodes::contains))) continue;
            if (publish(scope, facts.userId(), eventKey, type, title, content, targetPath) != null) published++;
        }
        return published;
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class PeriodEmployeeProof {
        private final PeriodCandidate candidate;private final WecomNoticeBindingService.PeriodSnapshot snapshot;
        private final NoticeRecipientMapper.EmployeeBinding employee;
        private PeriodEmployeeProof(PeriodCandidate candidate,WecomNoticeBindingService.PeriodSnapshot snapshot,
                NoticeRecipientMapper.EmployeeBinding employee) {
            this.candidate=candidate;this.snapshot=snapshot;this.employee=employee;requireSource(candidate.scope,snapshot);
        }
        public void requireSource(NoticeInternalWriteScope scope,WecomNoticeBindingService.PeriodSnapshot expected) {
            candidate.requireCurrent(scope);
            if(snapshot!=expected || employee==null || employee.employeeId()==null || employee.employeeId()<=0
                    || !Long.valueOf(candidate.getUserId()).equals(employee.userId())
                    || !Integer.valueOf(1).equals(employee.status()) || !Integer.valueOf(1).equals(employee.wxQualificationUnchanged()))throw inconsistent();
        }
        public long userId(){requireSource(candidate.scope,snapshot);return employee.userId();}
        public long employeeId(){requireSource(candidate.scope,snapshot);return employee.employeeId();}
        public boolean wxQualificationUnchanged(){requireSource(candidate.scope,snapshot);return true;}
        @Override public String toString(){return "结账通知原员工绑定事实";}
    }

    /** 按凭证保存的真实创建人别名查当前成员资料；不以全局认证缓存决定收件人。 */
    public Notice publishToCurrentMemberByUsername(NoticeInternalWriteScope scope, String username,
        String eventKey, NoticeType type, String title, String content, String targetPath) {
        if (scope == null || scope.isPlatformIdentity() || username == null || username.isBlank()) {
            throw new TenantLifecycleFenceException("凭证创建人通知来源或身份缺失");
        }
        requireUsernameRecipientContent(scope.getPublishSource(), type, eventKey, title, content, targetPath);
        List<NoticeRecipientMapper.RecipientFacts> rows = recipients.findMemberFactsByUsername(scope, username);
        if (rows == null) throw inconsistent();
        if (rows.isEmpty()) return null;
        if (rows.size() != 1) throw inconsistent();
        var facts = rows.getFirst();
        if (facts == null || facts.userId() == null || facts.userId() <= 0
            || !Integer.valueOf(1).equals(facts.enabled()) || !Integer.valueOf(0).equals(facts.deleted())
            || !Integer.valueOf(1).equals(facts.membershipEnabled())
            || !Integer.valueOf(0).equals(facts.membershipDeleted())) return null;
        return publish(scope, facts.userId(), eventKey, type, title, content, targetPath);
    }

    private void requireRecipient(NoticeInternalWriteScope scope, long userId, List<String> roles) {
        if (scope.isPlatformIdentity()) {
            if (userId != scope.getIdentityId()) throw new TenantLifecycleFenceException("平台通知接收人不匹配");
            return;
        }
        List<NoticeRecipientMapper.RecipientFacts> rows = recipients.findMemberFacts(scope, userId);
        if (rows == null || rows.size() != 1) throw new TenantLifecycleFenceException("通知接收人企业身份缺失或不唯一");
        var facts = rows.getFirst();
        if (facts == null || facts.userId() == null || facts.userId() != userId
            || !Integer.valueOf(1).equals(facts.enabled()) || !Integer.valueOf(0).equals(facts.deleted())
            || !Integer.valueOf(1).equals(facts.membershipEnabled())
            || !Integer.valueOf(0).equals(facts.membershipDeleted())) {
            throw new TenantLifecycleFenceException("通知接收人当前企业身份不可用");
        }
        List<String> roleCodes = TenantUserFactsRow.parseStringArrayStrict(facts.roleCodes());
        if (roleCodes == null || (!roles.isEmpty() && roles.stream().noneMatch(roleCodes::contains))) {
            throw new TenantLifecycleFenceException("通知接收人不符合原角色范围");
        }
    }

    private int purge(NoticeInternalWriteScope scope, LocalDateTime cutoff, String cutoffIso, Long onlyUserId) {
        List<NoticeInternalMapper.NoticeRetentionRow> rows = notices.findExpiredReadRows(scope, cutoffIso);
        if (rows == null) throw inconsistent();
        int deleted = 0;
        Set<Long> seen = new HashSet<>();
        for (var row : rows) {
            if (row == null || row.noticeId() == null || row.noticeId() <= 0 || row.userId() == null
                || row.userId() <= 0 || !Integer.valueOf(1).equals(row.isRead()) || !seen.add(row.noticeId())) {
                throw inconsistent();
            }
            if (onlyUserId != null && row.userId().longValue() != onlyUserId.longValue()) continue;
            LocalDateTime readAt;
            try {
                readAt = NoticeRowValues.time(row.readAtIso(), "已读时间", false);
            } catch (IllegalArgumentException invalidTime) {
                continue;
            }
            if (!readAt.isBefore(cutoff)) continue;
            requireRetentionReceipt(scope, row.userId(), row.noticeId());
            int changed = notices.deleteExpiredReadRow(scope, row.noticeId(), row.userId(), row.readAtIso(), cutoffIso);
            if (changed != 1) throw inconsistent();
            deleted++;
        }
        return deleted;
    }

    private void requireRetentionReceipt(NoticeInternalWriteScope scope, long userId, long noticeId) {
        if (reliableNotices == null) throw inconsistent();
        List<NoticeReliableMapper.Receipt> linked = reliableNotices.findReceiptForNotice(scope, userId, noticeId);
        if (linked == null || linked.size() != 1) throw inconsistent();
        NoticeReliableMapper.Receipt receipt = linked.getFirst();
        if (receipt == null || receipt.eventKey() == null || receipt.eventKey().isBlank()
            || receipt.noticeType() == null || receipt.noticeType().isBlank()) throw inconsistent();
        try {
            NoticeType.valueOf(receipt.noticeType());
        } catch (IllegalArgumentException invalid) {
            throw inconsistent();
        }
        checkedReceipt(receipt, userId, receipt.eventKey(), receipt.noticeType());
        if (!Long.valueOf(noticeId).equals(receipt.noticeId())) throw inconsistent();
        List<NoticeReliableMapper.Receipt> duplicates = reliableNotices.findReceipt(
            scope, userId, receipt.eventKey(), receipt.noticeType());
        if (duplicates == null || duplicates.size() != 1
            || !receipt.receiptId().equals(duplicates.getFirst().receiptId())) throw inconsistent();
        List<NoticeRow> original = notices.findForRecipientTypeEvent(
            scope, userId, receipt.eventKey(), receipt.noticeType());
        if (original == null || original.size() != 1 || !Long.valueOf(noticeId).equals(original.getFirst().noticeId())) {
            throw inconsistent();
        }
    }

    private boolean validPasswordSubject(NoticeRecipientMapper.PasswordExpirationSubject subject) {
        return subject != null && Integer.valueOf(1).equals(subject.verified())
            && subject.userId() != null && subject.userId() > 0
            && (subject.profileUserId() == null || subject.profileUserId().equals(subject.userId()))
            && (subject.profileEnabled() == null || Integer.valueOf(1).equals(subject.profileEnabled())
                || Integer.valueOf(0).equals(subject.profileEnabled()))
            && (subject.profileDeleted() == null || Integer.valueOf(1).equals(subject.profileDeleted())
                || Integer.valueOf(0).equals(subject.profileDeleted()));
    }

    private boolean isActivePlatformIdentity(NoticeRecipientMapper.PasswordExpirationSubject subject) {
        return validPasswordSubject(subject) && subject.userId().equals(subject.profileUserId())
            && Integer.valueOf(1).equals(subject.profileEnabled())
            && Integer.valueOf(0).equals(subject.profileDeleted());
    }

    private void requirePublishIntent(NoticePublishSource source, NoticeType type, long userId,
        String eventKey, String title, String content, String targetPath) {
        if (userId <= 0) {
            throw new TenantLifecycleFenceException("站内通知发布来源或类型超出已确认范围");
        }
        requirePublishContent(source, type, eventKey, title, content, targetPath);
    }

    private void requirePublishContent(NoticePublishSource source, NoticeType type, String eventKey,
        String title, String content, String targetPath) {
        if (source == null || type == null || eventKey == null || eventKey.isBlank()
            || source == NoticePublishSource.RETENTION || !sourceAllows(source, type)) {
            throw new TenantLifecycleFenceException("站内通知发布来源或类型超出已确认范围");
        }
        NoticeRowValues.text(eventKey, "业务事件键", false);
        NoticeRowValues.text(title, "通知标题", true);
        NoticeRowValues.text(content, "通知正文", true);
        NoticeRowValues.text(targetPath, "通知目标", true);
    }

    private void requireCurrentMemberContent(NoticePublishSource source, NoticeType type, String eventKey,
        String title, String content, String targetPath) {
        if (!sourceAllowsCurrentMembers(source, type)) {
            throw new TenantLifecycleFenceException("通知来源不允许向当前成员组播");
        }
        requirePublishContent(source, type, eventKey, title, content, targetPath);
    }

    private void requireUsernameRecipientContent(NoticePublishSource source, NoticeType type, String eventKey,
        String title, String content, String targetPath) {
        if (source != NoticePublishSource.VOUCHER
            || (type != NoticeType.VOUCHER_REVIEW_RETURNED && type != NoticeType.VOUCHER_POSTED)) {
            throw new TenantLifecycleFenceException("通知来源不允许按凭证创建人发布");
        }
        requirePublishContent(source, type, eventKey, title, content, targetPath);
    }

    private boolean sourceAllowsCurrentMembers(NoticePublishSource source, NoticeType type) {
        if (source == null || type == null) return false;
        return switch (source) {
            case VOUCHER -> type == NoticeType.VOUCHER_PENDING_REVIEW;
            case PERIOD_CLOSED -> type == NoticeType.CLOSING_COMPLETED || type == NoticeType.AGED_ASSET_REMINDER;
            case PERIOD_CLOSE_FAILED -> type == NoticeType.CLOSING_FAILED;
            case FORMAL_REPORTS -> type == NoticeType.REPORT_PENDING_REVIEW;
            case TENANT_INITIALIZATION -> type == NoticeType.TENANT_INITIALIZATION_COMPLETED;
            case CLOSING_REMINDER -> type == NoticeType.CLOSING_REMINDER;
            case DEPRECIATION_PENDING -> type == NoticeType.DEPRECIATION_PENDING;
            case EXTERNAL_DOCUMENT -> type == NoticeType.EXTERNAL_CODE_PENDING_MAPPING;
            case EXTERNAL_OUTBOX -> type == NoticeType.VOUCHER_PENDING_REVIEW
                || type == NoticeType.EXTERNAL_CODE_PENDING_MAPPING;
            case CROSS_AUTHORIZATION, PASSWORD_EXPIRATION, WECOM_BINDING_REVIEW, RETENTION, DELIVERY_RECOVERY -> false;
        };
    }

    private boolean sourceAllows(NoticePublishSource source, NoticeType type) {
        return switch (source) {
            case VOUCHER -> Set.of(NoticeType.VOUCHER_PENDING_REVIEW,
                NoticeType.VOUCHER_REVIEW_RETURNED, NoticeType.VOUCHER_POSTED).contains(type);
            case CROSS_AUTHORIZATION -> Set.of(NoticeType.CROSS_AUTHORIZATION_EXPIRED,
                NoticeType.CROSS_AUTHORIZATION_REVOKED).contains(type);
            case PERIOD_CLOSED -> Set.of(NoticeType.CLOSING_COMPLETED, NoticeType.AGED_ASSET_REMINDER).contains(type);
            case PERIOD_CLOSE_FAILED -> type == NoticeType.CLOSING_FAILED;
            case FORMAL_REPORTS -> type == NoticeType.REPORT_PENDING_REVIEW;
            case TENANT_INITIALIZATION -> type == NoticeType.TENANT_INITIALIZATION_COMPLETED;
            case CLOSING_REMINDER -> type == NoticeType.CLOSING_REMINDER;
            case DEPRECIATION_PENDING -> type == NoticeType.DEPRECIATION_PENDING;
            case PASSWORD_EXPIRATION -> type == NoticeType.PASSWORD_EXPIRING;
            case EXTERNAL_DOCUMENT -> Set.of(NoticeType.EXTERNAL_CODE_PENDING_MAPPING,
                NoticeType.EXTERNAL_VOUCHER_CHANGED).contains(type);
            case EXTERNAL_OUTBOX -> Set.of(NoticeType.VOUCHER_PENDING_REVIEW,
                NoticeType.EXTERNAL_CODE_PENDING_MAPPING).contains(type);
            case WECOM_BINDING_REVIEW, RETENTION, DELIVERY_RECOVERY -> false;
        };
    }

    private List<String> requiredRoles(NoticePublishSource source, NoticeType type) {
        if (source == NoticePublishSource.EXTERNAL_OUTBOX && type == NoticeType.VOUCHER_PENDING_REVIEW) {
            return List.of("finance_manager", "company_admin");
        }
        return switch (type) {
            case VOUCHER_PENDING_REVIEW, CLOSING_COMPLETED, CLOSING_REMINDER,
                EXTERNAL_CODE_PENDING_MAPPING -> List.of("finance_manager", "finance_staff");
            case AGED_ASSET_REMINDER, REPORT_PENDING_REVIEW, CLOSING_FAILED,
                EXTERNAL_VOUCHER_CHANGED -> List.of("finance_manager");
            case CROSS_AUTHORIZATION_EXPIRED, CROSS_AUTHORIZATION_REVOKED,
                TENANT_INITIALIZATION_COMPLETED -> List.of("company_admin");
            case DEPRECIATION_PENDING -> List.of("finance_staff");
            case VOUCHER_REVIEW_RETURNED, VOUCHER_POSTED, PASSWORD_EXPIRING -> List.of();
            default -> throw new TenantLifecycleFenceException("通知需要真实来源及当前对象资格");
        };
    }

    /** 仅由锁后的当前员工行和原密码提醒构成；不可从请求构造或脱离事务使用。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class PasswordEmployeeProof {
        private final NoticeInternalWriteScope scope;
        private final PasswordExpirationReminderScheduler.TaskInvocation invocation;
        private final long employeeId;
        private final long userId;
        private final boolean wxQualificationUnchanged;
        private final String eventKey;

        private PasswordEmployeeProof(NoticeInternalWriteScope scope,
                PasswordExpirationReminderScheduler.TaskInvocation invocation,
                NoticeRecipientMapper.EmployeeBinding row, String eventKey) {
            if (scope == null || invocation == null || row == null || row.employeeId() == null || row.employeeId() <= 0
                || row.userId() == null || row.userId() != invocation.identityId()
                || !Integer.valueOf(1).equals(row.status()) || !Integer.valueOf(1).equals(row.wxQualificationUnchanged())
                || eventKey == null || eventKey.isBlank()) {
                throw new TenantLifecycleFenceException("通知员工绑定不可核");
            }
            this.scope = scope;
            this.invocation = invocation;
            this.employeeId = row.employeeId();
            this.userId = row.userId();
            this.wxQualificationUnchanged = row.wxQualificationUnchanged() == 1;
            this.eventKey = eventKey;
            requireSource(scope, invocation);
        }

        public void requireSource(NoticeInternalWriteScope expected,
                PasswordExpirationReminderScheduler.TaskInvocation expectedInvocation) {
            invocation.requireCurrentInvocation();
            if (scope != expected || invocation != expectedInvocation || scope.isPlatformIdentity()
                || scope.getPublishSource() != NoticePublishSource.PASSWORD_EXPIRATION
                || !java.util.Objects.equals(scope.getTenantCode(), invocation.defaultTenantCode())) {
                throw new TenantLifecycleFenceException("通知员工绑定来源已失效");
            }
        }

        public long employeeId() { requireSource(scope, invocation); return employeeId; }
        public long userId() { requireSource(scope, invocation); return userId; }
        public boolean wxQualificationUnchanged() { requireSource(scope, invocation); return wxQualificationUnchanged; }
        public String eventKey() { requireSource(scope, invocation); return eventKey; }
        @Override public String toString() { return "密码提醒员工绑定证明"; }
    }

    private static IllegalStateException inconsistent() {
        return new IllegalStateException("内部通知持久化结果不一致");
    }
}
