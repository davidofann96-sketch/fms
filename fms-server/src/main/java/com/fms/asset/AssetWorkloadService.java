package com.fms.asset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.audit.TenantAssetFundBusinessAudit;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.AssetBusinessAction;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AssetWorkloadService {
    private static final ObjectMapper AUDIT_JSON = new ObjectMapper();
    private final AssetWorkloadRepository repository;
    private final FixedAssetService assetService;
    private final AssetDepreciationPeriodCatalog periodCatalog;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final TenantTableRouteService routes;
    private TenantAssetFundBusinessAudit moduleAudit;

    public AssetWorkloadService(
        AssetWorkloadRepository repository,
        FixedAssetService assetService,
        AssetDepreciationPeriodCatalog periodCatalog
    ) {
        this(repository, assetService, periodCatalog, null);
    }

    public AssetWorkloadService(
        AssetWorkloadRepository repository,
        FixedAssetService assetService,
        AssetDepreciationPeriodCatalog periodCatalog,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this(repository, assetService, periodCatalog, lifecycleWriteGuard, null);
    }

    @Autowired
    public AssetWorkloadService(
        AssetWorkloadRepository repository,
        FixedAssetService assetService,
        AssetDepreciationPeriodCatalog periodCatalog,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService routes
    ) {
        this.repository = repository;
        this.assetService = assetService;
        this.periodCatalog = periodCatalog;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.routes = routes;
    }

    @Autowired
    void setModuleAudit(TenantAssetFundBusinessAudit moduleAudit) {
        this.moduleAudit = moduleAudit;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AssetWorkload save(AssetWorkloadCommand command) {
        try (AssetBusinessScope scope = assetScope(command.tenantCode(), AssetBusinessAction.WORKLOAD_MANAGE)) {
            guardTenant(command.tenantCode());
            FixedAsset asset = assetService.detail(scope, command.tenantCode(), command.assetId());
            if (!"工作量法".equals(asset.depreciationMethod())) {
                throw badRequest(4652, "只有采用工作量法的资产可以录入当月工作量");
            }
            boolean periodExists = scope == null
                ? periodCatalog.exists(command.tenantCode(), command.year(), command.month())
                : periodCatalog.exists(scope, command.year(), command.month());
            if (!periodExists) throw badRequest(4653, "会计期间不存在或不可用");
            if (command.workload() == null || command.workload().signum() < 0) {
                throw badRequest(4654, "当月工作量不能小于 0");
            }
            AssetWorkload current = repository.find(scope, command.tenantCode(), command.assetId(),
                command.year(), command.month()).orElse(null);
            if (current != null && !command.overwrite()) {
                throw new BusinessException(4655, "该资产当前期间已录入工作量，请确认是否覆盖", HttpStatus.CONFLICT);
            }
            BigDecimal workload = command.workload();
            if (scope != null) {
                try {
                    workload = AssetWorkloadPersistenceRow.normalizeWorkload(workload);
                } catch (ArithmeticException | IllegalArgumentException invalid) {
                    throw badRequest(4654, "当月工作量最多支持 12 位整数和 6 位小数");
                }
            }
            BigDecimal cumulative = repository.sumExcept(scope, command.tenantCode(), command.assetId(),
                command.year(), command.month()).add(workload);
            if (asset.totalWorkload() == null || cumulative.compareTo(asset.totalWorkload()) > 0) {
                throw badRequest(4656, "累计工作量不能超过卡片总工作量");
            }
            AssetWorkload expected = new AssetWorkload(command.tenantCode(), command.assetId(), command.year(),
                command.month(), workload, LocalDateTime.now());
            if (scope == null) return repository.save(null, expected);
            if (current != null && current.workload() != null && current.workload().compareTo(expected.workload()) == 0) {
                return current;
            }
            return saveWithAudit(scope, current, expected);
        }
    }

    private AssetWorkload saveWithAudit(AssetBusinessScope scope, AssetWorkload current, AssetWorkload expected) {
        if (moduleAudit == null) throw new TenantLifecycleFenceException("资产工作量审计依赖不可用");
        String target = String.format(Locale.ROOT, "%d/%04d-%02d", expected.assetId(), expected.year(), expected.month());
        String action = current == null ? "录入资产工作量" : "覆盖资产工作量";
        var audit = moduleAudit.beginAsset(scope, action, "资产工作量", target);
        repository.save(scope, expected);
        var written = repository.find(scope, expected.tenantCode(), expected.assetId(), expected.year(), expected.month())
            .orElseThrow(() -> new TenantLifecycleFenceException("资产工作量保存后未读回目标行"));
        if (!expected.equals(written)) throw new TenantLifecycleFenceException("资产工作量写入与实际读回不一致");
        audit.appendSuccess(workloadSnapshot(current), workloadSnapshot(written));
        return written;
    }

    private static String workloadSnapshot(AssetWorkload row) {
        if (row == null) return "{}";
        return AUDIT_JSON.createObjectNode().put("assetId", Long.toString(row.assetId())).put("year", row.year())
            .put("month", row.month()).put("workload", row.workload()).toString();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Optional<AssetWorkload> find(String tenantCode, long assetId, int year, int month) {
        try (AssetBusinessScope scope = assetScope(tenantCode, AssetBusinessAction.WORKLOAD_VIEW)) {
            return repository.find(scope, tenantCode, assetId, year, month);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<AssetWorkload> list(String tenantCode, int year, int month) {
        try (AssetBusinessScope scope = assetScope(tenantCode, AssetBusinessAction.WORKLOAD_VIEW)) {
            return repository.findByPeriod(scope, tenantCode, year, month);
        }
    }

    private BusinessException badRequest(int code, String message) {
        return new BusinessException(code, message, HttpStatus.BAD_REQUEST);
    }

    private void guardTenant(String tenantCode) {
        if (lifecycleWriteGuard != null) {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
    }

    private AssetBusinessScope assetScope(String tenantCode, AssetBusinessAction action) {
        if (routes == null) return null;
        if (action == AssetBusinessAction.WORKLOAD_VIEW) return routes.currentAssetBusiness(tenantCode, action);
        var route = routes.currentExclusiveWrite();
        if (!tenantCode.equals(route.getTenantCode())) {
            throw new TenantLifecycleFenceException("工作量写入企业与当前身份不一致");
        }
        return routes.currentAssetBusiness(route, action);
    }
}
