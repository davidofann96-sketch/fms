package com.fms.notice;

import com.fms.auth.AuthUserRepository;
import com.fms.asset.FixedAssetMapper;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.period.AccountingPeriodClosedEvent;
import com.fms.period.AccountingPeriodCloseFailedEvent;
import com.fms.report.FormalReportsGeneratedEvent;
import com.fms.tenant.TenantInitializationCompletedEvent;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.NoticePublishIntent;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** 将结账成功事件转换为财务角色的站内通知。 */
@Component
class AccountingPeriodNoticeListener {
    private final AuthUserRepository authUserRepository;
    private final NoticeService noticeService;
    private final FixedAssetMapper fixedAssetMapper;
    private final TenantTableRouteService tableRouteService;

    AccountingPeriodNoticeListener(AuthUserRepository authUserRepository, NoticeService noticeService) {
        this.authUserRepository = authUserRepository;
        this.noticeService = noticeService;
        this.fixedAssetMapper = null;
        this.tableRouteService = null;
    }

    @Autowired
    AccountingPeriodNoticeListener(NoticeService noticeService, FixedAssetMapper fixedAssetMapper,
        TenantTableRouteService tableRouteService) {
        this.authUserRepository = null;
        this.noticeService = noticeService;
        this.fixedAssetMapper = fixedAssetMapper;
        this.tableRouteService = tableRouteService;
    }

    @EventListener
    public void onPeriodClosed(AccountingPeriodClosedEvent event) {
        if (event.agedAssetNoticeHandledByCommand()) return;
        String period = event.year() + "年" + event.month() + "月";
        String targetPath = "/period?year=" + event.year() + "&month=" + event.month();
        if (event.sourceIntent() != null) {
            // 真正的结账结果由原持久命令在源主事务发布；此监听仍承接原逾龄资产来源。
        } else if (authUserRepository != null) {
        authUserRepository.findByTenant(event.tenantCode()).stream()
            .filter(user -> user.enabled() && !user.deleted())
            .filter(user -> user.roleCodes().contains("finance_manager") || user.roleCodes().contains("finance_staff"))
            .forEach(user -> noticeService.publish(
                event.tenantCode(), user.userId(),
                "closing-completed:" + event.year() + ":" + event.month(),
                NoticeType.CLOSING_COMPLETED, "结账完成", period + "结账成功", targetPath
            ));
        } else {
            throw new IllegalStateException("结账完成通知来源缺失");
        }
        long agedAssetCount = 0;
        if (event.sourceIntent() != null) {
            if (fixedAssetMapper == null || tableRouteService == null) {
                throw new IllegalStateException("逾龄资产通知来源缺失");
            }
            try (AssetBusinessScope scope = tableRouteService.currentPeriodCloseAgedAssetRead(event.sourceIntent())) {
                scope.beforeSql();
                try {
                    agedAssetCount = fixedAssetMapper.countFullyDepreciatedInUse(scope);
                } finally {
                    scope.afterSql();
                }
            }
        }
        if (agedAssetCount > 0) {
            noticeService.publishToCurrentMembers(event.sourceIntent(),
                "aged-asset-reminder:" + event.year() + ":" + event.month(), NoticeType.AGED_ASSET_REMINDER,
                "逾龄资产提醒", "发现 " + agedAssetCount + " 项已提足折旧的资产仍在使用，建议核查资产状态",
                "/fixed-assets?status=IN_USE&fullyDepreciated=true");
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_ROLLBACK, fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED,
        rollbackFor = Exception.class)
    public void onPeriodCloseFailed(AccountingPeriodCloseFailedEvent event) {
        String period = event.year() + "年" + event.month() + "月";
        String targetPath = "/period?year=" + event.year() + "&month=" + event.month();
        if (event.sourceIntent() != null) {
            noticeService.publishToCurrentMembers(event.sourceIntent(),
                "closing-failed:" + event.year() + ":" + event.month(), NoticeType.CLOSING_FAILED,
                "结账失败", period + "结账失败：" + event.reason(), targetPath);
            return;
        }
        if (authUserRepository == null) throw new IllegalStateException("结账失败通知来源缺失");
        authUserRepository.findByTenant(event.tenantCode()).stream()
            .filter(user -> user.enabled() && !user.deleted())
            .filter(user -> user.roleCodes().contains("finance_manager"))
            .forEach(user -> noticeService.publish(
                event.tenantCode(), user.userId(),
                "closing-failed:" + event.year() + ":" + event.month(),
                NoticeType.CLOSING_FAILED, "结账失败", period + "结账失败：" + event.reason(), targetPath
            ));
    }

    @EventListener
    public void onFormalReportsGenerated(FormalReportsGeneratedEvent event) {
        String period = event.year() + "年" + event.month() + "月";
        String targetPath = "/report-balance?year=" + event.year() + "&month=" + event.month() + "&status=已生成";
        if (event.sourceIntent() != null) {
            noticeService.publishToCurrentMembers(event.sourceIntent(),
                "report-pending-review:" + event.year() + ":" + event.month(), NoticeType.REPORT_PENDING_REVIEW,
                "报表待复核", period + "正式报表已生成，待复核", targetPath);
            return;
        }
        if (authUserRepository == null) throw new IllegalStateException("正式报表通知来源缺失");
        authUserRepository.findByTenant(event.tenantCode()).stream()
            .filter(user -> user.enabled() && !user.deleted())
            .filter(user -> user.roleCodes().contains("finance_manager"))
            .forEach(user -> noticeService.publish(
                event.tenantCode(), user.userId(),
                "report-pending-review:" + event.year() + ":" + event.month(),
                NoticeType.REPORT_PENDING_REVIEW, "报表待复核", period + "正式报表已生成，待复核", targetPath
            ));
    }

    @EventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED,
        rollbackFor = Exception.class)
    public void onTenantInitializationCompleted(TenantInitializationCompletedEvent event) {
        if (event.sourceIntent() != null) {
            noticeService.publishToCurrentMembers(event.sourceIntent(), "tenant-initialization-completed",
                NoticeType.TENANT_INITIALIZATION_COMPLETED, "企业初始化完成", "企业基础资料初始化完成", "/tenants");
            return;
        }
        if (authUserRepository == null) throw new IllegalStateException("企业初始化通知来源缺失");
        authUserRepository.findByTenant(event.tenantCode()).stream()
            .filter(user -> user.enabled() && !user.deleted())
            .filter(user -> user.roleCodes().contains("company_admin"))
            .forEach(user -> noticeService.publish(
                event.tenantCode(), user.userId(),
                "tenant-initialization-completed",
                NoticeType.TENANT_INITIALIZATION_COMPLETED, "企业初始化完成", "企业基础资料初始化完成", "/tenants"
            ));
    }
}
