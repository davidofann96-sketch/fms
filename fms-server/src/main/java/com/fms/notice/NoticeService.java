package com.fms.notice;

import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantTableRouteService.NoticeInternalWriteScope;
import com.fms.tenant.TenantTableRouteService.NoticePublishIntent;
import java.time.LocalDateTime;
import java.time.LocalDate;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class NoticeService {
    private final NoticeRepository repository;
    private final NoticePreferenceRepository preferenceRepository;
    private final NoticeOwnPersistenceService ownPersistenceService;
    private final NoticeInternalPersistenceService internalPersistenceService;

    /** 显式隔离夹具；生产装配使用下面的强制持久化服务构造器。 */
    public NoticeService(NoticeRepository repository) {
        this(repository, new InMemoryNoticePreferenceRepository());
    }

    NoticeService(NoticeRepository repository, NoticePreferenceRepository preferenceRepository) {
        this.repository = repository;
        this.preferenceRepository = preferenceRepository;
        this.ownPersistenceService = null;
        this.internalPersistenceService = null;
    }

    @Autowired
    public NoticeService(NoticeOwnPersistenceService ownPersistenceService,
        NoticeInternalPersistenceService internalPersistenceService) {
        this.repository = null;
        this.preferenceRepository = null;
        this.ownPersistenceService = java.util.Objects.requireNonNull(ownPersistenceService);
        this.internalPersistenceService = java.util.Objects.requireNonNull(internalPersistenceService);
    }

    /** 仅供业务事件调用；同一接收人和同一业务事件只能生成一条通知。 */
    public Notice publish(
        String tenantCode, long userId, String eventKey, NoticeType type, String title, String content, String targetPath
    ) {
        if (internalPersistenceService != null) {
            throw new IllegalStateException("通知发布必须携带已确认的内部来源");
        }
        if (eventKey == null || eventKey.isBlank()) {
            throw new BusinessException(4701, "通知事件标识不能为空", HttpStatus.BAD_REQUEST);
        }
        if (!inAppEnabled(tenantCode, userId, type)) {
            return null;
        }
        return repository.findByUserAndEventKey(tenantCode, userId, eventKey).orElseGet(() -> repository.save(new Notice(
            repository.nextId(), tenantCode, userId, eventKey, type, title, content, targetPath,
            false, null, false, null, LocalDateTime.now()
        )));
    }

    /** 来源必须是从真实业务范围签发的不可伪造意图。 */
    public Notice publish(NoticePublishIntent intent, long userId,
        String eventKey, NoticeType type, String title, String content, String targetPath) {
        if (internalPersistenceService == null) {
            throw new IllegalStateException("隔离通知夹具不能签发生产来源意图");
        }
        return internalPersistenceService.publish(intent, userId, eventKey, type, title, content, targetPath);
    }

    public Notice publishCrossAuthorizationNotice(
        com.fms.crossauth.CrossTenantAuthorizationService.NoticeInvocation invocation, long userId,
        String eventKey, NoticeType type, String title, String content, String targetPath) {
        if (internalPersistenceService == null) throw new IllegalStateException("通知内部发布服务未装配");
        return internalPersistenceService.publishCrossAuthorizationNotice(
            invocation, userId, eventKey, type, title, content, targetPath);
    }

    public void prepareCrossAuthorizationClosureQualification(com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction,
            org.mybatis.spring.SqlSessionTemplate sessions, long sourceTenantId, long targetTenantId) {
        if (internalPersistenceService == null) throw new IllegalStateException("通知内部发布服务未装配");
        internalPersistenceService.prepareCrossAuthorizationClosureQualification(transaction, sessions, sourceTenantId, targetTenantId);
    }

    public void persistCrossAuthorizationClosure(com.fms.crossauth.CrossTenantAuthorizationService.NoticeInvocation invocation) {
        if (internalPersistenceService == null) throw new IllegalStateException("通知内部发布服务未装配");
        internalPersistenceService.persistCrossAuthorizationClosure(invocation);
    }

    public void persistTenantInitializationCompleted(NoticeInternalWriteScope scope, String operationId, long actorId) {
        if (internalPersistenceService == null) throw new IllegalStateException("通知内部发布服务未装配");
        internalPersistenceService.persistTenantInitializationCompleted(scope, operationId, actorId);
    }

    public boolean hasCrossAuthorizationClosure(com.fms.crossauth.CrossTenantAuthorizationService.NoticeInvocation invocation) {
        if (internalPersistenceService == null) throw new IllegalStateException("通知内部发布服务未装配");
        return internalPersistenceService.hasCrossAuthorizationClosure(invocation);
    }

    public void publishWecomBindingPendingReview(com.fms.wecom.WecomManualReview.PendingResult proof) {
        if (internalPersistenceService == null) throw new IllegalStateException("通知内部发布服务未装配");
        internalPersistenceService.publishWecomBindingPendingReview(proof);
    }

    public int publishExternalOutboxNotice(
        com.fms.external.ExternalOutboxDispatcher.NoticeInvocation invocation, NoticeType type,
        String title, String content, String targetPath) {
        if (internalPersistenceService == null) throw new IllegalStateException("通知内部发布服务未装配");
        return internalPersistenceService.publishExternalOutboxNotice(invocation, type, title, content, targetPath);
    }

    public int publishToCurrentMembers(NoticePublishIntent intent, String eventKey, NoticeType type,
        String title, String content, String targetPath) {
        if (internalPersistenceService == null) throw new IllegalStateException("通知内部发布服务未装配");
        if (type == NoticeType.CLOSING_REMINDER || type == NoticeType.DEPRECIATION_PENDING) {
            return internalPersistenceService.publishMonthlyReminder(intent, eventKey, NoticeClosure.of(type.name()));
        }
        return internalPersistenceService.publishToCurrentMembers(intent, eventKey, type, title, content, targetPath);
    }

    public void publishVoucherNotice(com.fms.voucher.VoucherService.VoucherNoticeProof proof) {
        if (internalPersistenceService == null) throw new IllegalStateException("通知内部发布服务未装配");
        internalPersistenceService.publishVoucherNotice(proof);
    }

    public Notice publishToCurrentMemberByUsername(NoticePublishIntent intent, String username,
        String eventKey, NoticeType type, String title, String content, String targetPath) {
        if (internalPersistenceService == null) throw new IllegalStateException("通知内部发布服务未装配");
        return internalPersistenceService.publishToCurrentMemberByUsername(
            intent, username, eventKey, type, title, content, targetPath
        );
    }

    /** 内部来源已由可信父范围签发；租户字符串和公开通知类型枚举不创建写权限。 */
    public Notice publish(NoticeInternalWriteScope scope, long userId, String eventKey, NoticeType type,
        String title, String content, String targetPath) {
        if (internalPersistenceService == null) throw new IllegalStateException("通知内部发布服务未装配");
        return internalPersistenceService.publish(scope, userId, eventKey, type, title, content, targetPath);
    }

    public int publishToCurrentMembers(NoticeInternalWriteScope scope, String eventKey, NoticeType type,
        String title, String content, String targetPath) {
        if (internalPersistenceService == null) throw new IllegalStateException("通知内部发布服务未装配");
        return internalPersistenceService.publishToCurrentMembers(scope, eventKey, type, title, content, targetPath);
    }

    public Notice publishToCurrentMemberByUsername(NoticeInternalWriteScope scope, String username,
        String eventKey, NoticeType type, String title, String content, String targetPath) {
        if (internalPersistenceService == null) throw new IllegalStateException("通知内部发布服务未装配");
        return internalPersistenceService.publishToCurrentMemberByUsername(
            scope, username, eventKey, type, title, content, targetPath
        );
    }

    public List<Notice> listForUser(String tenantCode, long userId, boolean unreadOnly) {
        if (ownPersistenceService != null) return ownPersistenceService.listForUser(tenantCode, userId, unreadOnly);
        return repository.findByUser(tenantCode, userId, unreadOnly);
    }

    public List<Notice> listForUser(String tenantCode, long userId, boolean unreadOnly, NoticeType type) {
        if (ownPersistenceService != null) {
            return ownPersistenceService.listForUser(tenantCode, userId, unreadOnly, type);
        }
        return repository.findByUser(tenantCode, userId, unreadOnly).stream()
            .filter(item -> type == null || item.type() == type)
            .toList();
    }

    /** 通知中心专用分页；每页固定 20 条，筛选必须在分页前完成。 */
    public NoticePage pageForUser(
        String tenantCode, long userId, int page, boolean unreadOnly, Boolean read, NoticeType type,
        LocalDate fromDate, LocalDate toDate
    ) {
        if (ownPersistenceService != null) {
            return ownPersistenceService.pageForUser(tenantCode, userId, page, unreadOnly, read, type, fromDate, toDate);
        }
        int normalizedPage = Math.max(page, 1);
        List<Notice> filtered = repository.findByUser(tenantCode, userId, unreadOnly).stream()
            .filter(item -> type == null || item.type() == type)
            .filter(item -> read == null || item.read() == read)
            .filter(item -> fromDate == null || !item.createdAt().toLocalDate().isBefore(fromDate))
            .filter(item -> toDate == null || !item.createdAt().toLocalDate().isAfter(toDate))
            .toList();
        int fromIndex = Math.min((normalizedPage - 1) * 20, filtered.size());
        int toIndex = Math.min(fromIndex + 20, filtered.size());
        return new NoticePage(normalizedPage, 20, filtered.size(), filtered.subList(fromIndex, toIndex));
    }

    public NoticeDetail detail(String tenantCode, long userId, long noticeId) {
        if (ownPersistenceService != null) return ownPersistenceService.detail(tenantCode, userId, noticeId);
        return NoticeDetail.from(ownedNotice(tenantCode, userId, noticeId), null, null);
    }

    public long unreadCount(String tenantCode, long userId) {
        if (ownPersistenceService != null) return ownPersistenceService.unreadCount(tenantCode, userId);
        return repository.findByUser(tenantCode, userId, true).size();
    }

    public Notice markRead(String tenantCode, long userId, long noticeId) {
        if (ownPersistenceService != null) return ownPersistenceService.markRead(tenantCode, userId, noticeId);
        Notice notice = ownedNotice(tenantCode, userId, noticeId);
        return repository.save(notice.markRead(LocalDateTime.now()));
    }

    /** 通知中心“全部已读”仅处理当前用户尚未阅读的站内通知。 */
    public void markAllRead(String tenantCode, long userId) {
        if (ownPersistenceService != null) {
            ownPersistenceService.markAllRead(tenantCode, userId);
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        repository.findByUser(tenantCode, userId, true).forEach(notice -> repository.save(notice.markRead(now)));
    }

    public void delete(String tenantCode, long userId, long noticeId) {
        if (ownPersistenceService != null) {
            ownPersistenceService.delete(tenantCode, userId, noticeId);
            return;
        }
        Notice notice = ownedNotice(tenantCode, userId, noticeId);
        repository.save(notice.markDeleted(LocalDateTime.now()));
    }

    public int deleteBatch(String tenantCode, long userId, List<Long> noticeIds) {
        if (ownPersistenceService != null) return ownPersistenceService.deleteBatch(tenantCode, userId, noticeIds);
        List<Notice> notices = noticeIds.stream().distinct()
            .map(noticeId -> ownedNotice(tenantCode, userId, noticeId))
            .toList();
        LocalDateTime now = LocalDateTime.now();
        notices.forEach(notice -> repository.save(notice.markDeleted(now)));
        return notices.size();
    }

    /** 生产保留入口只接受固定调度器证明；隔离夹具才允许按裸截止时间验证旧内存语义。 */
    public int purgeReadBefore(NoticeRetentionScheduler.TaskInvocation invocation) {
        if (invocation == null) throw new IllegalArgumentException("通知保留任务来源缺失");
        invocation.requireCurrentInvocation();
        if (internalPersistenceService != null) return internalPersistenceService.purgeReadBefore(invocation);
        if (repository == null || !invocation.isLegacyFixture()) {
            throw new IllegalStateException("生产通知保留必须使用固定表持久化服务");
        }
        return purgeLegacyReadBefore(invocation.cutoff());
    }

    int purgeReadBefore(LocalDateTime cutoff) {
        if (repository == null || internalPersistenceService != null) {
            throw new IllegalStateException("裸通知保留截止时间仅供隔离夹具使用");
        }
        return purgeLegacyReadBefore(cutoff);
    }

    private int purgeLegacyReadBefore(LocalDateTime cutoff) {
        NoticeRowValues.required(cutoff, "通知保留截止时间");
        return repository.findAll().stream()
            .filter(Notice::read)
            .filter(notice -> notice.readAt() != null && notice.readAt().isBefore(cutoff))
            .mapToInt(notice -> repository.deleteById(notice.id()) ? 1 : 0)
            .sum();
    }

    public void setInAppPreference(String tenantCode, long userId, NoticeType type, boolean enabled) {
        if (ownPersistenceService != null) {
            ownPersistenceService.setInAppPreference(tenantCode, userId, type, enabled);
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        NoticePreference current = preferenceRepository.find(tenantCode, userId, type)
            .orElse(NoticePreference.defaults(tenantCode, userId, type, now));
        preferenceRepository.save(current.withInAppEnabled(enabled, now));
    }

    public NoticePreference setPreference(
        String tenantCode, long userId, NoticeType type, boolean inAppEnabled, boolean wecomEnabled
    ) {
        if (ownPersistenceService != null) {
            return ownPersistenceService.setPreference(tenantCode, userId, type, inAppEnabled, wecomEnabled);
        }
        LocalDateTime now = LocalDateTime.now();
        NoticePreference current = preferenceRepository.find(tenantCode, userId, type)
            .orElse(NoticePreference.defaults(tenantCode, userId, type, now));
        return preferenceRepository.save(current.withChannels(inAppEnabled, wecomEnabled, now));
    }

    public void publishCrossVoucherReviewReturned(com.fms.voucher.VoucherService.VoucherReviewReturnProof proof,
            com.fms.wecom.WecomNoticeBindingService.CrossVoucherPrepared prepared) {
        if(internalPersistenceService==null)throw new IllegalStateException("凭证通知持久化未配置");
        internalPersistenceService.persistCrossVoucherReturn(proof,prepared);
    }
    public NoticeChannelPreference channelPreference(String tenantCode,long userId) {
        if(ownPersistenceService==null)throw new IllegalStateException("本人渠道偏好持久化未配置");
        return ownPersistenceService.channelPreference(tenantCode,userId);
    }
    public NoticeChannelPreference setChannelPreference(String tenantCode,long userId,boolean inApp,boolean wecom) {
        if(ownPersistenceService==null)throw new IllegalStateException("本人渠道偏好持久化未配置");
        return ownPersistenceService.setChannelPreference(tenantCode,userId,inApp,wecom);
    }
    public List<NoticePreference> listPreferences(String tenantCode, long userId) {
        if (ownPersistenceService != null) return ownPersistenceService.listPreferences(tenantCode, userId);
        return java.util.Arrays.stream(NoticeType.values())
            .map(type -> preferenceRepository.find(tenantCode, userId, type)
                .orElse(NoticePreference.defaults(tenantCode, userId, type, null)))
            .toList();
    }

    List<NoticeRecipientMapper.PasswordExpirationSubject> passwordExpirationSubjects() {
        if (internalPersistenceService == null) return List.of();
        return internalPersistenceService.passwordExpirationSubjects();
    }

    boolean isClosingReminderPeriodClosed(ClosingReminderScheduler.TaskInvocation invocation) {
        if (internalPersistenceService == null) return false;
        return internalPersistenceService.isClosingReminderPeriodClosed(invocation);
    }

    Notice publishPasswordExpiration(PasswordExpirationReminderScheduler.TaskInvocation invocation) {
        if (internalPersistenceService == null) return null;
        return internalPersistenceService.publishPasswordExpiration(invocation);
    }

    private boolean inAppEnabled(String tenantCode, long userId, NoticeType type) {
        return preferenceRepository.find(tenantCode, userId, type)
            .map(NoticePreference::inAppEnabled)
            .orElse(true);
    }

    private Notice ownedNotice(String tenantCode, long userId, long noticeId) {
        Notice notice = repository.findById(noticeId)
            .orElseThrow(() -> new BusinessException(4702, "通知不存在", HttpStatus.NOT_FOUND));
        if (!notice.tenantCode().equals(tenantCode) || notice.userId() != userId || notice.deleted()) {
            throw new BusinessException(4703, "无权操作该通知", HttpStatus.FORBIDDEN);
        }
        return notice;
    }
}
