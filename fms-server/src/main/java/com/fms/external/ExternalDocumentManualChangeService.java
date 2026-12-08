package com.fms.external;

import com.fms.tenant.TenantLifecycleWriteGuard;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 将凭证的人工编辑状态回写到其来源外部单据，供后续同步冲突保护使用。 */
@Service
public class ExternalDocumentManualChangeService {
    private final ExternalDocumentRepository repository;
    private final ExternalDocumentCommandService commandService;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;

    @Autowired
    ExternalDocumentManualChangeService(
        ExternalDocumentRepository repository,
        ExternalDocumentCommandService commandService,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this.repository = repository;
        this.commandService = commandService;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
    }

    @Transactional
    public void markVoucherChanged(long voucherId, String tenantCode) {
        lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        repository.findByVoucherId(voucherId, tenantCode)
            .filter(document -> !document.manualModified())
            .ifPresent(document -> repository.save(document.markedManualModified()));
        commandService.markManualModified(voucherId, tenantCode);
    }
}
