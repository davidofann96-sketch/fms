package com.fms.voucher;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.auxiliary.AuxiliaryPresetVersionService;
import com.fms.subject.AccountingSubjectService;
import com.fms.subject.AccountingSubjectService.PlatformTrialSubjectSource;
import com.fms.tenant.AccountingStandard;
import com.fms.voucher.AccountingRuleExpression.Budget;
import com.fms.voucher.AccountingRulePresetPublication.Publication;
import com.fms.voucher.AccountingRulePresetSources.CarryForwardBinding;
import com.fms.voucher.AccountingRulePresetSources.Resolved;
import com.fms.voucher.PlatformRuleTrialSamples.Sample;
import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 07平台期间结转规则的内部发布入口。试算目标必须由实际事件来源和映射适配器提供。 */
@Service
public class AccountingRulePeriodPresetService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final AccountingRulePresetPublication publications;
    private final AccountingEventTypeCatalog events;
    private final PlatformRuleTrialSamples samples;
    private final AccountingRulePresetSources sources;
    private final AccountingSubjectService subjects;
    private final AuxiliaryPresetVersionService auxiliaryTypes;

    AccountingRulePeriodPresetService(AccountingRulePresetPublication publications,
        AccountingEventTypeCatalog events, PlatformRuleTrialSamples samples, AccountingRulePresetSources sources,
        AccountingSubjectService subjects, AuxiliaryPresetVersionService auxiliaryTypes) {
        this.publications = publications;
        this.events = events;
        this.samples = samples;
        this.sources = sources;
        this.subjects = subjects;
        this.auxiliaryTypes = auxiliaryTypes;
    }

    record CatalogSelection(int subjectYear, String subjectVersionCode, String auxiliaryVersionNo, Set<String> dimensionCodes) {}

    record TrialCase(String sourceSubjectCode, AccountingRuleTrial.Event event) {}

    /** 由锁定的映射正文选择目录和解释目标。接入方不能提交平衡结论或自行签发试算证明。 */
    interface TrialTargets {
        CatalogSelection selectCatalogs(JsonNode definition, Resolved plan);
        TrialCase resolve(Sample sample, Resolved plan, PlatformTrialSubjectSource subjects,
                          List<AuxiliaryPresetVersionService.Item> dimensions, Budget budget);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    Publication publish(String templateCode, String requestKey, Long expectedRevision, String versionCode,
                        JsonNode definition, TrialTargets targets) {
        // 已提交请求先回读原收据。首次提交才用当前锁定的候选正文取得试算证明。
        return publications.publish(templateCode, requestKey, expectedRevision, versionCode, definition, candidate -> {
            var event = events.requirePeriodForwardVersion();
            if (!Long.toString(event.eventTypeId()).equals(candidate.path("eventTypeId").textValue())
                || !Long.toString(event.typeVersionId()).equals(candidate.path("typeVersionId").textValue())) {
                throw new IllegalArgumentException("平台期间规则须绑定确切的前向事件版本");
            }
            var binding = binding(candidate.path("compatibility"));
            var registered = samples.require(event, binding);
            var plan = sources.lockTrialPlan(candidate, binding);
            JsonNode proof = runRegisteredTrials(candidate, binding, registered, plan, targets);
            if (!matchesRegisteredResults(registered, proof)) {
                throw new IllegalArgumentException("平台试算样例、版本或分支结果不一致");
            }
            return proof;
        });
    }

    private JsonNode runRegisteredTrials(JsonNode definition, CarryForwardBinding binding, List<Sample> registered,
                                        Resolved plan, TrialTargets targets) {
        if (targets == null) throw invalidCatalogs();
        var selected = targets.selectCatalogs(definition.deepCopy(), plan);
        if (selected == null || selected.dimensionCodes() == null) throw invalidCatalogs();
        var subjectSource = subjects.readForPlatformRuleTrial(binding.standard(), selected.subjectYear(),
            selected.subjectVersionCode());
        var dimensions = resolveDimensions(selected, plan);
        var proof = publicationProof(definition, binding.standard(), subjectSource, selected.auxiliaryVersionNo(),
            dimensions, plan);
        var results = proof.putArray("samples");
        for (Sample sample : registered) {
            var result = results.addObject().put("sampleCode", sample.code())
                .put("versionNo", Integer.toString(sample.versionNo())).put("sampleSha256", sample.sha256())
                .putObject("result");
            appendTrialResult(result, sample, plan, subjectSource, dimensions, targets);
        }
        return proof;
    }

    /** 发布凭据共用同一来源投影，资产与期间各自生成实际样例结果。 */
    static ObjectNode publicationProof(JsonNode definition, AccountingStandard standard,
        PlatformTrialSubjectSource subjectSource, String auxiliaryVersion,
        List<AuxiliaryPresetVersionService.Item> dimensions, Resolved plan) {
        var proof = JSON.createObjectNode()
            .put("definitionSha256", AccountingRulePresetSources.trialDefinitionDigest(definition))
            .put("eventTypeId", definition.path("eventTypeId").textValue())
            .put("typeVersionId", definition.path("typeVersionId").textValue());
        var dependencies = proof.putObject("dependencies");
        dependencies.putArray("subjects").addObject().put("accountingStandard", standard.name())
            .put("year", subjectSource.version().year()).put("versionCode", subjectSource.version().versionCode())
            .put("sourceRevision", subjectSource.version().sourceRevision());
        var types = dependencies.putArray("auxiliaryTypes");
        for (var item : dimensions) {
            types.addObject().put("versionNo", auxiliaryVersion).put("dimCode", item.dimCode());
        }
        dependencies.putObject("template").put("presetId", plan.template().presetId())
            .put("versionNo", plan.template().sourceVersionNo()).put("sourceRevision", plan.template().sourceRevision());
        var mappings = dependencies.putArray("mappings");
        for (var mapping : plan.mappings()) {
            mappings.addObject().put("recordType", mapping.recordType()).put("presetId", mapping.presetId())
                .put("versionNo", mapping.versionNo()).put("sourceRevision", mapping.sourceRevision());
        }
        return proof;
    }

    private List<AuxiliaryPresetVersionService.Item> resolveDimensions(CatalogSelection selected, Resolved plan) {
        boolean required = plan.mappings().stream().anyMatch(mapping -> "AUX_MAPPING_PRESET".equals(mapping.recordType()))
            || plan.plan().entries().values().stream().anyMatch(entry -> !entry.auxiliaryRoles().isEmpty());
        if (selected.dimensionCodes().isEmpty()) {
            if (required) throw invalidCatalogs();
            return List.of();
        }
        var version = auxiliaryTypes.readForPlatformRuleTrial(selected.auxiliaryVersionNo());
        var matching = version.items().stream().filter(item -> selected.dimensionCodes().contains(item.dimCode())).toList();
        // 样例值可以合成，维度身份须出自本次锁定的05发布版，否则解释口径无法复现。
        if (matching.size() != selected.dimensionCodes().size()) throw invalidCatalogs();
        return matching;
    }

    private static void appendTrialResult(ObjectNode result, Sample sample, Resolved plan,
        PlatformTrialSubjectSource subjects, List<AuxiliaryPresetVersionService.Item> dimensions, TrialTargets targets) {
        var groups = result.putArray("groups");
        if (sample.priorStage() == PlatformRuleTrialSamples.PriorStage.MISSING) {
            // 缺前序时不执行利润分配表达式，避免把未经确认的利润余额用于预计凭证。
            result.put("outcome", "MISSING_PRIOR_STAGE").put("failureReason", "MISSING_PRIOR_STAGE");
            return;
        }
        var budget = new Budget();
        var projection = targets.resolve(sample, plan, subjects, dimensions, budget);
        if (projection == null || projection.event() == null
            || !YearMonth.of(subjects.version().year(), sample.month()).atEndOfMonth().equals(projection.event().accountingDate())
            || subjects.subjects().stream().noneMatch(subject -> subject.subjectCode().equals(projection.sourceSubjectCode()))) {
            throw invalidCatalogs();
        }
        var calculation = AccountingRuleTrial.calculateCarryForward(plan.plan(), projection.event(), budget);
        calculation.requireBalanced();
        result.put("outcome", calculation.allTargetsZero() ? "ZERO_EFFECT" : "BALANCED")
            .put("sourceSubjectCode", projection.sourceSubjectCode());
        // 从解释器的实际分录生成证据，再与登记样例核对。原币金额沿样例来源保留。
        for (var group : calculation.groups()) {
            var entries = groups.addObject().put("groupKey", group.key())
                .put("difference", group.difference().toPlainString()).putArray("entries");
            for (var line : group.lines()) {
                var target = line.target();
                if (!sample.sha256().equals(target.sourceEvidenceRef()) || subjects.subjects().stream()
                    .noneMatch(subject -> subject.subjectCode().equals(target.subjectKey()))) throw invalidCatalogs();
                var row = entries.addObject().put("subjectCode", target.subjectKey()).put("direction", line.side().name())
                    .put("currencyCode", target.currencyCode()).put("functionalAmount", line.functionalAmount().toPlainString())
                    .put("originalAmount", target.originalAmount().toPlainString());
                var auxiliary = row.putArray("auxiliaryValues");
                for (var value : target.auxiliaryValues()) {
                    auxiliary.addObject().put("dimensionCode", value.dimCode()).put("sampleValueKey", value.valueKey());
                }
            }
        }
    }

    private static IllegalArgumentException invalidCatalogs() {
        return new IllegalArgumentException("平台规则试算缺少确切公共科目、辅助维度或样例来源");
    }

    private static CarryForwardBinding binding(JsonNode compatibility) {
        String standardCode = compatibility.path("accountingStandard").textValue();
        if (!"small".equals(standardCode) && !"enterprise".equals(standardCode)) {
            throw new IllegalArgumentException("平台期间规则须声明实际会计准则");
        }
        return new CarryForwardBinding(AccountingStandard.valueOf(standardCode),
            compatibility.path("ruleType").textValue(), compatibility.path("sourceAccount").textValue(),
            compatibility.path("targetAccount").textValue(), compatibility.path("direction").textValue());
    }

    static boolean matchesRegisteredResults(List<Sample> registered, JsonNode proof) {
        JsonNode results = proof == null ? null : proof.path("samples");
        if (results == null || !results.isArray() || results.size() != registered.size()) {
            return false;
        }
        for (int i = 0; i < registered.size(); i++) {
            Sample expected = registered.get(i);
            JsonNode actual = results.get(i);
            if (!expected.code().equals(actual.path("sampleCode").textValue())
                || !Integer.toString(expected.versionNo()).equals(actual.path("versionNo").textValue())
                || !expected.sha256().equals(actual.path("sampleSha256").textValue())
                || !matchesResult(expected, actual.path("result"))) {
                return false;
            }
        }
        return true;
    }

    private static boolean matchesResult(Sample sample, JsonNode result) {
        if (!sample.outcome().name().equals(result.path("outcome").textValue())) return false;
        JsonNode groups = result.path("groups");
        if (!groups.isArray()) return false;
        // 利润分配须等损益结转阶段成立。缺前序时，试算必须指出原因并且没有预计凭证。
        if (sample.outcome() == PlatformRuleTrialSamples.Outcome.MISSING_PRIOR_STAGE) {
            return groups.isEmpty() && "MISSING_PRIOR_STAGE".equals(result.path("failureReason").textValue());
        }
        // 每个登记样例只有一组原始输入，必须核两侧原始目标，不能用净额相同代替。
        if (groups.size() != 1) return false;
        JsonNode group = groups.get(0);
        JsonNode entries = group.path("entries");
        String groupKey = group.path("groupKey").textValue();
        if (groupKey == null || groupKey.isBlank() || !amountEquals(group.path("difference"), BigDecimal.ZERO)
            || !entries.isArray() || entries.size() != 2) {
            return false;
        }
        String sourceAccount = result.path("sourceSubjectCode").textValue();
        String expectedTarget = sample.distributionCode() == null ? sample.profitCode() : sample.distributionCode();
        if (sourceAccount == null || sourceAccount.isBlank() || sourceAccount.equals(expectedTarget)
            || sample.distributionCode() != null && !sample.profitCode().equals(sourceAccount)) return false;
        var closeDirection = sample.closeDirection();
        var counterDirection = sample.sourceDirection();
        return matchesEntry(entries.get(0), sourceAccount, closeDirection, sample)
                && matchesEntry(entries.get(1), expectedTarget, counterDirection, sample)
            || matchesEntry(entries.get(1), sourceAccount, closeDirection, sample)
                && matchesEntry(entries.get(0), expectedTarget, counterDirection, sample);
    }

    private static boolean matchesEntry(JsonNode row, String subjectCode, AccountingRuleTrial.Side side, Sample sample) {
        return subjectCode.equals(row.path("subjectCode").textValue()) && side.name().equals(row.path("direction").textValue())
            && sample.currencyCode().equals(row.path("currencyCode").textValue())
            && amountEquals(row.path("functionalAmount"), sample.amount())
            && amountEquals(row.path("originalAmount"), sample.amount());
    }

    private static boolean amountEquals(JsonNode value, BigDecimal amount) {
        String text = value.textValue();
        return text != null && text.matches("(?:0|[1-9][0-9]{0,11})(?:\\.[0-9]{1,6})?")
            && amount.compareTo(new BigDecimal(text)) == 0;
    }
}
