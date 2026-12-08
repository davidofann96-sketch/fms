package com.fms.voucher;

import com.fasterxml.jackson.databind.JsonNode;
import com.fms.auxiliary.AuxiliaryPresetVersionService;
import com.fms.common.exception.BusinessException;
import com.fms.subject.AccountingSubjectService;
import com.fms.tenant.AccountingStandard;
import com.fms.voucher.AccountingRuleExpression.Field;
import com.fms.voucher.AccountingRuleExpression.Grain;
import com.fms.voucher.AccountingRuleExpression.Schema;
import com.fms.voucher.AccountingRuleExpression.Scope;
import com.fms.voucher.AccountingRuleExpression.Type;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** 07平台映射发布与确切版本消费共用的正文合同。 */
@Component
final class PlatformAccountingMappingDefinition {
    private final AccountingEventTypeCatalog catalog;
    private final AccountingSubjectService subjects;
    private final AuxiliaryPresetVersionService auxiliaryTypes;

    PlatformAccountingMappingDefinition(AccountingEventTypeCatalog catalog, AccountingSubjectService subjects,
                                        AuxiliaryPresetVersionService auxiliaryTypes) {
        this.catalog = catalog;
        this.subjects = subjects;
        this.auxiliaryTypes = auxiliaryTypes;
    }

    record Mapping(AccountingStandard standard, String roleKey, JsonNode conditions, Target target) { }

    sealed interface Target permits SubjectTarget, AuxiliaryTarget { }

    record DisposalGainLoss(String gainSubjectCode, String lossSubjectCode) { }

    record SubjectTarget(int subjectYear, String subjectVersionCode, String mode, String subjectCode,
                         String sourceScopeKind, String sourceScopeSubjectCode, DisposalGainLoss disposalGainLoss) implements Target {
        SubjectTarget(int subjectYear, String subjectVersionCode, String mode, String subjectCode,
                      String sourceScopeKind, String sourceScopeSubjectCode) {
            this(subjectYear, subjectVersionCode, mode, subjectCode, sourceScopeKind, sourceScopeSubjectCode, null);
        }
    }

    record AuxiliaryTarget(String auxiliaryVersionNo, String dimensionCode, String sourceDimensionCode) implements Target { }

    private enum MappingEvent {
        PERIOD_FORWARD, ASSET_POSTING, ASSET_DEPRECIATION, ASSET_DISPOSAL, FUND_RECEIPT, FUND_PAYMENT, FUND_TRANSFER;

        PlatformFundTrialFacts.Action fundAction() {
            return switch (this) {
                case FUND_RECEIPT -> PlatformFundTrialFacts.Action.RECEIPT;
                case FUND_PAYMENT -> PlatformFundTrialFacts.Action.PAYMENT;
                case FUND_TRANSFER -> PlatformFundTrialFacts.Action.TRANSFER;
                default -> throw invalid("映射未绑定登记的资金业务场景");
            };
        }
    }
    static final String DISPOSAL_GAIN_LOSS_SCOPE = "ASSET_DISPOSAL_DISPOSAL_GAIN_LOSS";
    private static final Set<String> DISPOSAL_SUBJECT_SCOPES = Set.of(
        "ASSET_DISPOSAL_ORIGINAL_VALUE", "ASSET_DISPOSAL_ACCUMULATED_DEPRECIATION", "ASSET_DISPOSAL_CLEARING",
        DISPOSAL_GAIN_LOSS_SCOPE, "ASSET_DISPOSAL_RECEIVABLE", "ASSET_DISPOSAL_PAYABLE", "ASSET_DISPOSAL_BANK");

    Mapping parse(String recordType, JsonNode definition) {
        return parse(recordType, definition, MappingEvent.PERIOD_FORWARD);
    }

    /** 资产试算只消费确切资产事件模型，期间路径仍由原 parse() 校验。 */
    Mapping parseForAssetPosting(String recordType, JsonNode definition) {
        return parse(recordType, definition, MappingEvent.ASSET_POSTING);
    }

    Mapping parseForAssetDepreciation(String recordType, JsonNode definition) {
        return parse(recordType, definition, MappingEvent.ASSET_DEPRECIATION);
    }

    Mapping parseForAssetDisposal(String recordType, JsonNode definition) {
        return parse(recordType, definition, MappingEvent.ASSET_DISPOSAL);
    }

    Mapping parseForFundTrial(String recordType, JsonNode definition, PlatformFundTrialFacts.Action action) {
        if (action == null) throw invalid("映射未绑定登记的资金业务场景");
        return parse(recordType, definition, MappingEvent.valueOf("FUND_" + action.name()));
    }

