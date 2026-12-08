package com.fms.asset;

import com.fms.audit.TenantBusinessAuditWriter;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 资产卡片提交后再尝试自动制证，避免制证失败污染资产保存事务。
 */
@Component
class FixedAssetAutoPostingListener {
    private final FixedAssetPostingService postingService;

    FixedAssetAutoPostingListener(FixedAssetPostingService postingService) {
        this.postingService = postingService;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onCreated(FixedAssetCreatedEvent event) {
        FixedAssetPostingService.AutoPostingFailureIntent failureIntent =
            new FixedAssetPostingService.AutoPostingFailureIntent();
        try {
            postingService.autoGenerateOnSave(event, failureIntent);
        } catch (RuntimeException failure) {
            TenantBusinessAuditWriter.FailureIntent intent = failureIntent.take();
            if (intent != null) postingService.recordAutoGenerateFailure(intent);
        }
    }
}
