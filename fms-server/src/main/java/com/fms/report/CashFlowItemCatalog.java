package com.fms.report;

import com.fms.tenant.AccountingStandard;
import com.fms.tenant.TenantService;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class CashFlowItemCatalog {
    private static final String CASH_FLOW_STATEMENT = "\u73b0\u91d1\u6d41\u91cf\u8868";

    private final CashFlowItemCatalogMapper mapper;
    private final ReportTemplateRepository legacyTemplateRepository;
    private final TenantService tenantService;

    @Autowired
    public CashFlowItemCatalog(CashFlowItemCatalogMapper mapper, TenantService tenantService) {
        this.mapper = Objects.requireNonNull(mapper);
        this.legacyTemplateRepository = null;
        this.tenantService = Objects.requireNonNull(tenantService);
    }

    CashFlowItemCatalog(ReportTemplateRepository templateRepository, TenantService tenantService) {
        this.mapper = null;
        this.legacyTemplateRepository = Objects.requireNonNull(templateRepository);
        this.tenantService = Objects.requireNonNull(tenantService);
    }

    public List<CashFlowItemOptionResponse> items(String tenantCode) {
        requireLegacyAccess();
        return items(new CatalogRead(tenantCode, null));
    }

    public List<CashFlowItemOptionResponse> items(AccountingBusinessReadScope scope) {
        requireFixedTableAccess(scope);
        return items(new CatalogRead(null, scope));
    }

    /** 首次迁移已经核实01建账准则；平台预置只能按该准则选取。 */
    public List<CashFlowItemOptionResponse> items(AccountingBusinessReadScope scope, AccountingStandard standard) {
        requireFixedTableAccess(scope);
        return items(new CatalogRead(null, scope), Objects.requireNonNull(standard));
    }

    public List<CashFlowItemOptionResponse> items(VoucherBusinessScope scope) {
        requireFixedTableAccess(scope);
        return items(new CatalogRead(null, scope));
    }

    public boolean contains(String tenantCode, String itemKey) {
        return items(tenantCode).stream().anyMatch(item -> item.itemKey().equals(itemKey));
    }

    public boolean contains(AccountingBusinessReadScope scope, String itemKey) {
        return items(scope).stream().anyMatch(item -> item.itemKey().equals(itemKey));
    }

    public boolean contains(VoucherBusinessScope scope, String itemKey) {
        return items(scope).stream().anyMatch(item -> item.itemKey().equals(itemKey));
    }

    private List<CashFlowItemOptionResponse> items(CatalogRead read) {
        return items(read, null);
    }

    private List<CashFlowItemOptionResponse> items(CatalogRead read, AccountingStandard standard) {
        Optional<ReportTemplateResponse> template = activeTemplate(read, standard);
        if (template.isEmpty()) {
            return List.of();
        }
        if (standard != null && (!template.get().enabled() || !CASH_FLOW_STATEMENT.equals(template.get().reportType())
            || !standardName(standard).equals(template.get().accountingStandard()))) {
            return List.of();
        }
        return read.templateLines(template.get()).stream()
            .filter(CashFlowItemCatalog::isEditableDataLine)
            .map(line -> new CashFlowItemOptionResponse(line.itemKey(), line.itemName()))
            .toList();
    }

    private Optional<ReportTemplateResponse> activeTemplate(CatalogRead read, AccountingStandard standard) {
        Optional<ReportTemplateResponse> ruled = read.generationRules().stream()
            .filter(ReportGenerationRuleResponse::enabled)
            .filter(rule -> CASH_FLOW_STATEMENT.equals(rule.reportType()))
            .filter(rule -> rule.supports("MONTH"))
            .map(rule -> read.findEnterpriseTemplate(rule.templateCode())
                .or(() -> read.findSystemPreset(rule.templateCode()))
                .orElse(null))
            .filter(Objects::nonNull)
            .findFirst();
        if (ruled.isPresent()) {
            return ruled;
        }

        Optional<ReportTemplateResponse> enterprise = read.enterpriseTemplates().stream()
            .filter(ReportTemplateResponse::enabled)
            .filter(template -> CASH_FLOW_STATEMENT.equals(template.reportType()))
            .sorted(Comparator.comparing(ReportTemplateResponse::templateCode))
            .findFirst();
        if (enterprise.isPresent()) {
            return enterprise;
        }

        if (standard == null) {
            try {
                standard = tenantService.detail(read.tenantCode()).accountingStandard();
            } catch (RuntimeException ignored) {
                standard = AccountingStandard.small;
            }
        }
        String standardName = standardName(standard);
        return read.systemPresets().stream()
            .filter(ReportTemplateResponse::enabled)
            .filter(template -> CASH_FLOW_STATEMENT.equals(template.reportType()))
            .filter(template -> standardName.equals(template.accountingStandard()))
            .sorted(Comparator.comparing(ReportTemplateResponse::templateCode))
            .findFirst();
    }

    private static String standardName(AccountingStandard standard) {
        return standard == AccountingStandard.enterprise ? "一般企业会计准则" : "小企业会计准则";
    }

    private void requireLegacyAccess() {
        if (legacyTemplateRepository == null || mapper != null) {
            throw new IllegalStateException("\u73b0\u91d1\u6d41\u91cf\u76ee\u5f55\u5fc5\u987b\u4f7f\u7528\u4f01\u4e1a\u4e1a\u52a1\u8303\u56f4");
        }
    }

    private void requireFixedTableAccess(Object scope) {
        if (scope == null || mapper == null || legacyTemplateRepository != null) {
            throw new IllegalArgumentException("\u73b0\u91d1\u6d41\u91cf\u76ee\u5f55\u8bfb\u53d6\u8303\u56f4\u65e0\u6548");
        }
    }

    static boolean isEditableDataLine(ReportTemplateLineResponse line) {
        if (line.itemKey() == null || line.itemKey().isBlank() || line.itemName() == null || line.itemName().isBlank()) {
            return false;
        }
        if (line.formula() != null && !line.formula().isBlank()) {
            return false;
        }
        if (line.sourceSubjects() != null && !line.sourceSubjects().isEmpty()) {
            return false;
        }
        return "\u6570\u636e\u884c".equals(line.itemType())
            || "\u9879\u76ee".equals(line.itemType());
    }

    private final class CatalogRead {
        private final String tenantCode;
        private final Object scope;
        private List<ReportGenerationRuleResponse> generationRules;
        private List<ReportTemplateResponse> enterpriseTemplates;
        private List<ReportTemplateResponse> systemPresets;

        CatalogRead(String tenantCode, Object scope) {
            this.tenantCode = tenantCode;
            this.scope = scope;
        }

        String tenantCode() {
            if (tenantCode != null) {
                return tenantCode;
            }
            if (scope instanceof AccountingBusinessReadScope accountingScope) {
                return accountingScope.getTenantCode();
            }
            if (scope instanceof VoucherBusinessScope voucherScope) {
                return voucherScope.getTenantCode();
            }
            throw new IllegalArgumentException("\u73b0\u91d1\u6d41\u91cf\u76ee\u5f55\u8bfb\u53d6\u8303\u56f4\u65e0\u6548");
        }

        List<ReportGenerationRuleResponse> generationRules() {
            if (generationRules == null) {
                generationRules = scope == null
                    ? legacyTemplateRepository.generationRules(tenantCode)
                    : mapper.generationRules(scope);
            }
            return generationRules;
        }

        List<ReportTemplateResponse> enterpriseTemplates() {
            if (enterpriseTemplates == null) {
                enterpriseTemplates = scope == null
                    ? legacyTemplateRepository.enterpriseTemplates(tenantCode)
                    : mapper.enterpriseTemplates(scope);
            }
            return enterpriseTemplates;
        }

        List<ReportTemplateResponse> systemPresets() {
            if (systemPresets == null) {
                systemPresets = scope == null
                    ? legacyTemplateRepository.systemPresets()
                    : mapper.systemPresets(scope);
            }
            return systemPresets;
        }

        Optional<ReportTemplateResponse> findEnterpriseTemplate(String templateCode) {
            if (scope == null) {
                return legacyTemplateRepository.findEnterpriseTemplate(tenantCode, templateCode);
            }
            return enterpriseTemplates().stream()
                .filter(template -> Objects.equals(template.templateCode(), templateCode))
                .findFirst();
        }

        Optional<ReportTemplateResponse> findSystemPreset(String templateCode) {
            if (scope == null) {
                return legacyTemplateRepository.findSystemPreset(templateCode);
            }
            return systemPresets().stream()
                .filter(template -> Objects.equals(template.templateCode(), templateCode))
                .findFirst();
        }

        List<ReportTemplateLineResponse> templateLines(ReportTemplateResponse template) {
            if (scope == null) {
                return legacyTemplateRepository.templateLines(tenantCode, template.templateCode());
            }
            return template.systemPreset()
                ? mapper.systemLines(scope, template.templateCode())
                : mapper.enterpriseLines(scope, template.templateCode());
        }
    }
}
