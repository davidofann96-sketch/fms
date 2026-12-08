package com.fms.tenant;

import com.fms.auxiliary.AuxiliaryService;
import com.fms.asset.AssetCategoryService;
import com.fms.businessvoucher.FormalVoucherTemplateService;
import com.fms.fund.FundService;
import com.fms.period.AccountingPeriodListResponse;
import com.fms.period.AccountingPeriodService;
import com.fms.period.CarryForwardEnterprisePresetService;
import com.fms.period.CarryForwardRuleResponse;
import com.fms.subject.AccountingSubjectService;
import com.fms.subject.AccountingSubjectTreeResponse;
import com.fms.report.ReportTemplateService;
import com.fms.role.RoleService;
import com.fms.printtemplate.PrintTemplateService;
import com.fms.voucher.AccountingMappingProvisioner;
import com.fms.voucher.AccountingRuleProvisioner;
import com.fms.voucher.VoucherSummaryLibraryAdoptionService;
import com.fms.voucher.VoucherTypeProvisioner;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

@Service
class DefaultTenantInitializer implements TenantInitializer {
    private final AccountingSubjectService accountingSubjectService;
    private final AuxiliaryService auxiliaryService;
    private final AccountingPeriodService accountingPeriodService;
    private final AssetCategoryService assetCategoryService;
    private final ReportTemplateService reportTemplateService;
    private final FundService fundService;
    private final RoleService roleService;
    private final com.fms.wecom.WecomConfigurationInitializer wecomConfiguration;
    private ObjectProvider<PrintTemplateService> printTemplates;
    private ObjectProvider<VoucherSummaryLibraryAdoptionService> voucherSummaryAdoption;
    private ObjectProvider<VoucherTypeProvisioner> voucherTypeProvisioner;
    private ObjectProvider<FormalVoucherTemplateService> formalVoucherTemplates;
    private ObjectProvider<CarryForwardEnterprisePresetService> carryForwardPresets;
    private ObjectProvider<AccountingMappingProvisioner> accountingMappings;
    private ObjectProvider<AccountingRuleProvisioner> accountingRules;
    private TenantTableRouteService routes;

    @Autowired
    void bindPrintTemplates(ObjectProvider<PrintTemplateService> printTemplates, TenantTableRouteService routes) {
        this.printTemplates = printTemplates;
        this.routes = routes;
    }

    @Autowired
    void bindVoucherInitialization(ObjectProvider<VoucherSummaryLibraryAdoptionService> voucherSummaryAdoption,
        ObjectProvider<VoucherTypeProvisioner> voucherTypeProvisioner,
        ObjectProvider<FormalVoucherTemplateService> formalVoucherTemplates,
        ObjectProvider<CarryForwardEnterprisePresetService> carryForwardPresets,
        ObjectProvider<AccountingMappingProvisioner> accountingMappings,
        ObjectProvider<AccountingRuleProvisioner> accountingRules) {
        this.voucherSummaryAdoption = voucherSummaryAdoption;
        this.voucherTypeProvisioner = voucherTypeProvisioner;
        this.formalVoucherTemplates = formalVoucherTemplates;
        this.carryForwardPresets = carryForwardPresets;
        this.accountingMappings = accountingMappings;
        this.accountingRules = accountingRules;
    }

    DefaultTenantInitializer(
        AccountingSubjectService accountingSubjectService,
        AuxiliaryService auxiliaryService,
        AccountingPeriodService accountingPeriodService,
        AssetCategoryService assetCategoryService,
        ReportTemplateService reportTemplateService,
        @Lazy FundService fundService,
        RoleService roleService,
        com.fms.wecom.WecomConfigurationInitializer wecomConfiguration
    ) {
        this.accountingSubjectService = accountingSubjectService;
        this.auxiliaryService = auxiliaryService;
        this.accountingPeriodService = accountingPeriodService;
        this.assetCategoryService = assetCategoryService;
        this.reportTemplateService = reportTemplateService;
        this.fundService = fundService;
        this.roleService = roleService;
        this.wecomConfiguration = wecomConfiguration;
    }

    @Override
    public TenantInitializationResult initialize(TenantCreateRequest request) {
        throw new TenantLifecycleFenceException("企业初始化必须由持有创建能力的企业创建事务发起");
    }