    Mapping parseForInitialization(AccountingRulePresetSources.InitializationScenario scenario,
        AccountingRulePresetSources.MappingSource source) {
        var model = switch (scenario) {
            case ASSET_POSTING -> MappingEvent.ASSET_POSTING;
            case ASSET_DEPRECIATION -> MappingEvent.ASSET_DEPRECIATION;
            case ASSET_SALE, ASSET_SCRAP -> MappingEvent.ASSET_DISPOSAL;
            case FUND_RECEIPT -> MappingEvent.FUND_RECEIPT;
            case FUND_PAYMENT -> MappingEvent.FUND_PAYMENT;
            case FUND_TRANSFER -> MappingEvent.FUND_TRANSFER;
        };
        return parse(source.recordType(), source.definition(), model);
    }

    private Mapping parse(String recordType, JsonNode definition, MappingEvent model) {
        requireObject(definition, 6, "平台映射定义");
        String eventTypeId = positiveId(definition, "eventTypeId");
        String typeVersionId = positiveId(definition, "typeVersionId");
        var fields = switch (model) {
            case PERIOD_FORWARD -> periodForwardFields(eventTypeId, typeVersionId);
            case ASSET_POSTING -> assetFields(eventTypeId, typeVersionId, catalog.requireAssetPostingTrialVersion());
            case ASSET_DEPRECIATION -> assetFields(eventTypeId, typeVersionId, catalog.requireAssetDepreciationTrialVersion());
            case ASSET_DISPOSAL -> AccountingEventTypeCatalog.trialEffectFields(
                assetFields(eventTypeId, typeVersionId, catalog.requireAssetDisposalTrialVersion()));
            case FUND_RECEIPT, FUND_PAYMENT, FUND_TRANSFER -> {
                var event = catalog.requireFundTrialVersion(model.fundAction());
                var version = event.versions().getFirst();
                requireEventVersion(eventTypeId, typeVersionId, event.eventTypeId(), version.typeVersionId());
                yield AccountingEventTypeCatalog.trialEffectFields(version.fields());
            }
        };
        AccountingStandard standard = switch (requiredText(definition, "accountingStandard")) {
            case "small" -> AccountingStandard.small;
            case "enterprise" -> AccountingStandard.enterprise;
            default -> throw invalid("平台映射会计准则无效");
        };
        String roleKey = requiredText(definition, "roleKey");
        JsonNode targetNode = definition.path("target");
        Target target = switch (recordType) {
            case "SUBJECT_MAPPING_PRESET" -> subjectTarget(targetNode, standard, roleKey, model);
            case "AUX_MAPPING_PRESET" -> auxiliaryTarget(targetNode);
            case null, default -> throw invalid("平台映射类型未登记");
        };
        JsonNode conditions = definition.path("conditions");
        validateConditions(conditions, fields);
        if (model == MappingEvent.ASSET_DISPOSAL) dispositionMethod(conditions);
        return new Mapping(standard, roleKey, conditions.deepCopy(), target);
    }

    static String dispositionMethod(JsonNode conditions) {
        var methods = new java.util.HashSet<String>();
        collectConjunctiveMethods(conditions, methods);
        if (methods.size() != 1) throw invalid("处置映射条件须精确绑定唯一处置方式");
        return methods.iterator().next();
    }

    private static void collectConjunctiveMethods(JsonNode node, Set<String> methods) {
        JsonNode arguments = node.path("arguments");
        if ("AND".equals(node.path("operator").textValue())) {
            // 只从强制成立的合取读取方式；OR 或 NOT 内出现方式不能限定整条映射。
            for (JsonNode child : arguments) collectConjunctiveMethods(child, methods);
        } else if ("EQ".equals(node.path("operator").textValue()) && arguments.size() == 2) {
            JsonNode field = arguments.path(0);
            JsonNode literal = arguments.path(1);
            String value = literal.path("value").textValue();
            if ("HEADER".equals(field.path("scope").textValue()) && "disposalMethod".equals(field.path("fieldCode").textValue())
                && "TEXT".equals(literal.path("type").textValue()) && ("出售".equals(value) || "报废".equals(value))) {
                methods.add(value);
            }
        }
    }

    private static List<AccountingEventTypeCatalog.FieldView> assetFields(String eventTypeId, String typeVersionId,
        AccountingEventTypeCatalog.AssetTrialVersion event) {
        // 仅限平台发布试算。企业是否接收由事件目录的正式接收资格决定。
        requireEventVersion(eventTypeId, typeVersionId, event.eventTypeId(), event.typeVersionId());
        return event.fields();
    }

