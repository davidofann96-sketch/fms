package com.fms.period;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.businessvoucher.FormalVoucherTemplateService;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.AccountingStandard;
import com.fms.tenant.CarryForwardMethod;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantQueryModels.InitializationComponent;
import com.fms.tenant.TenantService.ProvisioningContext;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.InitializationWriteScope;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessAction;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;
import com.fms.voucher.PeriodCarryRuleVersionWriter;
import com.fms.voucher.PeriodCarryRuleVersionWriter.Command;
import com.fms.voucher.PeriodCarryRuleVersionWriter.NativeRule;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CarryForwardEnterprisePresetService {
    private final TenantTableRouteService routes;
    private final AccountingPeriodMapper periods;
    private final CarryForwardPresetService presets;
    private final FormalVoucherTemplateService templates;
    private final PeriodCarryRuleVersionWriter rules;
    private final ObjectMapper json;

    public CarryForwardEnterprisePresetService(TenantTableRouteService routes, AccountingPeriodMapper periods,
        CarryForwardPresetService presets, FormalVoucherTemplateService templates,
        PeriodCarryRuleVersionWriter rules, ObjectMapper json) {
        this.routes = routes;
        this.periods = periods;
        this.presets = presets;
        this.templates = templates;
        this.rules = rules;
        this.json = json;
    }

    public record Adoption(String ruleCode, String ruleId, String ruleVersionId, String presetId,
                           String sourceVersionNo, String sourceRevision) { }

    /** 08采用沿企业排他锁写入正式模板、映射和规则。任一依赖失败时整个采用请求回滚。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Adoption adopt(byte[] request) {
        JsonNode input = CarryForwardPresetService.readRequest(request,
            Set.of("requestKey", "presetId", "sourceVersionNo", "expectedSourceRevision", "targetYear"));
        JsonNode yearNode = input.path("targetYear");
        if (!yearNode.isIntegralNumber() || !yearNode.canConvertToInt()
            || yearNode.intValue() < 1 || yearNode.intValue() > 9999) {
            throw new IllegalArgumentException("结转模板采用年度须为1至9999的整数");
        }
        long presetId = CarryForwardPresetService.positiveId(input.path("presetId").textValue(), "presetId");
        long version = CarryForwardPresetService.positiveId(input.path("sourceVersionNo").textValue(), "sourceVersionNo");
        long revision = CarryForwardPresetService.positiveId(input.path("expectedSourceRevision").textValue(),
            "expectedSourceRevision");
        Command command = new Command(input.path("requestKey").textValue(), Long.toString(presetId),
            Long.toString(version), Long.toString(revision), yearNode.intValue());
        var route = routes.currentExclusiveWrite();
        try (var scope = routes.currentPeriodBusiness(route, PeriodBusinessAction.PRESET_ADOPT)) {
            // 同键重放先按当前权限回读原收据，避免用平台换版后的资格重解释已提交版本。
            var original = rules.replay(scope, command);
            if (original != null) return response(original);

            var settings = periods.findPresetAdoptionSettings(scope);
            if (settings.size() != 1 || settings.getFirst() == null) throw invalidAccountingStandard();
            var chosen = presets.lockAdoptionSource(presetId, version, revision);
            var preset = chosen.preset();
            if (!preset.definition().accountingStandard().name().equals(settings.getFirst().accountingStandard())) {
                throw new BusinessException(52033, "结转模板准则与当前企业不一致", HttpStatus.CONFLICT);
            }
            String method = settings.getFirst().carryForwardMethod();
            requireCarryForwardMethod(method);
            return response(writeSelected(scope, command, method, nativeRule(preset.definition(), method), chosen, null));
        }
    }

    /** 01受理时只从本次所选组件的正式模板取得来源，连同其07依赖交给父操作冻结。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public CarryForwardPresetService.AdoptionSource captureManualInitializationSource(
        InitializationWriteScope parent, String templateCode) {
        parent.requireManualComponentAccess(InitializationComponent.CARRY_FORWARD_RULES);
        return presets.currentForAdoption(templateCode);
    }

    /** 执行事务按原模板、版本及修订加锁，供01核对完整冻结依据，不能改取最新版本。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public CarryForwardPresetService.AdoptionSource lockManualInitializationSource(
        InitializationWriteScope parent, long presetId, long version, long revision) {
        parent.requireInitializationComponentAccess(InitializationComponent.CARRY_FORWARD_RULES);
        try {
            return presets.lockAdoptionSource(presetId, version, revision);
        } catch (BusinessException staleSelection) {
            if (staleSelection.status() == HttpStatus.CONFLICT) parent.rejectChangedRetrySource();
            throw staleSelection;
        }
    }

    /** 三项结转采用和01组件结果在同一企业事务提交，按本企配置确定启停矩阵。 */
    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public List<PeriodCarryRuleVersionWriter.Result> applyManualInitialization(InitializationWriteScope parent,
        String operationId, int fiscalYear, AccountingStandard standard, List<CarryForwardPresetService.AdoptionSource> sources) {
        parent.requireInitializationComponentAccess(InitializationComponent.CARRY_FORWARD_RULES);
        if (operationId == null || operationId.isBlank() || fiscalYear < 1 || fiscalYear > 9999 || standard == null) {
            throw new TenantLifecycleFenceException("补初始化结转规则的操作、年度或准则缺失");
        }
        if (sources == null || sources.size() != 3 || !sources.stream()
            .map(source -> source.preset().definition().ruleType()).toList().containsAll(List.of("income", "expense", "profit"))) {
            throw new TenantLifecycleFenceException("补初始化须具备收入、费用和利润分配三项结转规则来源");
        }
        try (var scope = routes.currentManualCarryForwardAdoption(parent)) {
            var settings = periods.findPresetAdoptionSettings(scope);
            if (settings.size() != 1 || settings.getFirst() == null
                || !standard.name().equals(settings.getFirst().accountingStandard())) throw invalidAccountingStandard();
            String method = settings.getFirst().carryForwardMethod();
            requireCarryForwardMethod(method);
            var results = new ArrayList<PeriodCarryRuleVersionWriter.Result>();
            for (var source : sources) {
                var preset = source.preset();
                if (preset.definition().accountingStandard() != standard) throw invalidAccountingStandard();
                // 三个采用原键绑定同一服务端操作；已有规则按来源和实际绑定核对，保留合格企业副本。
                var command = new Command("MANUAL_INIT:" + operationId + ":" + preset.definition().ruleType(),
                    preset.presetId(), preset.sourceVersionNo(), preset.sourceRevision(), fiscalYear);
                var expected = nativeRule(preset.definition(), method);
                var existing = rules.reuseForManualInitialization(scope, command, expected, source, method);
                if (existing == null) {
                    results.add(writeSelected(scope, command, method, expected, source, null));
                } else {
                    templates.requireManualPeriodTemplate(scope, source.ruleSource().voucherTemplate(),
                        existing.sourceSnapshot().path("templateVersion"));
                    results.add(existing);
                }
            }
            return List.copyOf(results);
        }
    }

    private static void requireCarryForwardMethod(String method) {
        if (!CarryForwardMethod.balance_sheet.name().equals(method)
            && !CarryForwardMethod.income_statement.name().equals(method)) {
            throw new TenantLifecycleFenceException("本企业结转方式缺失或无效");
        }
    }

    /** 仅由已锁原创建预留的01父事务调用，规则引用本次已回读的企业模板。 */
    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public List<PeriodCarryRuleVersionWriter.Result> initializeForCreation(ProvisioningContext context,
        CarryForwardMethod method, AccountingStandard standard) {
        try (var scope = routes.currentCarryForwardProvisioning(context)) {
            var results = new ArrayList<PeriodCarryRuleVersionWriter.Result>();
            for (var source : context.getLockedCarryForwardSources()) {
                var preset = source.preset();
                String ruleType = preset.definition().ruleType();
                if (method == null || preset.definition().accountingStandard() != standard) {
                    throw invalidAccountingStandard();
                }
                var command = new Command("TENANT_INIT:" + context.getOperationId() + ":" + ruleType,
                    preset.presetId(), preset.sourceVersionNo(), preset.sourceRevision(), context.getFrozenBusinessYear());
                results.add(writeSelected(scope, command, method.name(), nativeRule(preset.definition(), method.name()), source,
                    context.requireProvisionedVoucherTemplate(source.ruleSource().voucherTemplate().presetId())));
            }
            return List.copyOf(results);
        }
    }

    private PeriodCarryRuleVersionWriter.Result writeSelected(PeriodBusinessScope scope, Command command, String method, NativeRule expected,
        CarryForwardPresetService.AdoptionSource selected, FormalVoucherTemplateService.ProvisionedTemplate existingTemplate) {
        var preset = selected.preset();
        var platformRule = selected.ruleSource();
        var definition = platformRule.definition();
        LocalDate from = LocalDate.parse(definition.path("validFrom").textValue());
        JsonNode end = definition.path("validTo");
        LocalDate to = end.isNull() || end.isMissingNode() ? null : LocalDate.parse(end.textValue());
        int year = command.targetYear();
        if (from.isAfter(LocalDate.of(year, 12, 31)) || to != null && to.isBefore(LocalDate.of(year, 1, 1))) {
            throw new BusinessException(52033, "所选会计规则版本不适用于目标年度", HttpStatus.CONFLICT);
        }
        var frozenTemplate = platformRule.voucherTemplate();
        var template = existingTemplate == null
            ? templates.ensureForPeriodAdoption(scope, frozenTemplate, command.requestKey())
            : existingTemplate;
        var expectedTemplateSource = new FormalVoucherTemplateService.SourcePreset("PLATFORM", "VOUCHER_MAPPING_PRESET",
            frozenTemplate.presetId(), frozenTemplate.sourceVersionNo(), frozenTemplate.sourceRevision());
        if (!frozenTemplate.templateCode().equals(template.templateCode())
            || !expectedTemplateSource.equals(template.result().sourcePreset())) {
            throw new TenantLifecycleFenceException("结转绑定的企业模板副本与冻结发布版不一致");
        }
        var templateVersion = json.createObjectNode().put("sourceKind", "MAPPING")
            .put("templateId", template.result().templateId())
            .put("templateVersionNo", template.result().templateVersionNo()).put("historyId", template.historyId());
        var ruleSource = json.createObjectNode().put("presetId", platformRule.presetId())
            .put("versionNo", platformRule.versionNo()).put("sourceRevision", platformRule.sourceRevision())
            .put("trialProofSha256", platformRule.trialProofSha256());
        var entryRules = new ArrayList<JsonNode>();
        definition.path("entryRules").forEach(entryRules::add);
        var rule = new PeriodCarryRuleVersionWriter.Definition(from, to, definition.path("priority").intValue(),
            definition.path("conditions"), definition.path("compatibility"), definition.path("grouping"),
            ruleSource, templateVersion, List.copyOf(entryRules));
        var snapshot = json.createObjectNode().put("presetId", preset.presetId())
            .put("sourceVersionNo", preset.sourceVersionNo()).put("sourceRevision", preset.sourceRevision())
            .put("templateCode", preset.templateCode()).put("targetYear", year).put("carryForwardMethod", method);
        snapshot.set("accountingRuleSource", ruleSource);
        snapshot.set("templateVersion", templateVersion);
        return rules.adopt(scope, command, expected, rule, snapshot, platformRule);
    }

    private static NativeRule nativeRule(CarryForwardPresetService.Definition definition, String method) {
        boolean monthly = CarryForwardMethod.income_statement.name().equals(method);
        // 08沿原三种规则码和启停矩阵。占用检查由写端执行，既有规则不会被平台采用覆盖。
        String type = definition.ruleType();
        String name = switch (type) {
            case "income" -> "收入结转";
            case "expense" -> "费用结转";
            case "profit" -> "利润分配";
            default -> throw new IllegalArgumentException("结转规则用途无效");
        };
        String scope = switch (type) {
            case "income" -> "损益类收入";
            case "expense" -> "损益类费用";
            default -> "本年利润";
        };
        return new NativeRule(type, name, scope, definition.targetAccount(), definition.direction(), definition.frequency(),
            null, monthly || "profit".equals(type));
    }

    private static Adoption response(PeriodCarryRuleVersionWriter.Result result) {
        JsonNode source = result.sourceSnapshot();
        return new Adoption(result.ruleCode(), Long.toString(result.accountingRuleId()),
            Long.toString(result.accountingRuleVersionId()), source.path("presetId").textValue(),
            source.path("sourceVersionNo").textValue(), source.path("sourceRevision").textValue());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<CarryForwardPresetService.Preset> selectablePresets() {
        String tenant = routes.currentView().getTenantCode();
        try (var scope = routes.currentPeriodBusiness(tenant, PeriodBusinessAction.PRESET_VIEW)) {
            List<String> standards = periods.findPeriodPresetAccountingStandards(scope);
            if (standards.size() != 1 || standards.getFirst() == null) throw invalidAccountingStandard();
            AccountingStandard standard;
            try {
                standard = AccountingStandard.valueOf(standards.getFirst());
            } catch (IllegalArgumentException invalidValue) {
                throw invalidAccountingStandard();
            }
            List<CarryForwardPresetService.Preset> selectable = presets.getAdoptable(standard);
            scope.checkCurrentAction();
            return selectable;
        }
    }

    private static TenantLifecycleFenceException invalidAccountingStandard() {
        return new TenantLifecycleFenceException("本企业会计准则缺失或不一致");
    }
}
