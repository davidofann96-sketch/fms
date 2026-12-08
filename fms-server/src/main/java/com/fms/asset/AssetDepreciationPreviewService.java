package com.fms.asset;

import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.AssetBusinessAction;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AssetDepreciationPreviewService {
    private final FixedAssetRepository assetRepository;
    private final AssetWorkloadRepository workloadRepository;
    private final DepreciationCalculator calculator;
    private final AssetDepreciationPeriodCatalog periodCatalog;
    private final TenantTableRouteService routes;

    public AssetDepreciationPreviewService(
        FixedAssetRepository assetRepository,
        AssetWorkloadRepository workloadRepository,
        DepreciationCalculator calculator,
        AssetDepreciationPeriodCatalog periodCatalog
    ) {
        this(assetRepository, workloadRepository, calculator, periodCatalog, null);
    }

    @Autowired
    public AssetDepreciationPreviewService(
        FixedAssetRepository assetRepository,
        AssetWorkloadRepository workloadRepository,
        DepreciationCalculator calculator,
        AssetDepreciationPeriodCatalog periodCatalog,
        TenantTableRouteService routes
    ) {
        this.assetRepository = assetRepository;
        this.workloadRepository = workloadRepository;
        this.calculator = calculator;
        this.periodCatalog = periodCatalog;
        this.routes = routes;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AssetDepreciationPreview preview(String tenantCode, int year, int month) {
        try (AssetBusinessScope scope = assetScope(tenantCode)) {
            return preview(scope, tenantCode, year, month);
        }
    }

    AssetDepreciationPreview preview(AssetBusinessScope scope, String tenantCode, int year, int month) {
        boolean exists = scope == null ? periodCatalog.exists(tenantCode, year, month)
            : periodCatalog.exists(scope, year, month);
        if (!exists) {
            throw new BusinessException(4657, "会计期间不存在或不可用", HttpStatus.BAD_REQUEST);
        }
        return calculate(scope, tenantCode, year, month);
    }

    AssetDepreciationPreview previewAfterPeriodCheck(AssetBusinessScope scope, String tenantCode,
        int year, int month) {
        if (scope == null || !scope.getTenantCode().equals(tenantCode)) {
            throw new TenantLifecycleFenceException("折旧期间校验缺少匹配的企业业务作用域");
        }
        return calculate(scope, tenantCode, year, month);
    }

    private AssetDepreciationPreview calculate(AssetBusinessScope scope, String tenantCode, int year, int month) {
        YearMonth targetPeriod = YearMonth.of(year, month);
        List<AssetDepreciationPreviewItem> items = new ArrayList<>();
        List<String> blockers = new ArrayList<>();

        for (FixedAsset asset : assetRepository.findByTenant(scope, tenantCode)) {
            if (!eligible(asset, targetPeriod)) continue;
            BigDecimal currentWorkload = workloadRepository.find(scope, tenantCode, asset.assetId(), year, month)
                .map(AssetWorkload::workload).orElse(null);
            if ("工作量法".equals(asset.depreciationMethod()) && currentWorkload == null) {
                blockers.add(asset.assetCode() + " " + asset.assetName() + " 未录入当月工作量");
                continue;
            }
            int usedMonths = Math.toIntExact(ChronoUnit.MONTHS.between(
                YearMonth.from(asset.capitalizationDate()).plusMonths(1), targetPeriod));
            DepreciationCalculation calculation = calculator.calculate(new DepreciationCalculationInput(
                asset.depreciationMethod(), asset.capitalizationValue(), asset.residualValue(),
                asset.accumulatedDepreciation(), asset.defaultUsefulYears(), usedMonths,
                asset.totalWorkload(), currentWorkload
            ));
            items.add(new AssetDepreciationPreviewItem(asset.assetId(), asset.assetCode(), asset.assetName(),
                asset.categoryCode(), asset.capitalizationValue(), asset.accumulatedDepreciation(),
                calculation.amount(), calculation.accumulatedAfter(), calculation.netValueAfter(),
                asset.depreciationMethod(), asset.totalWorkload(), currentWorkload));
        }
        BigDecimal total = items.stream().map(AssetDepreciationPreviewItem::currentDepreciation)
            .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
        return new AssetDepreciationPreview(year, month, items.size(), total, items, blockers);
    }

    private AssetBusinessScope assetScope(String tenantCode) {
        return routes == null ? null : routes.currentAssetBusiness(tenantCode, AssetBusinessAction.DEPRECIATION_VIEW);
    }

    private boolean eligible(FixedAsset asset, YearMonth targetPeriod) {
        if (!"POSTED".equals(asset.postingStatus())
            || !Boolean.TRUE.equals(asset.autoDepreciationEnabled())
            || !"IN_USE".equals(asset.status())
            || asset.fullyDepreciated()) return false;
        YearMonth firstDepreciationPeriod = YearMonth.from(asset.capitalizationDate()).plusMonths(1);
        return !targetPeriod.isBefore(firstDepreciationPeriod);
    }
}