    private List<AccountingEventTypeCatalog.FieldView> periodForwardFields(String eventTypeId, String typeVersionId) {
        var event = catalog.requirePeriodForwardVersion();
        requireEventVersion(eventTypeId, typeVersionId, Long.toString(event.eventTypeId()), Long.toString(event.typeVersionId()));
        return catalog.listSelectable().types().stream()
            .filter(type -> eventTypeId.equals(type.eventTypeId()))
            .flatMap(type -> type.versions().stream())
            .filter(candidate -> typeVersionId.equals(candidate.typeVersionId()))
            .findFirst().orElseThrow(() -> invalid("平台映射使用的确切事件版本当前不可选")).fields();
    }

    private static void requireEventVersion(String eventTypeId, String typeVersionId,
                                            String knownEventTypeId, String knownTypeVersionId) {
        if (!eventTypeId.equals(knownEventTypeId) || !typeVersionId.equals(knownTypeVersionId)) {
            throw invalid("平台映射须绑定已登记并具备会计字段模型的确切事件版本");
        }
    }

    /** 由发布事务调用。04、05锁读确切公共版，使发布依据对应本次事务实际核验的目录。 */
    void validateForPublication(String recordType, JsonNode definition) {
        requireObject(definition, 6, "平台映射定义");
        String eventTypeId = positiveId(definition, "eventTypeId");
        boolean periodForward = catalog.listSelectable().types().stream()
            .anyMatch(type -> "PERIOD_CARRY_FORWARD".equals(type.eventTypeCode()) && eventTypeId.equals(type.eventTypeId()));
        Mapping mapping;
        var fundAction = catalog.fundTrialAction(eventTypeId);
        if (fundAction != null) {
            mapping = parseForFundTrial(recordType, definition, fundAction);
        } else if (periodForward) {
            mapping = parse(recordType, definition);
        } else if (catalog.isAssetDepreciationType(eventTypeId)) {
            mapping = parseForAssetDepreciation(recordType, definition);
        } else if (catalog.isAssetDisposalType(eventTypeId)) {
            mapping = parseForAssetDisposal(recordType, definition);
        } else {
            mapping = parseForAssetPosting(recordType, definition);
        }
        switch (mapping.target()) {
            case SubjectTarget target -> validateSubject(mapping.standard(), target);
            case AuxiliaryTarget target -> {
                var version = auxiliaryTypes.readForPlatformRuleTrial(target.auxiliaryVersionNo());
                // 公共版本证明稳定维度类型，具体启用状态和辅助值由采用及执行按本企业务事实核验。
                for (String code : new String[] {target.dimensionCode(), target.sourceDimensionCode()}) {
                    if (version.items().stream().filter(item -> code.equals(item.dimCode())).count() != 1) {
                        throw unavailable("平台辅助映射维度在确切05公共版本中无法唯一定位");
                    }
                }
            }
        }
    }

