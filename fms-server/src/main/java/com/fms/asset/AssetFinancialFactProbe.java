package com.fms.asset;

import com.fms.tenant.TenantFinancialFactProbe;
import com.fms.tenant.TenantTableRouteService.TenantArchiveTableReadScope;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 固定资产模块的财务事实探针。
 *
 * <p>只把已经形成业务事实的记录纳入删除门禁。配置、附件、分类、维度和没有产出
 * 批次/凭证的折旧任务不属于财务事实。</p>
 */
@Component
public class AssetFinancialFactProbe implements TenantFinancialFactProbe {
    private final FixedAssetRepository fixedAssetRepository;
    private final AssetDepreciationBatchRepository depreciationBatchRepository;
    private final AssetDisposalRepository disposalRepository;
    private final AssetWorkloadRepository workloadRepository;
    private final AssetInventoryRepository inventoryRepository;
    private final AssetDepreciationTaskRepository depreciationTaskRepository;
    private final AssetArchiveFinancialFactMapper fixedTables;

    @Autowired
    public AssetFinancialFactProbe(
        FixedAssetRepository fixedAssetRepository,
        AssetDepreciationBatchRepository depreciationBatchRepository,
        AssetDisposalRepository disposalRepository,
        AssetWorkloadRepository workloadRepository,
        AssetInventoryRepository inventoryRepository,
        AssetDepreciationTaskRepository depreciationTaskRepository,
        AssetArchiveFinancialFactMapper fixedTables
    ) {
        this.fixedAssetRepository = fixedAssetRepository;
        this.depreciationBatchRepository = depreciationBatchRepository;
        this.disposalRepository = disposalRepository;
        this.workloadRepository = workloadRepository;
        this.inventoryRepository = inventoryRepository;
        this.depreciationTaskRepository = depreciationTaskRepository;
        this.fixedTables = fixedTables;
    }

    public AssetFinancialFactProbe(
        FixedAssetRepository fixedAssetRepository,
        AssetDepreciationBatchRepository depreciationBatchRepository,
        AssetDisposalRepository disposalRepository,
        AssetWorkloadRepository workloadRepository,
        AssetInventoryRepository inventoryRepository,
        AssetDepreciationTaskRepository depreciationTaskRepository
    ) {
        this(fixedAssetRepository, depreciationBatchRepository, disposalRepository, workloadRepository,
            inventoryRepository, depreciationTaskRepository, null);
    }

    @Override
    public String category() {
        return "固定资产";
    }

    @Override
    public boolean hasFinancialFacts(String tenantCode) {
        if (fixedAssetRepository.findByTenant(tenantCode).stream()
            .anyMatch(asset -> asset != null && sameTenant(tenantCode, asset.tenantCode()))) {
            return true;
        }
        if (depreciationBatchRepository.findByTenant(tenantCode).stream()
            .anyMatch(batch -> batch != null && sameTenant(tenantCode, batch.tenantCode()))) {
            return true;
        }
        if (disposalRepository.findByTenant(tenantCode).stream()
            .anyMatch(disposal -> disposal != null && sameTenant(tenantCode, disposal.tenantCode()))) {
            return true;
        }
        if (workloadRepository.findByTenant(tenantCode).stream()
            .anyMatch(workload -> workload != null && sameTenant(tenantCode, workload.tenantCode()))) {
            return true;
        }
        if (inventoryHasFacts(tenantCode)) {
            return true;
        }
        return depreciationTaskRepository.findByTenant(tenantCode).stream()
            .anyMatch(task -> task != null
                && sameTenant(tenantCode, task.tenantCode())
                && (positive(task.batchId()) || positive(task.voucherId())));
    }

    @Override
    public boolean hasFinancialFacts(TenantArchiveTableReadScope scope) {
        if (scope == null || fixedTables == null) {
            throw new IllegalStateException("固定资产财务事实读取未接入可信企业固定表");
        }
        return fixedTables.hasFacts(scope);
    }

    private boolean inventoryHasFacts(String tenantCode) {
        if (inventoryRepository.findItemsByTenant(tenantCode).stream()
            .anyMatch(item -> item != null && sameTenant(tenantCode, item.tenantCode()))) {
            return true;
        }
        return inventoryRepository.findByTenant(tenantCode).stream()
            .filter(Objects::nonNull)
            .filter(inventory -> sameTenant(tenantCode, inventory.tenantCode()))
            .anyMatch(inventory -> !"DRAFT".equalsIgnoreCase(inventory.status())
                || inventoryRepository.findItems(inventory.inventoryId()).stream()
                    .anyMatch(item -> item != null
                        && sameTenant(tenantCode, item.tenantCode())
                        && item.inventoryId() == inventory.inventoryId()));
    }

    private boolean sameTenant(String expected, String actual) {
        return Objects.equals(expected, actual);
    }

    private boolean positive(Long value) {
        return value != null && value > 0;
    }
}
