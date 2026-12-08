package com.fms.asset;

import com.fms.auxiliary.AuxiliaryAssetReadMapper;
import com.fms.auxiliary.AuxiliaryService;
import com.fms.auxiliary.AuxiliaryValueRecord;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
class DefaultFixedAssetReferenceCatalog implements FixedAssetReferenceCatalog {
    private final AssetCategoryService categoryService;
    private final AuxiliaryService auxiliaryService;
    private final AuxiliaryAssetReadMapper auxiliaryAssetReadMapper;

    DefaultFixedAssetReferenceCatalog(AssetCategoryService categoryService, AuxiliaryService auxiliaryService,
        AuxiliaryAssetReadMapper auxiliaryAssetReadMapper) {
        this.categoryService = categoryService;
        this.auxiliaryService = auxiliaryService;
        this.auxiliaryAssetReadMapper = auxiliaryAssetReadMapper;
    }

    @Override
    public AssetCategory category(String tenantCode, String categoryCode) {
        return categoryService.list(tenantCode).stream()
            .filter(category -> category.categoryCode().equals(categoryCode))
            .findFirst()
            .orElse(null);
    }

    @Override
    public AssetCategory category(AssetBusinessScope scope, String categoryCode) {
        if (scope == null) throw new TenantLifecycleFenceException("固定资产分类读取必须使用当前资产操作范围");
        return categoryService.findForAssetBusiness(scope, categoryCode).orElse(null);
    }

    @Override
    public boolean dimensionValueEnabled(String tenantCode, String dimensionCode, String valueCode) {
        try {
            return auxiliaryService.listValues(tenantCode, dimensionCode).values().stream()
                .anyMatch(value -> value.valueCode().equals(valueCode) && value.enabled());
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    @Override
    public boolean dimensionTypeEnabled(AssetBusinessScope scope, String dimensionCode) {
        return auxiliaryAssetReadMapper.isTypeEnabled(scope, dimensionCode);
    }

    @Override
    public boolean dimensionValueEnabled(AssetBusinessScope scope, String dimensionCode, String valueCode) {
        return dimensionTypeEnabled(scope, dimensionCode)
            && auxiliaryAssetReadMapper.findValueByCode(scope, dimensionCode, valueCode)
                .map(AuxiliaryValueRecord::enabled).orElse(false);
    }

    @Override
    public FixedAssetDimensionBinding findDimensionBinding(AssetBusinessScope scope, String dimensionCode,
        String valueCode) {
        return auxiliaryAssetReadMapper.findDimensionBinding(scope, dimensionCode, valueCode);
    }

    @Override
    public String dimensionValueName(String tenantCode, String dimensionCode, String valueCode) {
        try {
            return auxiliaryService.listValues(tenantCode, dimensionCode).values().stream()
                .filter(value -> value.valueCode().equals(valueCode))
                .map(value -> value.valueName())
                .findFirst()
                .orElse(valueCode);
        } catch (RuntimeException ignored) {
            return valueCode;
        }
    }

    @Override
    public Optional<String> labelDepartmentName(AssetBusinessScope scope, FixedAsset asset) {
        if (scope == null || asset == null || !scope.getTenantCode().equals(asset.tenantCode())) {
            throw new TenantLifecycleFenceException("资产标签使用部门与当前企业范围不一致");
        }
        String dimension = "DEPARTMENT";
        String valueCode = asset.dimensionsOrEmpty().get(dimension);
        var binding = asset.dimensionBindings().get(dimension);
        // 同时核原码及实际绑定的稳定值，避免把旧卡片上的编码解释成后来占用同码的另一个部门。
        if (valueCode == null || valueCode.isBlank() || binding == null || binding.valueId() <= 0) return Optional.empty();
        return auxiliaryAssetReadMapper.findValueByCode(scope, dimension, valueCode)
            .filter(value -> value.id() == binding.valueId() && dimension.equals(value.dimCode())
                && valueCode.equals(value.valueCode()) && scope.getTenantCode().equals(value.tenantCode()))
            .map(AuxiliaryValueRecord::valueName).filter(name -> !name.isBlank());
    }
}
