package com.fms.asset;

import com.fms.subject.AccountingSubjectService;
import com.fms.tenant.TenantService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import org.springframework.stereotype.Component;

@Component
class AccountingSubjectAssetCategoryValidator implements AssetCategorySubjectValidator {
    private final AccountingSubjectService subjectService;

    AccountingSubjectAssetCategoryValidator(AccountingSubjectService subjectService) {
        this.subjectService = subjectService;
    }

    @Override
    public boolean isEnabledLeafAssetSubject(String tenantCode, int year, String subjectCode) {
        return subjectService.tree(tenantCode, year).subjects().stream()
            .anyMatch(subject -> subject.subjectCode().equals(subjectCode)
                && subject.enabled()
                && subject.leaf()
                && subject.category().equals("资产"));
    }

    @Override
    public boolean isEnabledLeafAssetSubject(AssetBusinessScope scope, String tenantCode, int year, String subjectCode) {
        if (scope == null) return isEnabledLeafAssetSubject(tenantCode, year, subjectCode);
        if (!scope.getTenantCode().equals(tenantCode)) throw new TenantLifecycleFenceException("分类科目与企业范围不一致");
        return subjectService.treeForAssetBusiness(scope, year).subjects().stream()
            .anyMatch(subject -> subject.subjectCode().equals(subjectCode)
                && subject.enabled() && subject.leaf() && subject.category().equals("资产"));
    }

    @Override
    public boolean isEnabledLeafAssetSubject(
        TenantService.ProvisioningContext provisioningContext,
        int year,
        String subjectCode
    ) {
        return subjectService.treeForProvisioning(provisioningContext, year).subjects().stream()
            .anyMatch(subject -> subject.subjectCode().equals(subjectCode)
                && subject.enabled()
                && subject.leaf()
                && subject.category().equals("资产"));
    }
}