    private static SubjectTarget subjectTarget(JsonNode target, AccountingStandard standard, String roleKey,
                                               MappingEvent model) {
        requireObject(target, 4, "平台科目映射目标");
        JsonNode year = target.path("subjectYear");
        if (!year.isIntegralNumber() || !year.canConvertToInt() || year.intValue() < 1 || year.intValue() > 9999) {
            throw invalid("平台科目映射年度无效");
        }
        String version = requiredText(target, "subjectVersionCode");
        String mode = requiredText(target, "mode");
        if (model != MappingEvent.PERIOD_FORWARD) {
            JsonNode scope = target.path("sourceScope");
            String kind = requiredText(scope, "kind");
            boolean disposalGainLoss = model == MappingEvent.ASSET_DISPOSAL && DISPOSAL_GAIN_LOSS_SCOPE.equals(kind);
            requireObject(scope, disposalGainLoss ? 3 : 1, "事件科目来源");
            boolean correctScope = switch (model) {
                case ASSET_POSTING -> isAssetPostingSubjectScope(kind);
                case ASSET_DEPRECIATION -> isAssetDepreciationSubjectScope(kind);
                case ASSET_DISPOSAL -> DISPOSAL_SUBJECT_SCOPES.contains(kind);
                case FUND_RECEIPT, FUND_PAYMENT, FUND_TRANSFER ->
                    PlatformFundTrialFacts.scopeByRole(model.fundAction()).containsValue(kind);
                case PERIOD_FORWARD -> false;
            };
            if (!"EVENT_SOURCE_SUBJECT".equals(mode) || !correctScope) {
                throw invalid("资产事件科目须使用该事件已登记的来源范围");
            }
            var gainLoss = disposalGainLoss
                ? new DisposalGainLoss(requiredText(scope, "gainSubjectCode"), requiredText(scope, "lossSubjectCode")) : null;
            return new SubjectTarget(year.intValue(), version, mode, null, kind, null, gainLoss);
        }
        String profit = standard == AccountingStandard.small ? "3103" : "4103";
        if ("CARRY_COUNTERPART".equals(roleKey) && "FIXED_SUBJECT".equals(mode)) {
            String code = requiredText(target, "subjectCode");
            if (code.matches("[0-9]{4}(?:[0-9]{2}){0,3}")) {
                return new SubjectTarget(year.intValue(), version, mode, code, null, null);
            }
            throw invalid("结转对方科目须使用同准则的本年利润或利润分配科目");
        }
        if (!"CARRY_SOURCE".equals(roleKey) || !"EVENT_SOURCE_SUBJECT".equals(mode)) {
            throw invalid("期间结转科目角色与目标模式不匹配");
        }
        // 来源科目只能按已冻结原行取值。这里只固定准则、版码和允许的来源范围。
        JsonNode scope = target.path("sourceScope");
        String kind = requiredText(scope, "kind");
        if ("PROFIT_LOSS_CATEGORY".equals(kind)) {
            requireObject(scope, 1, "结转来源范围");
            return new SubjectTarget(year.intValue(), version, mode, null, kind, null);
        }
        if ("EXACT_SUBJECT".equals(kind)) {
            requireObject(scope, 2, "结转来源范围");
            String code = requiredText(scope, "subjectCode");
            if (profit.equals(code)) return new SubjectTarget(year.intValue(), version, mode, null, kind, code);
        }
        throw invalid("结转来源范围须为损益类别或同准则的本年利润科目");
    }

    private static AuxiliaryTarget auxiliaryTarget(JsonNode target) {
        String mode = requiredText(target, "mode");
        if ("FIXED_VALUE".equals(mode)) {
            throw unavailable("05当前无可发布固定辅值的公共来源");
        }
        requireObject(target, 4, "平台辅助映射目标");
        if (!"EVENT_SOURCE_VALUE".equals(mode)) throw invalid("平台辅助映射目标模式无效");
        return new AuxiliaryTarget(positiveId(target, "auxiliaryVersionNo"), requiredText(target, "dimensionCode"),
            requiredText(target, "sourceDimensionCode"));
    }

    static void requireDisposalGainLossSubjects(SubjectTarget target,
        AccountingSubjectService.PlatformTrialSubjectSource source) {
        var selection = target.disposalGainLoss();
        if (!DISPOSAL_GAIN_LOSS_SCOPE.equals(target.sourceScopeKind()) || selection == null || source == null
            || target.subjectYear() != source.version().year() || !target.subjectVersionCode().equals(source.version().versionCode())) {
            throw unavailable("资产处置收益、损失须共同绑定确切04年度版");
        }
        for (String code : List.of(selection.gainSubjectCode(), selection.lossSubjectCode())) {
            var matches = source.subjects().stream().filter(subject -> code.equals(subject.subjectCode())).toList();
            if (matches.size() != 1 || !"损益".equals(matches.getFirst().category())) {
                throw unavailable("资产处置损益科目未在确切04版内唯一定位到启用的损益末级");
            }
        }
    }

    private void validateSubject(AccountingStandard standard, SubjectTarget target) {
        var source = subjects.readForPlatformRuleTrial(standard, target.subjectYear(), target.subjectVersionCode());
        if (target.disposalGainLoss() != null) {
            requireDisposalGainLossSubjects(target, source);
            return;
        }
        // 先锁定确切公共版。两侧科目取值及分录方向在资产规则按登记样例试算时核验。
        if (isAssetPostingSubjectScope(target.sourceScopeKind())
            || isAssetDepreciationSubjectScope(target.sourceScopeKind())
            || target.sourceScopeKind() != null && DISPOSAL_SUBJECT_SCOPES.contains(target.sourceScopeKind())
            || Arrays.stream(PlatformFundTrialFacts.Role.values())
                .anyMatch(role -> role.sourceScope().equals(target.sourceScopeKind()))) return;
        if ("PROFIT_LOSS_CATEGORY".equals(target.sourceScopeKind())) {
            if (source.subjects().stream().noneMatch(subject -> "损益".equals(subject.category())
                && ("借".equals(subject.direction()) || "贷".equals(subject.direction())))) {
                throw unavailable("确切04公共版本没有启用末级损益科目");
            }
            return;
        }
        String code = "FIXED_SUBJECT".equals(target.mode()) ? target.subjectCode() : target.sourceScopeSubjectCode();
        if (source.subjects().stream().filter(subject -> code.equals(subject.subjectCode())).count() != 1) {
            throw unavailable("平台科目映射在确切04公共版本中无法唯一定位启用末级科目");
        }
        String profit = standard == AccountingStandard.small ? "3103" : "4103";
        if ("FIXED_SUBJECT".equals(target.mode()) && !profit.equals(code)
            && !isInDistributionTree(distributionRoot(standard), code, source.parentBySubjectCode()::get)) {
            throw unavailable("对方科目不在所选准则的利润分配科目树内");
        }
    }