    @Override
    public TenantInitializationResult initialize(
        TenantCreateRequest request,
        TenantService.ProvisioningContext provisioningContext
    ) {
        provisioningContext.requireTenantCode(request.tenantCode());
        int tenantTableCount = provisioningContext.getFixedEnterpriseTableCount();
        wecomConfiguration.initialize(provisioningContext);
        roleService.provisionPresetRoles(provisioningContext);
        provisioningContext.recordSettlementMethodCount(fundService.initializeTenantForProvisioning(provisioningContext).size());
        voucherTypeProvisioner.getObject().initialize(provisioningContext);
        if (request.initializationMode() == InitializationMode.skip) {
            return TenantInitializationResult.skipped(tenantTableCount);
        }
        int year = provisioningContext.getFrozenBusinessYear();
        AccountingSubjectTreeResponse subjects = accountingSubjectService.initializeTenantForProvisioning(
            provisioningContext,
            year,
            provisioningContext.getFrozenSubjectPresetVersionCode()
        );
        provisioningContext.recordSubjectInitialization(subjects);
        var auxiliaryTypes = auxiliaryService.initializeTenantForProvisioning(provisioningContext);
        provisioningContext.recordAuxiliaryTypeInitialization(auxiliaryTypes);
        provisioningContext.recordBusinessVoucherTemplateCopies(
            formalVoucherTemplates.getObject().copyPresetsForProvisioning(provisioningContext));
        provisioningContext.recordAccountingMappingCopies(accountingMappings.getObject().adopt(provisioningContext));
        provisioningContext.recordAccountingRuleCopies(accountingRules.getObject().adopt(provisioningContext));
        provisioningContext.recordCarryForwardRuleCopies(carryForwardPresets.getObject().initializeForCreation(
            provisioningContext, request.carryForwardMethod(), request.accountingStandard()));
        AccountingPeriodListResponse periods = accountingPeriodService.initializeTenantForProvisioning(
            provisioningContext,
            request.carryForwardMethod(),
            request.accountingStandard()
        );
        provisioningContext.recordPreparedAccountingPeriod(periods);
        List<CarryForwardRuleResponse> rules = accountingPeriodService.rulesForProvisioning(provisioningContext);
        var publishedPresets = provisioningContext.requirePublishedPresets();
        var summaries = publishedPresets.voucherSummary();
        var assets = publishedPresets.assetCategories();
        var summaryCopy = voucherSummaryAdoption.getObject().copySelectedPresetForProvisioning(provisioningContext,
            summaries.presetKey(), summaries.versionNumber(), summaries.revisionNumber());
        var assetCopy = assetCategoryService.copySelectedPresetForProvisioning(provisioningContext, year,
            assets.presetKey(), assets.versionNumber(), assets.revisionNumber());
        provisioningContext.recordPublishedPresetCopies(summaryCopy, assetCopy);
        int assetCategoryCount = assetCopy.categoryIds().size();
        List<String> reportTemplateCodes = provisioningContext.getFrozenReportInitializationPlan().sources().stream()
            .map(com.fms.report.ReportInitializationPlan.Source::templateCode).toList();
        reportTemplateCodes
            .forEach(templateCode -> reportTemplateService.copySystemPresetForProvisioning(provisioningContext, templateCode));
        provisioningContext.recordReportInitialization(
            reportTemplateService.verifyProvisioningPackage(provisioningContext, reportTemplateCodes));

        provisioningContext.recordPrintInitialization(printTemplates.getObject()
            .initializeStandardCopies(routes.currentPrintInitialization(provisioningContext)));

        Map<String, String> items = new LinkedHashMap<>();
        items.put("adminUser", "已创建");
        items.put("presetRoles", "已生成");
        items.put("settlementMethods", "已预置");
        items.put("voucherTypes", "已预置");
        items.put("subjectPresetVersion", provisioningContext.getFrozenSubjectPresetVersionCode());
        items.put("accountingSubjects", subjects.subjects().isEmpty() ? "未生成" : "已生成");
        items.put("auxiliaryDimensions", auxiliaryTypes.isEmpty() ? "未预置" : "已预置");
        items.put("accountingPeriods", periods.periods().isEmpty() ? "未生成" : "已生成");
        items.put("carryForwardRules", rules.isEmpty() ? "未生成" : "已生成");
        items.put("assetCategories", assetCategoryCount == 0 ? "未生成" : "已生成");
        items.put("reportTemplates", "已生成");
        items.put("reportGenerationRules", "已生成");
        items.put("printTemplates", "已生成");
        return TenantInitializationResult.autoInitialized(items, tenantTableCount);
    }
}