    private static boolean isAssetPostingSubjectScope(String kind) {
        return "ASSET_CATEGORY_SUBJECT".equals(kind) || "ASSET_CONFIRMED_COUNTERPART".equals(kind);
    }

    private static boolean isAssetDepreciationSubjectScope(String kind) {
        return "ASSET_DEPRECIATION_EXPENSE".equals(kind) || "ASSET_DEPRECIATION_ACCUMULATED".equals(kind);
    }

    static String distributionRoot(AccountingStandard standard) {
        return standard == AccountingStandard.small ? "3104" : "4104";
    }

    static boolean isInDistributionTree(String root, String target, Function<String, String> parentOf) {
        // 04 最多四级，归属以同版中的实际父码为证。
        String code = target;
        for (int level = 0; level < 4; level++) {
            String parent = parentOf.apply(code);
            if (parent == null) return false;
            if (root.equals(code)) return parent.isEmpty();
            if (parent.isBlank()) return false;
            code = parent;
        }
        return false;
    }

    private static void validateConditions(JsonNode conditions, List<AccountingEventTypeCatalog.FieldView> versionFields) {
        var fields = new HashMap<Field, Type>();
        var lines = new HashMap<String, Type>();
        for (var registered : versionFields) {
            Type type = switch (registered.dataType()) {
                case "DECIMAL", "INTEGER" -> Type.AMOUNT;
                case "STRING", "ID" -> Type.TEXT;
                case "DATE" -> Type.DATE;
                case "BOOLEAN" -> Type.BOOLEAN;
                default -> null;
            };
            if (type == null) continue;
            Scope scope = Scope.valueOf(registered.scope());
            fields.put(new Field(scope, registered.fieldCode()), type);
            if (scope == Scope.LINE) {
                lines.put(registered.fieldCode(), type);
                // 独立映射尚无确定分组。消费方按确切分录粒度和实际声明分组重编译条件。
                fields.putIfAbsent(new Field(Scope.GROUP, registered.fieldCode()), type);
            }
        }
        var schema = new Schema(Map.copyOf(fields), Map.of("lines", Map.copyOf(lines)));
        var expression = AccountingRuleExpressionDecoder.decode(conditions);
        for (Grain grain : Grain.values()) {
            try {
                AccountingRuleExpression.compile(expression, Type.BOOLEAN, grain, schema);
                return;
            } catch (BusinessException invalidForGrain) {
                // 在独立发布时只证明存在合法粒度。实际命中须按规则版的粒度与分组核验。
            }
        }
        throw invalid("平台映射条件须为布尔表达式且只读取确切事件版本可见字段及适用粒度");
    }

    private static void requireObject(JsonNode object, int size, String label) {
        if (object == null || !object.isObject() || object.size() != size) throw invalid(label + "结构无效");
    }

    private static String requiredText(JsonNode object, String field) {
        String value = object.path(field).textValue();
        if (value == null || value.isBlank()) throw invalid("平台映射缺少有效字段 " + field);
        return value;
    }

    private static String positiveId(JsonNode object, String field) {
        String value = requiredText(object, field);
        if (value.matches("[1-9][0-9]{0,18}")) {
            try {
                Long.parseLong(value);
                return value;
            } catch (NumberFormatException invalidId) {
                // 文本身份必须与现有事件和公共版本的正长整型口径一致。
            }
        }
        throw invalid("平台映射字段 " + field + "须为正数十进制字符串");
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(2403, message, HttpStatus.BAD_REQUEST);
    }

    private static BusinessException unavailable(String message) {
        return new BusinessException(52033, message, HttpStatus.CONFLICT);
    }
}
