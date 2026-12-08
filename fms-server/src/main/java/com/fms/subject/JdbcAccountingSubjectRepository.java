package com.fms.subject;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.auxiliary.AuxiliaryRuleDefinition;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.SubjectReferenceReadScope;
import com.fms.tenant.TenantTableRouteService.SubjectViewAction;
import com.fms.tenant.TenantTableRouteService.SubjectViewScope;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantTableRouteService.SubjectVersionManageScope;
import org.springframework.http.HttpStatus;
import com.fms.tenant.TenantTableRouteService.SubjectVersionSummaryScope;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.tenant.TenantTableRouteService.ExternalAccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.ReportReadScope;
import com.fms.tenant.TenantTableRouteService.ReportWriteScope;
import com.fms.subject.AccountingSubjectVersionMapper.SystemSubjectPresetVersionRow;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

/**
 * test/验收环境的科目持久化仓储，确保科目版本、科目和变更记录在服务重启后保持不变。
 */
@Repository
@Profile("test")
public class JdbcAccountingSubjectRepository extends InMemoryAccountingSubjectRepository {

    private final AccountingSubjectMapper subjectSummaries;
    private final AccountingSubjectVersionMapper subjectVersions;
    private final TenantTableRouteService routes;
    private final ObjectMapper objectMapper;

    public JdbcAccountingSubjectRepository(AccountingSubjectMapper subjectSummaries,
        AccountingSubjectVersionMapper subjectVersions, TenantTableRouteService routes, ObjectMapper objectMapper) {
        this.subjectSummaries = Objects.requireNonNull(subjectSummaries);
        this.subjectVersions = Objects.requireNonNull(subjectVersions);
        this.routes = Objects.requireNonNull(routes);
        this.objectMapper = Objects.requireNonNull(objectMapper);
    }

    @Override
    public synchronized SubjectViewRead readSubjectView(String tenantCode, int year, String versionCode,
        SubjectViewAction action) {
        String requestedVersionCode = versionCode == null || versionCode.isBlank() ? null : versionCode.trim();
        try (SubjectViewScope scope = routes.currentSubjectView(tenantCode, action)) {
            if (tenantCode == null || scope.getTenantCode() == null
                || !scope.getTenantCode().equalsIgnoreCase(tenantCode)) {
                throw new TenantLifecycleFenceException("科目读取租户与当前路由不一致");
            }
            boolean yearRelationExists = subjectSummaries.countSubjectViewYearRelations(scope, year) > 0;
            if (!yearRelationExists) return new SubjectViewRead(false, List.of(), List.of());

            List<AccountingSubjectVersionSummaryRow> versionRows =
                subjectSummaries.findSubjectViewVersionTargets(scope, year, requestedVersionCode);
            List<String> versionCodes = versionRows.stream().map(row -> {
                row.toConfig(scope.getTenantCode(), year);
                if (requestedVersionCode == null && (!"启用".equals(row.status())
                    || !Integer.valueOf(year).equals(row.activeYear())
                    || !AccountingSubjectVersionConfig.ACTIVE.equals(row.lifecycleStatus()))) {
                    throw new TenantLifecycleFenceException("科目年度启用关系与版本生命周期不一致");
                }
                if (requestedVersionCode != null && !requestedVersionCode.equals(row.versionCode())) {
                    throw new IllegalStateException("科目版本编码读取不匹配");
                }
                return row.versionCode();
            }).toList();
            List<AccountingSubjectRecord> subjects = versionCodes.size() == 1
                ? subjectSummaries.findSubjectViewSubjects(scope, year, versionCodes.get(0)).stream()
                    .map(row -> record(scope.getTenantCode(), row)).toList()
                : List.of();
            if (versionRows.size() != 1) return new SubjectViewRead(yearRelationExists, versionCodes, subjects);
            var version = versionRows.getFirst();
            var relation = new AccountingSubjectTreeResponse.VersionRelation(year, version.versionCode(),
                version.status(), version.effectiveYears(), version.originYear(), version.originalCreatedAtIso(),
                version.originalYearCreatedAtIso());
            Map<String, Boolean> rules = Map.of();
            if (!subjects.isEmpty() && (action == SubjectViewAction.TREE || action == SubjectViewAction.EXPORT)) {
                rules = auxiliaryRulePresence(scope, version.versionCode(), subjects);
            }
            return new SubjectViewRead(yearRelationExists, versionCodes, subjects, rules, relation);
        }
    }

    @Override
    public synchronized List<EnableVersionSnapshot> findEnableVersionSnapshots(SubjectViewScope scope, int year,
        String versionCode) {
        var rows = subjectSummaries.findSubjectViewVersionTargets(scope, year, versionCode);
        String tenantCode = scope.getTenantCode();
        return rows.stream().map(row -> {
            var config = row.toConfig(tenantCode, year);
            if (versionCode == null && (!"启用".equals(row.status()) || !Integer.valueOf(year).equals(row.activeYear()))
                || versionCode != null && !versionCode.equals(row.versionCode())) {
                throw new TenantLifecycleFenceException("年度版本预检读取对象不一致");
            }
            var subjects = rows.size() == 1 ? subjectSummaries.findSubjectViewSubjects(scope, year, row.versionCode())
                .stream().map(subject -> record(tenantCode, subject)).toList() : List.<AccountingSubjectRecord>of();
            return new EnableVersionSnapshot(config, subjects);
        }).toList();
    }

    @Override
    public synchronized DeleteVersionFacts findDeleteVersionFacts(SubjectViewScope scope, AccountingSubjectRecord subject) {
        if (scope == null || subject == null || !scope.getTenantCode().equals(subject.tenantCode())) {
            throw new TenantLifecycleFenceException("科目删除预检目标不一致");
        }
        return subjectSummaries.findDeleteVersionFacts(scope, subject.year(), subject.versionCode(), subject.subjectId());
    }

    private Map<String, Boolean> auxiliaryRulePresence(SubjectViewScope scope, String versionCode,
        List<AccountingSubjectRecord> subjects) {
        var rows = subjectSummaries.findSubjectViewAuxiliaryScopes(scope, versionCode);
        if (rows == null) throw new TenantLifecycleFenceException("科目辅助规则读取结果缺失");
        Set<String> initialScopes = new HashSet<>();
        Set<String> voucherScopes = new HashSet<>();
        boolean complete = true;
        for (var row : rows) {
            if (row == null || !versionCode.equals(row.versionCode())) {
                complete = false;
                continue;
            }
            try {
                String subjectScope = auxiliarySubjectScope(row.subjectScope());
                Set<String> businesses = auxiliaryBusinesses(row.businessesJson());
                if (businesses.contains("期初")) initialScopes.add(subjectScope);
                if (businesses.contains("凭证")) voucherScopes.add(subjectScope);
            } catch (TenantLifecycleFenceException malformedRule) {
                // 仅降级本次读取的规则原值；授权、连接、SQL 执行失败仍由固定入口拒绝。
                complete = false;
            }
        }
        Map<String, Boolean> presence = new HashMap<>();
        for (var subject : subjects) {
            boolean matched = matchesAuxiliary(subject, initialScopes, voucherScopes);
            if (matched || complete) presence.put(subject.subjectCode(), matched);
        }
        return presence;
    }

    private String auxiliarySubjectScope(String source) {
        if (source == null || source.isBlank()) throw new TenantLifecycleFenceException("辅助规则科目范围缺失");
        return source.trim();
    }

    private Set<String> auxiliaryBusinesses(String json) {
        Set<String> businesses = readStringArray(json, "辅助规则适用业务");
        if (businesses.stream().anyMatch(value -> !Set.of("期初", "凭证").contains(value))) {
            throw new TenantLifecycleFenceException("辅助规则适用业务包含未知值");
        }
        return businesses;
    }

    private boolean matchesAuxiliary(AccountingSubjectRecord subject, Set<String> initialScopes,
        Set<String> voucherScopes) {
        String code = subject.subjectCode();
        if (initialScopes.contains(code) || (subject.subjectName() != null && initialScopes.contains(subject.subjectName()))
            || (subject.category() != null && initialScopes.contains(subject.category()))) return true;
        for (int end = 1; end <= code.length(); end++) {
            if (voucherScopes.contains(code.substring(0, end))) return true;
        }
        return false;
    }

    @Override
    public synchronized List<SubjectBusinessReference> findSubjectBusinessReferences(
        SubjectReferenceReadScope scope, int year, String versionCode, List<AccountingSubjectRecord> subjects,
        boolean includeVersionBindings) {
        if (scope == null || year < 0 || versionCode == null || versionCode.isBlank() || subjects == null) {
            throw new TenantLifecycleFenceException("科目引用核验范围无效");
        }
        for (AccountingSubjectRecord subject : subjects) {
            if (subject == null || (year > 0 && subject.year() != year) || !versionCode.equals(subject.versionCode())
                || !scope.getTenantCode().equalsIgnoreCase(subject.tenantCode())) {
                throw new TenantLifecycleFenceException("科目引用核验对象与可信企业版本不一致");
            }
        }
        List<AccountingSubjectMapper.SubjectReferenceSourceRow> rows =
            subjectSummaries.findSubjectReferenceSources(scope, year, versionCode);
        List<SubjectBusinessReference> references = new java.util.ArrayList<>();
        Map<Integer, List<AccountingSubjectMapper.AuxiliarySubjectFact>> ruleSubjects = new HashMap<>();
        for (var row : rows) {
            if ("INTEGRITY_ERROR".equals(row.getMatchMode())) {
                throw new TenantLifecycleFenceException("科目引用来源完整性异常，不能判定科目引用");
            }
            if ("1".equals(row.getVersionBinding())) {
                if (includeVersionBindings) {
                    references.add(new SubjectBusinessReference(row.getReferenceType(),
                        referenceStatus(row), periodClassification(row), true, referenceUse(row), null,
                        List.of(), 0, null, row.getVersionCode()));
                }
                continue;
            }
            if ("AUXILIARY_DEFINITION".equals(row.getMatchMode())) {
                var definition = requireAuxiliaryDefinition(row);
                List<String> matched = canonicalAuxiliaryReferences(scope, definition, subjects, ruleSubjects);
                if (!matched.isEmpty()) {
                    boolean group = definition.scopeKind() == AuxiliaryRuleDefinition.ScopeKind.GROUP;
                    var use = group && "待校验".equals(row.getReferenceStatus())
                        ? ReferenceUse.CURRENT_RULE : referenceUse(row);
                    references.add(new SubjectBusinessReference(row.getReferenceType(), referenceStatus(row),
                        periodClassification(row), false, use, row.getSubjectValue(), matched,
                        group ? definition.scopeRefs().size() : 0, row.getDetails(), row.getVersionCode()));
                }
                continue;
            }
            List<String> codes = referenceCodes(row);
            List<String> matchedCodes = subjects.stream().filter(subject -> matchesReference(row, codes, subject))
                .map(AccountingSubjectRecord::subjectCode).distinct().toList();
            if (!matchedCodes.isEmpty()) {
                ReferenceUse use = referenceUse(row);
                references.add(new SubjectBusinessReference(row.getReferenceType(),
                    referenceStatus(row), periodClassification(row), false, use,
                    use == ReferenceUse.CURRENT_RULE ? auxiliarySubjectScope(row.getSubjectValue()) : null,
                    matchedCodes, 0, null, row.getVersionCode()));
            }
        }
        return List.copyOf(references);
    }

    private static ReferenceUse referenceUse(AccountingSubjectMapper.SubjectReferenceSourceRow row) {
        return row.getMaintenanceUse() == null ? ReferenceUse.UNKNOWN : ReferenceUse.valueOf(row.getMaintenanceUse());
    }

    @Override
    public synchronized DeleteReferences inspectDeleteReferences(SubjectReferenceReadScope scope, AccountingSubjectRecord subject) {
        if (scope == null || subject == null || !scope.getTenantCode().equals(subject.tenantCode())) {
            throw new TenantLifecycleFenceException("科目删除引用目标不一致");
        }
        return inspectDeleteReferenceSources(scope, subject.year(), subject.versionCode(), List.of(subject), false);
    }

    private DeleteReferences inspectDeleteReferenceSources(SubjectReferenceReadScope scope, int year, String versionCode,
        List<AccountingSubjectRecord> subjects, boolean includeVersionBindings) {
        var rows = subjectSummaries.findSubjectReferenceSources(scope, year, versionCode);
        if (rows == null) return DeleteReferences.UNKNOWN;
        Map<Integer, List<AccountingSubjectMapper.AuxiliarySubjectFact>> ruleSubjects = new HashMap<>();
        for (var row : rows) {
            if (row == null || "INTEGRITY_ERROR".equals(row.getMatchMode())
                || "REPORT_HISTORY_UNKNOWN".equals(row.getMatchMode())) continue;
            if ("1".equals(row.getVersionBinding())) {
                if (includeVersionBindings && versionCode.equals(row.getVersionCode())) return DeleteReferences.EXISTS;
                continue;
            }
            try {
                if ("AUXILIARY_DEFINITION".equals(row.getMatchMode())) {
                    if (!canonicalAuxiliaryReferences(scope, requireAuxiliaryDefinition(row), subjects, ruleSubjects).isEmpty()) {
                        return DeleteReferences.EXISTS;
                    }
                    continue;
                }
                var codes = referenceCodes(row);
                if (subjects.stream().anyMatch(subject -> matchesReference(row, codes, subject))) {
                    return DeleteReferences.EXISTS;
                }
            } catch (TenantLifecycleFenceException incompleteSource) {
                // 一个无法解释的来源不抹掉其他来源已核实的引用。
            }
        }
        // 当前查询尚未覆盖所有适用的业务及历史提供方，空结果不能证明零引用。
        return DeleteReferences.UNKNOWN;
    }

    private static AuxiliaryRuleDefinition requireAuxiliaryDefinition(AccountingSubjectMapper.SubjectReferenceSourceRow row) {
        var definition = AuxiliaryRuleDefinition.read(row.getRawJson());
        if (definition == null || row.getSubjectValue() == null) {
            throw new TenantLifecycleFenceException("辅助规则范围缺少原定义或规则身份");
        }
        return definition;
    }

    private List<String> canonicalAuxiliaryReferences(SubjectReferenceReadScope scope,
        AuxiliaryRuleDefinition definition, List<AccountingSubjectRecord> subjects,
        Map<Integer, List<AccountingSubjectMapper.AuxiliarySubjectFact>> yearSubjects) {
        if (definition.scopeKind() == AuxiliaryRuleDefinition.ScopeKind.GROUP) {
            var members = Set.copyOf(definition.scopeRefs());
            if (members.size() < 2 || !members.stream().allMatch(AuxiliaryRuleSubjectScope::isStableSubjectId)) {
                throw new TenantLifecycleFenceException("辅助核算科目组缺少可信成员标识");
            }
            // 待校验规则仍引用已选成员。用已锁企业版本内的稳定ID匹配，成员当前失效时也保留原引用。
            return subjects.stream().filter(subject -> members.contains(requireStableReferenceSubject(subject).toString()))
                .map(AccountingSubjectRecord::subjectCode).distinct().toList();
        }
        if (definition.scopeKind() == AuxiliaryRuleDefinition.ScopeKind.SUBJECT) {
            if (definition.scopeRefs().size() != 1 || !definition.scopeRefs().getFirst().matches("[1-9][0-9]{0,18}")) {
                throw new TenantLifecycleFenceException("辅助规则缺少可信单科目范围");
            }
            final long reference;
            try {
                reference = Long.parseLong(definition.scopeRefs().getFirst());
            } catch (NumberFormatException invalid) {
                throw new TenantLifecycleFenceException("辅助规则缺少可信单科目范围");
            }
            return subjects.stream().filter(subject -> requireStableReferenceSubject(subject).equals(reference))
                .map(AccountingSubjectRecord::subjectCode).distinct().toList();
        }
        Map<Integer, Set<Long>> membersByYear = new HashMap<>();
        var matched = new java.util.ArrayList<String>();
        for (var subject : subjects) {
            Long stableId = requireStableReferenceSubject(subject);
            var members = membersByYear.computeIfAbsent(subject.year(), fiscalYear -> {
                var facts = yearSubjects.computeIfAbsent(fiscalYear,
                    resolvedYear -> subjectSummaries.findReferenceScopeSubjects(scope, resolvedYear, subject.versionCode()));
                return AuxiliaryRuleSubjectScope.resolve(fiscalYear, subject.versionCode(), facts,
                    definition.scopeKind().name(), definition.scopeRefs()).orElseThrow(
                        () -> new TenantLifecycleFenceException("辅助规则完整科目范围无法核实"));
            });
            if (members.contains(stableId)) matched.add(subject.subjectCode());
            else if (!subject.enabled() || !subject.leaf()) {
                throw new TenantLifecycleFenceException("无法按现行科目状态证明历史规则范围没有引用");
            }
        }
        return matched.stream().distinct().toList();
    }

    private static Long requireStableReferenceSubject(AccountingSubjectRecord subject) {
        Long stableId = subject.stableSubjectId();
        if (stableId == null || stableId <= 0) throw new TenantLifecycleFenceException("辅助规则引用缺少科目稳定身份");
        return stableId;
    }

    private boolean matchesReference(AccountingSubjectMapper.SubjectReferenceSourceRow row,
        List<String> codes, AccountingSubjectRecord subject) {
        if (row.getVersionCode() != null && !row.getVersionCode().equals(subject.versionCode())
            && !"REPORT_HISTORY_UNKNOWN".equals(row.getMatchMode())) return false;
        return switch (row.getMatchMode()) {
            case "EXACT" -> codes.stream().anyMatch(subject.subjectCode()::equals);
            case "VOUCHER_MAPPING", "VOUCHER_SNAPSHOT" -> codes.stream().anyMatch(subject.subjectCode()::equals);
            case "REPORT_CURRENT", "REPORT_CURRENT_MAPPING", "REPORT_CURRENT_SUBJECTS", "REPORT_HISTORY",
                "REPORT_HISTORY_UNKNOWN" -> codes.stream()
                .map(String::trim).filter(value -> !value.isEmpty())
                .anyMatch(value -> subject.subjectCode().equals(value) || subject.subjectCode().startsWith(value));
            case "AUXILIARY_SCOPE" -> {
                String normalized = auxiliarySubjectScope(row.getSubjectValue());
                Set<String> businesses = auxiliaryBusinesses(row.getRawJson());
                yield matchesAuxiliary(subject, businesses.contains("期初") ? Set.of(normalized) : Set.of(),
                    businesses.contains("凭证") ? Set.of(normalized) : Set.of());
            }
            default -> throw new TenantLifecycleFenceException("科目引用来源匹配类型未知");
        };
    }

    private List<String> referenceCodes(AccountingSubjectMapper.SubjectReferenceSourceRow row) {
        if (row.getMatchMode() == null) throw new TenantLifecycleFenceException("科目引用来源类型缺失");
        String json = row.getRawJson();
        return switch (row.getMatchMode()) {
            case "EXACT" -> row.getSubjectValue() == null ? List.of() : List.of(row.getSubjectValue());
            case "AUXILIARY_SCOPE", "BINDING", "INTEGRITY_ERROR" -> List.of();
            case "VOUCHER_MAPPING" -> objectStringValues(json, "业务凭证模板科目映射");
            case "VOUCHER_SNAPSHOT" -> snapshotSubjectCodes(row, json);
            case "REPORT_CURRENT", "REPORT_CURRENT_MAPPING", "REPORT_CURRENT_SUBJECTS" ->
                reportCurrentSubjectCodes(row, json);
            case "REPORT_HISTORY" -> reportHistorySubjectCodes(json);
            case "REPORT_HISTORY_UNKNOWN" -> unboundReportHistorySubjectCodes(json);
            default -> throw new TenantLifecycleFenceException("科目引用来源匹配类型未知");
        };
    }

    private List<String> snapshotSubjectCodes(AccountingSubjectMapper.SubjectReferenceSourceRow row, String json) {
        if (json == null) throw new TenantLifecycleFenceException("凭证生成快照科目映射缺失");
        JsonNode root = parseReferenceJson(json, "凭证生成快照");
        if (!root.isObject()) throw new TenantLifecycleFenceException("凭证生成快照结构无效");
        String sourceKind = row.getDetails();
        if (!"ENTRY".equals(sourceKind) && !"MAPPING".equals(sourceKind)) {
            throw new TenantLifecycleFenceException("凭证生成快照来源类型未知");
        }
        if ("ENTRY".equals(sourceKind) && root.has("applications")) {
            JsonNode applications = root.path("applications");
            if (!applications.isArray() || applications.isEmpty()) {
                throw new TenantLifecycleFenceException("手工凭证模板应用史缺失");
            }
            Set<String> codes = new LinkedHashSet<>();
            for (JsonNode application : applications) {
                JsonNode entries = application.path("versionBody").path("template").path("entries");
                if (!entries.isArray() || entries.isEmpty()) {
                    throw new TenantLifecycleFenceException("手工凭证模板应用史缺少分录");
                }
                for (JsonNode entry : entries) {
                    String code = entry.path("subjectCode").textValue();
                    if (code == null || code.isBlank()) {
                        throw new TenantLifecycleFenceException("手工凭证模板应用史科目无法核实");
                    }
                    codes.add(code);
                }
            }
            return List.copyOf(codes);
        }
        JsonNode mapping = root.get("subjectMapping");
        if (mapping == null || mapping.isNull()) throw new TenantLifecycleFenceException("凭证生成快照科目映射缺失");
        return objectStringValues(mapping, "凭证生成快照科目映射");
    }

    private List<String> reportCurrentSubjectCodes(AccountingSubjectMapper.SubjectReferenceSourceRow row,
        String json) {
        if (json == null) {
            JsonNode details = parseReferenceJson(row.getDetails(), "当前报表模板行事实");
            JsonNode formula = details.get("formula");
            if (formula != null && !formula.isNull() && !formula.isTextual()) {
                throw new TenantLifecycleFenceException("当前报表模板行公式格式无效");
            }
            if (formula != null && formula.isTextual() && !formula.asText().isBlank()) return List.of();
            JsonNode itemType = details.get("itemType");
            if (itemType != null && itemType.isTextual()
                && Set.of("文本行", "公式行", "合计行", "小计行").contains(itemType.asText())) return List.of();
            throw new TenantLifecycleFenceException("启用报表模板科目来源缺失");
        }
        JsonNode values = parseReferenceJson(json, "当前报表模板科目来源");
        if (values.isNull()) return List.of();
        return switch (row.getMatchMode()) {
            case "REPORT_CURRENT_MAPPING" -> reportSourceCodes(values, false);
            case "REPORT_CURRENT_SUBJECTS" -> reportSourceCodes(values, true);
            case "REPORT_CURRENT" -> inferCurrentReportSourceCodes(values);
            default -> throw new TenantLifecycleFenceException("当前报表模板科目来源表示类型未知");
        };
    }

    private List<String> inferCurrentReportSourceCodes(JsonNode values) {
        if (!values.isArray()) throw new TenantLifecycleFenceException("当前报表模板科目来源必须为数组");
        if (values.isEmpty()) return List.of();
        boolean allStrings = true;
        boolean allMappings = true;
        for (JsonNode value : values) {
            allStrings &= value.isTextual();
            allMappings &= value.isObject();
        }
        if (allStrings) return reportSourceCodes(values, true);
        if (allMappings) return reportSourceCodes(values, false);
        throw new TenantLifecycleFenceException("当前报表模板科目来源包含混合或未知表示");
    }

    private List<String> reportHistorySubjectCodes(String json) {
        if (json == null) throw new TenantLifecycleFenceException("历史报表模板科目来源未知");
        JsonNode lines = parseReferenceJson(json, "历史报表模板科目来源");
        if (!lines.isArray()) throw new TenantLifecycleFenceException("历史报表模板行快照结构无效");
        List<String> result = new java.util.ArrayList<>();
        for (JsonNode line : lines) {
            if (!line.isObject()) throw new TenantLifecycleFenceException("历史报表模板行快照结构无效");
            String itemType = reportHistoryItemType(line);
            JsonNode mappings = line.get("sourceSubjectMappings");
            if (mappings != null && !mappings.isNull() && !mappings.isArray()) {
                throw new TenantLifecycleFenceException("历史报表模板科目映射格式无效");
            }
            if (mappings != null && mappings.isArray() && !mappings.isEmpty()) {
                result.addAll(reportSourceCodes(mappings, false));
                continue;
            }
            JsonNode subjects = line.get("sourceSubjects");
            if (subjects != null && !subjects.isNull()) {
                result.addAll(reportSourceCodes(subjects, true));
                continue;
            }
            validateReportHistoryFormula(line);
            if ("数据行".equals(itemType) && (mappings == null || mappings.isNull())
                && (subjects == null || subjects.isNull())) {
                throw new TenantLifecycleFenceException("历史报表模板科目来源缺失");
            }
        }
        return List.copyOf(result);
    }

    private List<String> unboundReportHistorySubjectCodes(String json) {
        if (json == null) throw new TenantLifecycleFenceException("未绑定科目版本的历史报表快照缺失");
        JsonNode lines = parseReferenceJson(json, "未绑定科目版本的历史报表快照");
        if (!lines.isArray()) throw new TenantLifecycleFenceException("未绑定科目版本的历史报表快照结构无效");
        for (JsonNode line : lines) {
            if (!line.isObject()) throw new TenantLifecycleFenceException("未绑定科目版本的历史报表行结构无效");
            String itemType = reportHistoryItemType(line);
            JsonNode mappings = line.get("sourceSubjectMappings");
            JsonNode subjects = line.get("sourceSubjects");
            validateReportHistoryFormula(line);
            if (mappings != null && !mappings.isNull() && !mappings.isArray()) {
                throw new TenantLifecycleFenceException("未绑定科目版本的历史报表映射格式无效");
            }
            if (subjects != null && !subjects.isNull() && !subjects.isArray()) {
                throw new TenantLifecycleFenceException("未绑定科目版本的历史报表来源格式无效");
            }
            if ((mappings != null && mappings.isArray() && !mappings.isEmpty())
                || (subjects != null && subjects.isArray() && !subjects.isEmpty())) {
                throw new TenantLifecycleFenceException("历史报表模板实际科目来源缺少版本绑定");
            }
            if ("数据行".equals(itemType) && (mappings == null || mappings.isNull())
                && (subjects == null || subjects.isNull())) {
                throw new TenantLifecycleFenceException("未绑定科目版本的历史数据行来源未知");
            }
        }
        return List.of();
    }

    private void validateReportHistoryFormula(JsonNode line) {
        JsonNode formula = line.get("formula");
        if (formula != null && !formula.isNull() && !formula.isTextual()) {
            throw new TenantLifecycleFenceException("历史报表模板公式格式无效");
        }
    }

    private String reportHistoryItemType(JsonNode line) {
        JsonNode itemType = line.get("itemType");
        if (itemType == null || !itemType.isTextual() || itemType.asText().isBlank()
            || !Set.of("文本行", "数据行", "公式行", "合计行", "小计行").contains(itemType.asText())) {
            throw new TenantLifecycleFenceException("历史报表行类型未知");
        }
        return itemType.asText();
    }

    private List<String> reportSourceCodes(JsonNode values, boolean stringsOnly) {
        if (!values.isArray()) throw new TenantLifecycleFenceException("报表模板科目来源必须为数组");
        List<String> result = new java.util.ArrayList<>();
        for (JsonNode item : values) {
            JsonNode code = stringsOnly ? item : item.isObject() ? item.get("subjectCode") : null;
            if (code == null || !code.isTextual()) throw new TenantLifecycleFenceException("报表模板科目编码无效");
            if (code.asText().isBlank()) throw new TenantLifecycleFenceException("报表模板科目编码为空");
            result.add(code.asText());
        }
        return List.copyOf(result);
    }

    private List<String> objectStringValues(String json, String source) {
        return objectStringValues(parseReferenceJson(json, source), source);
    }

    private List<String> objectStringValues(JsonNode object, String source) {
        if (!object.isObject()) throw new TenantLifecycleFenceException(source + "结构无效");
        List<String> result = new java.util.ArrayList<>();
        object.fields().forEachRemaining(entry -> {
            if (!entry.getValue().isTextual()) throw new TenantLifecycleFenceException(source + "编码无效");
            if (entry.getValue().asText().isBlank()) throw new TenantLifecycleFenceException(source + "编码为空");
            result.add(entry.getValue().asText());
        });
        return List.copyOf(result);
    }

    private Set<String> readStringArray(String json, String source) {
        JsonNode values = parseReferenceJson(json, source);
        if (!values.isArray()) throw new TenantLifecycleFenceException(source + "结构无效");
        Set<String> result = new java.util.LinkedHashSet<>();
        for (JsonNode value : values) {
            if (!value.isTextual()) throw new TenantLifecycleFenceException(source + "业务编码无效");
            if (value.asText().isBlank()) throw new TenantLifecycleFenceException(source + "业务编码为空");
            result.add(value.asText());
        }
        return Set.copyOf(result);
    }

    private JsonNode parseReferenceJson(String json, String source) {
        if (json == null) throw new TenantLifecycleFenceException(source + "缺失");
        try {
            return objectMapper.readTree(json);
        } catch (JsonProcessingException | IllegalArgumentException failure) {
            throw new TenantLifecycleFenceException(source + "读取失败");
        }
    }

    private String referenceStatus(AccountingSubjectMapper.SubjectReferenceSourceRow row) {
        String status = row.getReferenceStatus() == null || row.getReferenceStatus().isBlank()
            ? "状态未知" : row.getReferenceStatus();
        return "AUXILIARY_DEFINITION".equals(row.getMatchMode()) || row.getDetails() == null || row.getDetails().isBlank()
            ? status : status + "；" + row.getDetails();
    }

    private String periodClassification(AccountingSubjectMapper.SubjectReferenceSourceRow row) {
        if ((row.getPeriodId() == null || row.getPeriodId().isBlank())
            && ("手工分录模板".equals(row.getReferenceType())
                || "手工分录模板版本绑定".equals(row.getReferenceType()))) return "不适用";
        if ((row.getPeriodId() == null || row.getPeriodId().isBlank())
            && (row.getBusinessYear() == null || row.getBusinessYear().isBlank())) return "不适用";
        String status = row.getPeriodStatus();
        if (status == null || status.isBlank()) throw new TenantLifecycleFenceException("引用业务期间状态无法核实");
        return switch (status) {
            case "已结账" -> "已结账期间";
            case "已关账" -> "已关账期间";
            case "已结转" -> "已结转期间";
            case "进行中" -> "未结账期间";
            default -> throw new TenantLifecycleFenceException("引用业务期间状态未知");
        };
    }

    @Override
    public synchronized List<AccountingSubjectChangeRecord> findVersionChanges(String tenantCode, int year) {
        try (SubjectVersionSummaryScope scope = summaryScope(tenantCode, year)) {
            return subjectSummaries.findVersionChanges(scope, year).stream()
                .map(row -> row.toRecord(scope.getTenantCode())).toList();
        }
    }

    @Override
    public synchronized java.util.Optional<AccountingSubjectRecord> findBusinessSubject(
        TenantTableRouteService.AccountingBusinessReadScope scope, String subjectCode) {
        Objects.requireNonNull(scope);
        AccountingSubjectRow row = subjectSummaries.findBusinessSubject(scope, subjectCode);
        return java.util.Optional.ofNullable(row).map(item -> record(scope.getTenantCode(), item));
    }

    @Override
    public synchronized List<AccountingSubjectRecord> findBusinessSubjects(
        TenantTableRouteService.AccountingBusinessReadScope scope) {
        Objects.requireNonNull(scope);
        return subjectSummaries.findBusinessSubjects(scope).stream()
            .map(row -> record(scope.getTenantCode(), row)).toList();
    }

    @Override
    public synchronized List<AccountingSubjectRecord> findBusinessSubjects(
        TenantTableRouteService.AccountingBusinessReadScope scope, String versionCode) {
        Objects.requireNonNull(scope);
        return subjectSummaries.findBusinessSubjects(scope, versionCode).stream()
            .map(row -> record(scope.getTenantCode(), row)).toList();
    }

    @Override
    public synchronized List<AccountingSubjectRecord> findExternalBusinessSubjects(
        ExternalAccountingBusinessReadScope scope) {
        Objects.requireNonNull(scope);
        return subjectSummaries.findExternalBusinessSubjects(scope).stream()
            .map(row -> record(scope.getTenantCode(), row)).toList();
    }

    @Override
    public synchronized CurrentBusinessSubjects readReportBusinessSubjects(ReportReadScope scope, int year) {
        requireReportScope(scope, year);
        String versionCode = activeBusinessVersionCode(subjectVersions.findReportYearTarget(scope, year), year);
        return new CurrentBusinessSubjects(versionCode, versionCode == null ? List.of()
            : findReportSubjects(scope, year, versionCode));
    }

    @Override
    public synchronized CurrentBusinessSubjects readReportBusinessSubjects(ReportWriteScope scope, int year) {
        requireReportScope(scope, year);
        String versionCode = requireBusinessWriteVersionCode(subjectVersions.findReportYearTarget(scope, year), year);
        return new CurrentBusinessSubjects(versionCode, findReportSubjects(scope, year, versionCode));
    }

    @Override
    public synchronized List<AccountingSubjectRecord> findReportSubjects(ReportReadScope scope, int year,
        String versionCode) {
        requireReportScope(scope, year);
        if (versionCode == null || versionCode.isBlank()) throw new TenantLifecycleFenceException("科目来源版本无效");
        return subjectSummaries.findReportBusinessSubjects(scope, year, versionCode).stream()
            .map(row -> record(scope.getTenantCode(), row)).toList();
    }

    @Override
    public synchronized List<AccountingSubjectRecord> findReportSubjects(ReportWriteScope scope, int year,
        String versionCode) {
        requireReportScope(scope, year);
        if (versionCode == null || versionCode.isBlank()) throw new TenantLifecycleFenceException("科目来源版本无效");
        return subjectSummaries.findReportBusinessSubjects(scope, year, versionCode).stream()
            .map(row -> record(scope.getTenantCode(), row)).toList();
    }

    private static void requireReportScope(Object scope, int year) {
        if (scope == null || year < 1) throw new TenantLifecycleFenceException("报表科目年度读取范围无效");
        String tenantCode = scope instanceof ReportReadScope read ? read.getTenantCode()
            : ((ReportWriteScope) scope).getTenantCode();
        if (tenantCode == null || tenantCode.isBlank()) throw new TenantLifecycleFenceException("报表科目企业身份无效");
    }

    @Override
    public synchronized CurrentBusinessSubjects readAssetBusinessSubjects(AssetBusinessScope scope, int year) {
        Objects.requireNonNull(scope);
        String versionCode = requireBusinessWriteVersionCode(subjectVersions.findAssetBusinessYearTarget(scope, year), year);
        List<AccountingSubjectRecord> subjects = subjectSummaries.findAssetBusinessSubjects(scope, year, versionCode).stream()
            .map(row -> record(scope.getTenantCode(), row)).toList();
        return new CurrentBusinessSubjects(versionCode, subjects);
    }

    @Override
    public synchronized java.util.Optional<AccountingSubjectRecord> findFundBusinessSubject(
        FundBusinessScope scope, int year, String subjectCode) {
        Objects.requireNonNull(scope);
        if (subjectCode == null || subjectCode.isBlank()) throw new IllegalArgumentException("科目编码无效");
        String versionCode = requireBusinessWriteVersionCode(subjectVersions.findFundBusinessYearTarget(scope, year), year);
        return java.util.Optional.ofNullable(
            subjectSummaries.findFundBusinessSubject(scope, year, versionCode, subjectCode))
            .map(row -> record(scope.getTenantCode(), row));
    }

    @Override
    public synchronized java.util.Optional<AccountingSubjectRecord> findFundBusinessSubjectById(
        FundBusinessScope scope, int year, long subjectId) {
        Objects.requireNonNull(scope);
        if (year <= 0 || subjectId <= 0) throw new IllegalArgumentException("科目读取范围无效");
        String versionCode = requireBusinessWriteVersionCode(subjectVersions.findFundBusinessYearTarget(scope, year), year);
        var row = subjectSummaries.findFundBusinessSubjectById(scope, year, versionCode, subjectId);
        return java.util.Optional.ofNullable(row).map(subject -> record(scope.getTenantCode(), subject));
    }

    @Override
    public synchronized int markAssetBusinessSubjectUsed(AssetBusinessScope scope, int year,
        String subjectCode, String usage) {
        Objects.requireNonNull(scope);
        AccountingSubjectRepository.validateBusinessSubjectUsage(subjectCode, usage);
        String versionCode = requireBusinessWriteVersionCode(subjectVersions.findAssetBusinessYearTarget(scope, year), year);
        return subjectSummaries.markAssetBusinessSubjectUsed(scope, year, versionCode, subjectCode, usage);
    }

    @Override
    public synchronized int markFundBusinessSubjectUsed(FundBusinessScope scope, int year,
        String subjectCode, String usage) {
        Objects.requireNonNull(scope);
        AccountingSubjectRepository.validateBusinessSubjectUsage(subjectCode, usage);
        String versionCode = requireBusinessWriteVersionCode(subjectVersions.findFundBusinessYearTarget(scope, year), year);
        return subjectSummaries.markFundBusinessSubjectUsed(scope, year, versionCode, subjectCode, usage);
    }

    @Override
    public synchronized int markBusinessSubjectUsed(
        TenantTableRouteService.AccountingBusinessReadScope readScope,
        TenantTableRouteService.AccountingBusinessWriteScope writeScope, String subjectCode, String usage) {
        AccountingSubjectRepository.validateBusinessSubjectUsage(subjectCode, usage);
        AccountingSubjectRepository.validateBusinessSubjectUsageScopes(readScope, writeScope);
        return subjectSummaries.markBusinessSubjectUsed(writeScope, subjectCode, usage);
    }

    private SubjectVersionSummaryScope summaryScope(String tenantCode, int year) {
        SubjectVersionSummaryScope scope = routes.currentSubjectVersionSummary(tenantCode, year);
        if (tenantCode == null || scope.getTenantCode() == null
            || !scope.getTenantCode().equalsIgnoreCase(tenantCode) || scope.getYear() != year) {
            scope.close();
            throw new TenantLifecycleFenceException("科目读取租户与当前路由不一致");
        }
        return scope;
    }

    @Override
    public synchronized List<AccountingSubjectVersionConfig> findVersionSummaries(String tenantCode, int year) {
        try (SubjectVersionSummaryScope scope = summaryScope(tenantCode, year)) {
            return subjectSummaries.findVersionSummaries(scope, year).stream()
                .map(row -> row.toConfig(scope.getTenantCode(), year))
                .sorted(java.util.Comparator.comparing(AccountingSubjectVersionConfig::createdAt)).toList();
        }
    }

    @Override
    public synchronized List<VersionSummary> findVersionSummariesWithCounts(String tenantCode, int year) {
        try (SubjectVersionSummaryScope scope = summaryScope(tenantCode, year)) {
            List<AccountingSubjectVersionSummaryRow> rows = subjectSummaries.findVersionSummaries(scope, year);
            if (rows.isEmpty()) return List.of();
            Map<String, Integer> counts = new java.util.HashMap<>();
            for (var count : subjectSummaries.findVersionSubjectCounts(scope, year)) {
                if (count == null || count.versionCode() == null || count.subjectCount() == null || count.subjectCount() < 0
                    || counts.putIfAbsent(count.versionCode(), Math.toIntExact(count.subjectCount())) != null) {
                    throw new TenantLifecycleFenceException("科目版本数量事实无效或重复");
                }
            }
            var result = rows.stream().map(row -> {
                var version = row.toConfig(scope.getTenantCode(), year);
                Integer count = counts.remove(version.versionCode());
                if (count == null) throw new TenantLifecycleFenceException("科目版本数量与年度版本不一致");
                return new VersionSummary(version, count);
            }).sorted(java.util.Comparator.comparing(summary -> summary.version().createdAt())).toList();
            if (!counts.isEmpty()) throw new TenantLifecycleFenceException("科目版本数量与年度版本不一致");
            return result;
        }
    }

    @Override
    public synchronized List<AccountingSubjectRecord> findVersionSubjectsForSummary(String tenantCode, int year,
        String versionCode) {
        try (SubjectVersionSummaryScope scope = summaryScope(tenantCode, year)) {
            return subjectSummaries.findVersionSubjects(scope, year, versionCode).stream()
                .map(row -> record(scope.getTenantCode(), row)).toList();
        }
    }

    @Override
    public synchronized int countSubjectsForVersionSummary(String tenantCode, int year, String versionCode) {
        try (SubjectVersionSummaryScope scope = summaryScope(tenantCode, year)) {
            return Math.toIntExact(subjectSummaries.countSubjectsForVersionSummary(scope, year, versionCode));
        }
    }

    @Override
    public synchronized void save(AccountingSubjectRecord record) {
        throw unscopedAccess();
    }

    @Override
    public synchronized void saveAll(List<AccountingSubjectRecord> records) {
        throw unscopedAccess();
    }

    @Override
    public synchronized java.util.Optional<AccountingSubjectRecord> find(String tenantCode, int year,
        String subjectCode) {
        throw unscopedAccess();
    }

    @Override
    public synchronized java.util.Optional<AccountingSubjectRecord> find(String tenantCode, int year,
        String versionCode, String subjectCode) {
        throw unscopedAccess();
    }

    @Override
    public synchronized List<AccountingSubjectRecord> findByTenantAndYear(String tenantCode, int year) {
        throw unscopedAccess();
    }

    @Override
    public synchronized List<AccountingSubjectRecord> findByTenantYearAndVersion(String tenantCode, int year,
        String versionCode) {
        throw unscopedAccess();
    }

    @Override
    public synchronized List<AccountingSubjectVersionConfig> findVersions(String tenantCode, int year) {
        throw unscopedAccess();
    }

    @Override
    public synchronized List<AccountingSubjectChangeRecord> findChanges(String tenantCode, int year) {
        throw unscopedAccess();
    }

    @Override
    public synchronized long nextChangeId() {
        throw unscopedAccess();
    }

    @Override
    public synchronized boolean isVersionUsedInOtherYear(String tenantCode, int year, String versionCode) {
        throw unscopedAccess();
    }

    @Override
    public synchronized boolean hasVersionsBefore(String tenantCode, int year) {
        throw unscopedAccess();
    }

    @Override
    public synchronized void markUsed(String tenantCode, int year, String subjectCode, String usage) {
        throw unscopedAccess();
    }

    @Override
    public synchronized void markUsed(String tenantCode, int year, String versionCode, String subjectCode,
        String usage) {
        throw unscopedAccess();
    }
    @Override
    public synchronized List<AccountingSubjectRecord> findByTenantAndYear(
        TenantTableRouteService.SubjectContentWriteScope scope, int year) {
        requireContentScope(scope, scope == null ? null : scope.getTenantCode(), year);
        return subjectSummaries.findContentSubjects(scope, year, null).stream()
            .map(row -> record(scope.getTenantCode(), row)).toList();
    }

    @Override
    public synchronized List<AccountingSubjectRecord> findByTenantYearAndVersion(
        TenantTableRouteService.SubjectContentWriteScope scope, int year, String versionCode) {
        requireContentScope(scope, scope == null ? null : scope.getTenantCode(), year);
        if (versionCode == null || versionCode.isBlank()) throw new TenantLifecycleFenceException("科目版本码无效");
        return subjectSummaries.findContentSubjects(scope, year, versionCode).stream()
            .map(row -> record(scope.getTenantCode(), row)).toList();
    }

    @Override
    public synchronized java.util.Optional<AccountingSubjectRecord> find(
        TenantTableRouteService.SubjectContentWriteScope scope, int year,
        String versionCode, String subjectCode) {
        if (subjectCode == null || subjectCode.isBlank()) throw new TenantLifecycleFenceException("科目编码无效");
        return findByTenantYearAndVersion(scope, year, versionCode).stream()
            .filter(record -> record.subjectCode().equals(subjectCode)).findFirst();
    }

    @Override
    public synchronized void save(TenantTableRouteService.SubjectContentWriteScope scope,
        AccountingSubjectRecord record) {
        requireContentRecord(scope, record);
        var action = scope.getAction();
        var existing = find(scope, record.year(), record.versionCode(), record.subjectCode());
        if (action == TenantTableRouteService.SubjectContentWriteAction.CREATE) {
            if (existing.isPresent()) throw new TenantLifecycleFenceException("待新增科目已存在");
            requireOne(subjectSummaries.insertContentSubject(scope, row(record)), "科目新增未命中唯一目标");
            return;
        }
        if (action == TenantTableRouteService.SubjectContentWriteAction.DELETE) {
            throw new TenantLifecycleFenceException("删除动作不能调用科目保存");
        }
        if (action == TenantTableRouteService.SubjectContentWriteAction.IMPORT && existing.isEmpty()) {
            requireOne(subjectSummaries.insertContentSubject(scope, row(record)), "科目导入新增未命中唯一目标");
            return;
        }
        if (existing.isEmpty()) throw new TenantLifecycleFenceException("待更新科目不存在");
        requireUnchangedSubjectIdentity(existing.orElseThrow(), record);
        subjectSummaries.updateContentSubject(scope, row(record));
    }

    @Override
    public synchronized void saveCreatedParentLeaf(TenantTableRouteService.SubjectContentWriteScope scope,
        AccountingSubjectRecord record) {
        requireContentRecord(scope, record);
        requireOne(subjectSummaries.updateCreatedParentLeaf(scope, row(record)), "上级科目末级标记未命中唯一目标");
    }

    @Override
    public synchronized void restoreParentLeafAfterDeletion(TenantTableRouteService.SubjectContentWriteScope scope,
        AccountingSubjectRecord previous, AccountingSubjectRecord restored) {
        requireContentRecord(scope, previous);
        if (scope.getAction() != TenantTableRouteService.SubjectContentWriteAction.DELETE || previous.leaf()
            || !previous.withLeaf(true).equals(restored)) {
            throw new TenantLifecycleFenceException("科目删除上级末级恢复目标无效");
        }
        requireOne(subjectSummaries.restoreParentLeafAfterDeletion(scope, row(restored), previous.contentRevision()),
            "科目删除上级末级恢复未命中原记录");
    }

    @Override
    public synchronized void saveAll(TenantTableRouteService.SubjectContentWriteScope scope,
        List<AccountingSubjectRecord> records) {
        if (records == null) throw new TenantLifecycleFenceException("科目批量写入数据无效");
        records.forEach(record -> save(scope, record));
    }

    @Override
    public synchronized void delete(TenantTableRouteService.SubjectContentWriteScope scope,
        int year, String versionCode, String subjectCode) {
        requireContentScope(scope, scope == null ? null : scope.getTenantCode(), year);
        if (scope.getAction() != TenantTableRouteService.SubjectContentWriteAction.DELETE
            || versionCode == null || versionCode.isBlank() || subjectCode == null || subjectCode.isBlank()) {
            throw new TenantLifecycleFenceException("科目删除能力或目标无效");
        }
        if (subjectSummaries.countContentInheritedSubjects(scope, year, versionCode, subjectCode) != 0) {
            throw new com.fms.common.exception.BusinessException(409104, "科目已被版本复制或年度续用引用，不能删除",
                org.springframework.http.HttpStatus.CONFLICT);
        }
        requireOne(subjectSummaries.deleteContentSubject(scope, year, versionCode, subjectCode), "科目删除未命中唯一目标");
    }

    @Override
    public synchronized boolean hasInheritedSubject(TenantTableRouteService.SubjectContentWriteScope scope,
        AccountingSubjectRecord subject) {
        requireContentRecord(scope, subject);
        return subjectSummaries.countContentInheritedSubjects(scope, subject.year(), subject.versionCode(), subject.subjectCode()) != 0;
    }

    @Override
    public synchronized void saveChange(TenantTableRouteService.SubjectContentWriteScope scope,
        AccountingSubjectChangeRecord record) {
        saveContentChangeAndReadBack(scope, record);
    }

    @Override
    public synchronized AccountingSubjectChangeRecord saveContentChangeAndReadBack(
        TenantTableRouteService.SubjectContentWriteScope scope, AccountingSubjectChangeRecord record) {
        if (scope == null || record == null || record.tenantCode() == null
            || !scope.getTenantCode().equalsIgnoreCase(record.tenantCode()) || record.year() < 1
            || record.versionCode() == null || record.versionCode().isBlank()
            || record.effectiveAt() == null) throw new TenantLifecycleFenceException("科目变更记录身份无效");
        long actorUserId = scope.getActorUserId();
        if (actorUserId <= 0 || !Long.toString(actorUserId).equals(record.operator())) {
            throw new TenantLifecycleFenceException("科目变更记录操作者与可信主体不一致");
        }
        AccountingSubjectChangeRow row = subjectSummaries.appendContentChangeAndReadBack(scope, record);
        String tenantCode = scope.getTenantCode();
        AccountingSubjectChangeRecord written = row.toRecord(tenantCode);
        AccountingSubjectChangeRecord expected = new AccountingSubjectChangeRecord(row.changeId(), tenantCode,
            record.year(), record.versionCode(), record.subjectCode(), record.subjectName(), record.category(),
            record.level(), record.parentCode(), record.leaf(), record.enabled(), record.direction(),
            record.auxiliaryRule(), record.changeType(), record.changeSummary(), record.operator(),
            record.changeReason(), record.effectiveAt());
        if (!expected.equals(written) || !record.effectiveAt().toString().equals(row.effectiveAtIso())) {
            throw new TenantLifecycleFenceException("科目变更历史写入与读回不一致");
        }
        return written;
    }

    @Override
    public synchronized List<AccountingSubjectVersionConfig> findContentVersionSummaries(
        TenantTableRouteService.SubjectContentWriteScope scope, int year) {
        requireContentScope(scope, scope == null ? null : scope.getTenantCode(), year);
        return subjectVersions.findContentVersionSummaries(scope, year).stream()
            .map(row -> row.toConfig(scope.getTenantCode(), year)).toList();
    }

    @Override
    public synchronized boolean isVersionUsedInOtherYear(
        TenantTableRouteService.SubjectContentWriteScope scope, int year, String versionCode) {
        requireContentScope(scope, scope == null ? null : scope.getTenantCode(), year);
        if (versionCode == null || versionCode.isBlank()) throw new TenantLifecycleFenceException("科目版本码无效");
        return subjectVersions.isContentVersionUsedInOtherYear(scope, year, versionCode);
    }

    private static void requireContentScope(TenantTableRouteService.SubjectContentWriteScope scope,
        String tenantCode, int year) {
        if (scope == null || year < 1 || tenantCode == null || tenantCode.isBlank()
            || scope.getTenantCode() == null || !scope.getTenantCode().equalsIgnoreCase(tenantCode)) {
            throw new TenantLifecycleFenceException("科目内容作用域身份无效");
        }
    }

    private static void requireContentRecord(TenantTableRouteService.SubjectContentWriteScope scope,
        AccountingSubjectRecord record) {
        if (scope == null || record == null) throw new TenantLifecycleFenceException("科目内容作用域或记录无效");
        requireContentScope(scope, record.tenantCode(), record.year());
        if (record.versionCode() == null || record.versionCode().isBlank()
            || record.subjectCode() == null || record.subjectCode().isBlank()) {
            throw new TenantLifecycleFenceException("科目内容记录身份无效");
        }
    }

    private static TenantLifecycleFenceException unscopedAccess() {
        return new TenantLifecycleFenceException("科目固定表访问必须绑定已核验作用域");
    }

    private static void requireOne(int affectedRows, String message) {
        if (affectedRows != 1) throw new TenantLifecycleFenceException(message);
    }

    private static void requireUnchangedSubjectIdentity(AccountingSubjectRecord before, AccountingSubjectRecord after) {
        if (!Objects.equals(before.subjectId(), after.subjectId()) || !Objects.equals(before.stableSubjectId(), after.stableSubjectId())
            || !Objects.equals(before.inheritedFromSubjectId(), after.inheritedFromSubjectId())
            || !Objects.equals(before.inheritedFromRevision(), after.inheritedFromRevision())) {
            throw new TenantLifecycleFenceException("既有科目身份和直接继承来源不可原地替换");
        }
        Long previous = before.contentRevision(), next = after.contentRevision();
        if (previous == null ? next != null : next == null || next < previous
            || next > previous && (previous == Long.MAX_VALUE || next != previous + 1)) {
            throw new TenantLifecycleFenceException("科目内容修订与原读取不一致");
        }
    }

    private AccountingSubjectRow row(AccountingSubjectRecord record) {
        AccountingSubjectRow row = new AccountingSubjectRow();
        row.setSubjectId(record.subjectId());
        row.setStableSubjectId(record.stableSubjectId());
        row.setInheritedFromSubjectId(record.inheritedFromSubjectId());
        row.setInheritedFromRevision(record.inheritedFromRevision());
        row.setContentRevision(record.contentRevision());
        row.setYear(record.year());
        row.setVersionCode(record.versionCode());
        row.setSubjectCode(record.subjectCode());
        row.setParentCode(record.parentCode());
        row.setSubjectName(record.subjectName());
        row.setCategory(record.category());
        row.setDirection(record.direction());
        row.setLevel(record.level());
        row.setEnabled(record.enabled() ? 1 : 0);
        row.setSource(record.source());
        row.setLeaf(record.leaf() ? 1 : 0);
        row.setRemark(record.remark());
        row.setSourceTemplateCode(record.sourceTemplateCode());
        row.setSourceTemplateVersion(record.sourceTemplateVersion());
        row.setGeneratedAtUtc(record.generatedAtUtc());
        row.setGeneratedByUserId(record.generatedByUserId());
        try {
            row.setUsedByJson(objectMapper.writeValueAsString(record.usedBy() == null ? Set.of() : record.usedBy()));
        } catch (JsonProcessingException failure) {
            throw new TenantLifecycleFenceException("科目引用标记序列化失败");
        }
        return row;
    }

    @Override
    public synchronized List<AccountingSubjectVersionConfig> findVersionSummaries(
        TenantTableRouteService.SubjectVersionManageScope scope, int year) {
        if (scope == null || year < 1) throw new TenantLifecycleFenceException("科目版本管理读取范围无效");
        return subjectVersions.findManagedVersionSummaries(scope, year).stream()
            .map(row -> row.toConfig(scope.getTenantCode(), year)).toList();
    }

    @Override
    public synchronized boolean isVersionUsedInOtherYear(TenantTableRouteService.SubjectVersionManageScope scope,
        int year, String versionCode) {
        if (scope == null || year < 1 || versionCode == null || versionCode.isBlank()) {
            throw new TenantLifecycleFenceException("科目版本跨年引用检查范围无效");
        }
        return subjectVersions.isManagedVersionUsedInOtherYear(scope, year, versionCode);
    }

    @Override
    public synchronized SupplementTarget lockSupplementTarget(SubjectVersionManageScope scope, int year, String code) {
        if (scope == null || scope.getAction() != TenantTableRouteService.SubjectVersionManageAction.COPY) {
            throw new TenantLifecycleFenceException("科目补齐缺少本企平台来源采用权限");
        }
        var years = subjectVersions.lockVersionYearsForArchive(scope, code);
        var identity = subjectVersions.lockManagedVersionIdentity(scope, code);
        var current = years.stream().filter(row -> row.year() == year && code.equals(row.versionCode())).toList();
        if (identity != null && !identity.available()) throw SubjectPresetSupplement.conflict("目标科目版本已占码");
        if (current.isEmpty()) {
            throw new BusinessException(2026, "目标年度科目版本不存在", HttpStatus.NOT_FOUND);
        }
        if (identity == null || current.size() != 1 || !code.equals(identity.versionCode())
            || identity.originYear() < 1 || identity.originYear() > 9999
            || years.stream().anyMatch(row -> row.year() < identity.originYear())) {
            throw SubjectPresetSupplement.conflict("目标科目版本与年度关系无法核实");
        }
        var row = current.getFirst();
        boolean enabled = "启用".equals(row.status());
        if (!(enabled ? Integer.valueOf(year).equals(row.activeYear())
                && AccountingSubjectVersionConfig.ACTIVE.equals(identity.lifecycleStatus())
                : "停用".equals(row.status()) && row.activeYear() == null)
            || !(AccountingSubjectVersionConfig.DRAFT.equals(identity.lifecycleStatus())
                || AccountingSubjectVersionConfig.ACTIVE.equals(identity.lifecycleStatus()))) {
            throw SubjectPresetSupplement.conflict("目标科目版本生命周期或年度状态不允许补齐");
        }
        var version = new AccountingSubjectVersionSummaryRow(year, code, row.status(), row.effectiveYears(),
            row.originalYearCreatedAtIso(), row.activeYear(), identity.autoReuse(), identity.originYear(),
            identity.originalCreatedAtIso(), identity.lifecycleStatus()).toConfig(scope.getTenantCode(), year);
        var subjects = subjectSummaries.findVersionManagedSubjects(scope, year, code, true).stream()
            .map(subject -> record(scope.getTenantCode(), subject)).toList();
        return new SupplementTarget(version, row, subjects, years.size() > 1 || isVersionUsedInOtherYear(scope, year, code));
    }

    @Override
    public synchronized ArchiveVersion lockVersionForArchive(SubjectVersionManageScope scope, String versionCode) {
        if (scope == null || scope.getAction() != TenantTableRouteService.SubjectVersionManageAction.ARCHIVE) {
            throw new TenantLifecycleFenceException("科目版本归档读取作用域无效");
        }
        var years = subjectVersions.lockVersionYearsForArchive(scope, versionCode);
        var identity = subjectVersions.lockManagedVersionIdentity(scope, versionCode);
        if (identity == null || !identity.available()) return null;
        // 创始年度关系合法删除后，版本身份中的原始年度仍须保留。
        if (!versionCode.equals(identity.versionCode()) || identity.originYear() < 1 || identity.originYear() > 9999
            || years.stream().anyMatch(year -> year.year() < identity.originYear())) {
            throw new TenantLifecycleFenceException("科目逻辑版本及来源年度关系无法核实");
        }
        try {
            Instant.parse(identity.originalCreatedAtIso());
        } catch (DateTimeParseException | NullPointerException invalid) {
            throw new TenantLifecycleFenceException("科目版本原始创建时刻不可核", invalid);
        }
        return new ArchiveVersion(identity.versionCode(), identity.lifecycleStatus(), years);
    }

    @Override
    public synchronized void archiveVersion(SubjectVersionManageScope scope, String versionCode) {
        requireOne(subjectVersions.transitionLifecycle(scope, versionCode,
            AccountingSubjectVersionConfig.ACTIVE, AccountingSubjectVersionConfig.ARCHIVED),
            "科目版本归档未命中唯一活动版本");
    }

    @Override
    public synchronized AccountingSubjectVersionConfig saveVersion(
        TenantTableRouteService.SubjectVersionManageScope scope, AccountingSubjectVersionConfig config) {
        requireManagedVersionConfig(scope, config);
        var action = scope.getAction();
        if (!Set.of(TenantTableRouteService.SubjectVersionManageAction.CREATE,
            TenantTableRouteService.SubjectVersionManageAction.COPY,
            TenantTableRouteService.SubjectVersionManageAction.UPDATE,
            TenantTableRouteService.SubjectVersionManageAction.ENABLE,
            TenantTableRouteService.SubjectVersionManageAction.DISABLE).contains(action)) {
            throw new TenantLifecycleFenceException("当前科目版本动作不能保存年度关系");
        }
        List<AccountingSubjectVersionSummaryRow> locked = subjectVersions
            .lockManagedVersionsForYear(scope, config.year());
        List<AccountingSubjectVersionSummaryRow> matches = locked.stream()
            .filter(row -> config.versionCode().equals(row.versionCode())).toList();
        if (matches.size() > 1) throw new TenantLifecycleFenceException("科目年度版本关系不唯一");
        AccountingSubjectVersionSummaryRow relation = matches.isEmpty() ? null : matches.getFirst();
        if (relation == null && action != TenantTableRouteService.SubjectVersionManageAction.CREATE
            && action != TenantTableRouteService.SubjectVersionManageAction.COPY
            && action != TenantTableRouteService.SubjectVersionManageAction.ENABLE) {
            throw new TenantLifecycleFenceException("待更新科目年度版本关系不存在");
        }
        if (relation != null && (action == TenantTableRouteService.SubjectVersionManageAction.CREATE
            || action == TenantTableRouteService.SubjectVersionManageAction.COPY)) {
            throw new TenantLifecycleFenceException("待新增科目年度版本关系已存在");
        }

        AccountingSubjectVersionMapper.VersionIdentity identity =
            subjectVersions.lockManagedVersionIdentity(scope, config.versionCode());
        if (identity == null) {
            if (relation != null || action == TenantTableRouteService.SubjectVersionManageAction.ENABLE) {
                throw new TenantLifecycleFenceException("科目版本逻辑身份不存在");
            }
            if (!AccountingSubjectVersionConfig.DRAFT.equals(config.lifecycleStatus())) {
                throw new TenantLifecycleFenceException("新建科目逻辑版本必须是草稿");
            }
            requireOne(subjectVersions.insertVersionIdentity(scope, config.versionCode(), config.year(),
                config.autoReuse(), config.createdAt().toString()), "科目版本逻辑身份未命中唯一写入");
        } else {
            if (action == TenantTableRouteService.SubjectVersionManageAction.CREATE
                || action == TenantTableRouteService.SubjectVersionManageAction.COPY) {
                throw new com.fms.common.exception.BusinessException(2025, "科目版本已存在",
                    org.springframework.http.HttpStatus.CONFLICT);
            }
            if (!identity.available()) throw new TenantLifecycleFenceException("科目版本身份不可用于业务操作");
            String lifecycle = identity.lifecycleStatus();
            if (!AccountingSubjectVersionConfig.ACTIVE.equals(lifecycle) && !AccountingSubjectVersionConfig.DRAFT.equals(lifecycle)) {
                throw new TenantLifecycleFenceException("归档或生命周期未知的科目版本不能变更");
            }
            if (!lifecycle.equals(config.lifecycleStatus())) {
                requireOne(subjectVersions.transitionLifecycle(scope, config.versionCode(), lifecycle, config.lifecycleStatus()),
                    "科目版本启用未命中唯一草稿版本");
            }
            if (identity.originYear() < 1 || identity.autoReuse() == null
                || (identity.autoReuse() != 0 && identity.autoReuse() != 1)
                || identity.versionCode() == null || !config.versionCode().equals(identity.versionCode())) {
                throw new TenantLifecycleFenceException("科目版本逻辑身份无效");
            }
            try {
                java.time.Instant.parse(identity.originalCreatedAtIso());
            } catch (java.time.format.DateTimeParseException | NullPointerException failure) {
                throw new TenantLifecycleFenceException("科目版本原始创建时刻无效");
            }
            if (relation == null && identity.autoReuse() != (config.autoReuse() ? 1 : 0)) {
                throw new TenantLifecycleFenceException("跨年科目版本复用属性不一致");
            }
            if (relation != null && identity.autoReuse() != (config.autoReuse() ? 1 : 0)) {
                if (subjectVersions.isManagedVersionUsedInOtherYear(scope, config.year(), config.versionCode())) {
                    throw new TenantLifecycleFenceException("跨年复用科目版本不能修改全局复用属性");
                }
                requireOne(subjectVersions.updateVersionIdentityAutoReuse(scope, config.versionCode(),
                    config.autoReuse()), "科目版本逻辑身份更新未命中唯一写入");
            }
        }

        if (relation == null) {
            requireOne(subjectVersions.insertYearVersion(scope, config.year(), config.versionCode(),
                config.status(), config.effectiveYears(), config.createdAt().toString()),
                "科目年度版本关系未命中唯一写入");
        } else {
            if (relation.autoReuse() != null && relation.autoReuse() != (config.autoReuse() ? 1 : 0)
                && subjectVersions.isManagedVersionUsedInOtherYear(scope, config.year(), config.versionCode())) {
                throw new TenantLifecycleFenceException("跨年复用科目版本不能修改全局复用属性");
            }
            requireOne(subjectVersions.updateYearVersion(scope, config.year(), config.versionCode(),
                config.status(), config.effectiveYears()), "科目年度版本关系更新未命中唯一写入");
        }
        return config;
    }

    @Override
    public synchronized void deleteVersion(TenantTableRouteService.SubjectVersionManageScope scope,
        int year, String versionCode) {
        if (scope == null || scope.getAction() != TenantTableRouteService.SubjectVersionManageAction.DELETE
            || year < 1 || versionCode == null || versionCode.isBlank()) {
            throw new TenantLifecycleFenceException("科目版本删除能力或目标无效");
        }
        var relation = subjectVersions.lockManagedVersionsForYear(scope, year).stream()
            .filter(row -> versionCode.equals(row.versionCode())).findFirst()
            .orElseThrow(() -> new TenantLifecycleFenceException("待删除科目年度版本关系不存在"));
        if (!"停用".equals(relation.status()) || relation.activeYear() != null) {
            throw new TenantLifecycleFenceException("待删除科目年度版本不是已核实的停用关系");
        }
        AccountingSubjectVersionMapper.VersionIdentity identity =
            subjectVersions.lockManagedVersionIdentity(scope, versionCode);
        if (identity == null || !identity.available() || identity.originYear() < 1 || identity.autoReuse() == null
            || (identity.autoReuse() != 0 && identity.autoReuse() != 1)
            || !versionCode.equals(identity.versionCode())
            || (!AccountingSubjectVersionConfig.DRAFT.equals(identity.lifecycleStatus())
                && !AccountingSubjectVersionConfig.ACTIVE.equals(identity.lifecycleStatus()))) {
            throw new TenantLifecycleFenceException("待删除科目版本逻辑身份不存在或无效");
        }
        try {
            java.time.Instant.parse(identity.originalCreatedAtIso());
        } catch (java.time.format.DateTimeParseException | NullPointerException failure) {
            throw new TenantLifecycleFenceException("科目版本原始创建时刻无效");
        }
        if (hasVersionHistory(scope, year, versionCode)) {
            throw new TenantLifecycleFenceException("存在年度事件或科目变更历史，不能删除科目版本");
        }
        boolean lastYearVersion = !subjectVersions.hasManagedVersionRelationInOtherYear(scope, year, versionCode);
        if (lastYearVersion) {
            if (subjectSummaries.hasVersionSubjectsOutsideYear(scope, year, versionCode)) {
                throw new TenantLifecycleFenceException("科目版本存在未绑定年度关系的跨年科目，不能删除逻辑身份");
            }
            if (hasVersionHistory(scope, 0, versionCode)) {
                throw new TenantLifecycleFenceException("科目版本仍有跨年事件或变更历史，不能删除逻辑身份");
            }
        }
        if (subjectSummaries.countVersionInheritedSubjects(scope, year, versionCode) != 0) {
            throw new com.fms.common.exception.BusinessException(409104, "科目版本存在复制或年度续用引用，不能删除",
                org.springframework.http.HttpStatus.CONFLICT);
        }
        // 最后一个年度关系涉及整版身份，按全部年度查；引用作用域借用当前写作用域。
        var referenceScope = routes.currentSubjectReferenceRead(scope);
        var references = inspectDeleteReferenceSources(referenceScope, lastYearVersion ? 0 : year,
            versionCode, findVersionSubjects(scope, year, versionCode), true);
        switch (references) {
            case EXISTS -> throw new BusinessException(2032, "科目版本仍被业务或历史快照引用，不能删除",
                HttpStatus.BAD_REQUEST);
            case UNKNOWN -> throw new BusinessException(2032, "科目版本引用暂无法完整核实，不能删除",
                HttpStatus.BAD_REQUEST);
            case CLEAR -> { }
        }
        subjectSummaries.deleteVersionManagedSubjects(scope, year, versionCode);
        requireOne(subjectVersions.deleteYearVersion(scope, year, versionCode), "科目年度版本关系删除未命中唯一目标");
        if (lastYearVersion) {
            requireOne(subjectVersions.retireVersionCode(scope, versionCode), "科目版本码保留未命中原身份");
            var retained = subjectVersions.lockManagedVersionIdentity(scope, versionCode);
            if (retained == null || !Integer.valueOf(1).equals(retained.codeRetired())
                || !versionCode.equals(retained.versionCode()) || retained.originYear() != identity.originYear()
                || !Objects.equals(retained.originalCreatedAtIso(), identity.originalCreatedAtIso())
                || !Objects.equals(retained.lifecycleStatus(), identity.lifecycleStatus())
                || !Objects.equals(retained.autoReuse(), identity.autoReuse())) {
                throw new TenantLifecycleFenceException("已删除科目版本码与原身份保留事实不一致");
            }
        }
    }

    private static void requireManagedVersionConfig(
        TenantTableRouteService.SubjectVersionManageScope scope, AccountingSubjectVersionConfig config) {
        if (scope == null || config == null || config.year() < 1 || config.tenantCode() == null
            || !scope.getTenantCode().equalsIgnoreCase(config.tenantCode())
            || config.versionCode() == null || config.versionCode().isBlank()
            || config.status() == null || config.effectiveYears() == null || config.createdAt() == null) {
            throw new TenantLifecycleFenceException("科目年度版本关系身份无效");
        }
    }

    @Override
    public synchronized boolean hasVersionsBefore(TenantTableRouteService.SubjectVersionManageScope scope,
        int year) {
        if (scope == null || year < 1) throw new TenantLifecycleFenceException("科目历史版本检查范围无效");
        return subjectVersions.hasManagedVersionsBefore(scope, year);
    }

    @Override
    public synchronized boolean hasSubjectsForYear(TenantTableRouteService.SubjectVersionManageScope scope,
        int year) {
        if (scope == null || year < 1) throw new TenantLifecycleFenceException("科目年度内容检查范围无效");
        return subjectSummaries.hasVersionManagedSubjects(scope, year);
    }

    @Override
    public synchronized List<AccountingSubjectRecord> findVersionSubjects(
        TenantTableRouteService.SubjectVersionManageScope scope, int year, String versionCode) {
        if (scope == null || year < 1 || versionCode == null || versionCode.isBlank()) {
            throw new TenantLifecycleFenceException("科目版本读取目标无效");
        }
        return subjectSummaries.findVersionManagedSubjects(scope, year, versionCode).stream()
            .map(row -> record(scope.getTenantCode(), row)).toList();
    }

    @Override
    public synchronized List<AccountingSubjectChangeRecord> findVersionChanges(
        TenantTableRouteService.SubjectVersionManageScope scope, int year) {
        if (scope == null || year < 1) throw new TenantLifecycleFenceException("科目版本变更读取范围无效");
        return subjectSummaries.findVersionManagedChanges(scope, year).stream()
            .map(row -> row.toRecord(scope.getTenantCode())).toList();
    }

    @Override
    public synchronized boolean hasVersionHistory(TenantTableRouteService.SubjectVersionManageScope scope,
        int year, String versionCode) {
        if (scope == null || scope.getAction() != TenantTableRouteService.SubjectVersionManageAction.DELETE
            || year < 0 || versionCode == null || versionCode.isBlank()) {
            throw new TenantLifecycleFenceException("科目版本历史保护检查范围无效");
        }
        return subjectSummaries.hasVersionManagedChanges(scope, year, versionCode)
            || subjectVersions.hasVersionManagedYearEvents(scope, year, versionCode);
    }

    @Override
    public synchronized int countSubjectsForVersion(
        TenantTableRouteService.SubjectVersionManageScope scope, int year, String versionCode) {
        if (scope == null || year < 1 || versionCode == null || versionCode.isBlank()) {
            throw new TenantLifecycleFenceException("科目版本计数目标无效");
        }
        return Math.toIntExact(subjectSummaries.countVersionManagedSubjects(scope, year, versionCode));
    }

    @Override
    public synchronized void saveAll(TenantTableRouteService.SubjectVersionManageScope scope,
        List<AccountingSubjectRecord> records) {
        if (scope == null || records == null) throw new TenantLifecycleFenceException("科目版本复制写入范围无效");
        for (AccountingSubjectRecord record : records) {
            requireRecordIdentity(scope.getTenantCode(), record);
            requireOne(subjectSummaries.insertVersionManagedSubject(scope, row(record)), "科目版本复制未命中唯一写入");
        }
    }

    @Override
    public synchronized void saveChange(TenantTableRouteService.SubjectVersionManageScope scope,
        AccountingSubjectChangeRecord record) {
        if (scope == null || record == null || record.tenantCode() == null
            || !scope.getTenantCode().equalsIgnoreCase(record.tenantCode()) || record.year() < 1
            || record.versionCode() == null || record.versionCode().isBlank() || record.effectiveAt() == null) {
            throw new TenantLifecycleFenceException("科目版本变更记录身份无效");
        }
        requireOne(subjectSummaries.appendVersionManagedChange(scope, record), "科目版本变更历史未命中唯一写入");
    }

    @Override
    public synchronized void saveYearEvent(TenantTableRouteService.SubjectVersionManageScope scope,
        AccountingSubjectYearEventRow event) {
        saveYearEventForAudit(scope, event);
    }

    @Override
    public synchronized AccountingSubjectYearEventRow saveYearEventForAudit(
        TenantTableRouteService.SubjectVersionManageScope scope, AccountingSubjectYearEventRow event) {
        if (scope == null || event == null || event.year() < 1 || event.versionCode() == null
            || !Set.of("启用", "停用").contains(event.actionCode()) || event.effectiveAtIso() == null
            || event.operatorIdentifier() == null || event.operatorIdentifier().isBlank()
            || event.changeReason() == null) {
            throw new TenantLifecycleFenceException("科目版本年度事件身份无效");
        }
        try {
            java.time.Instant.parse(event.effectiveAtIso());
        } catch (java.time.format.DateTimeParseException failure) {
            throw new TenantLifecycleFenceException("科目版本年度事件时刻无效");
        }
        if (findVersionSummaries(scope, event.year()).stream()
            .noneMatch(config -> event.versionCode().equals(config.versionCode()))) {
            throw new TenantLifecycleFenceException("科目版本年度事件目标关系不存在");
        }
        var written = subjectVersions.appendYearEvent(scope, event);
        if (written == null || written.eventId() <= 0 || written.year() != event.year()
            || !event.versionCode().equals(written.versionCode())
            || !event.actionCode().equals(written.actionCode()) || !event.effectiveAtIso().equals(written.effectiveAtIso())
            || !Objects.equals(event.sourceSnapshotJson(), written.sourceSnapshotJson())
            || !event.operatorIdentifier().equals(written.operatorIdentifier()) || !event.changeReason().equals(written.changeReason())
            || written.createTime() == null) {
            throw new TenantLifecycleFenceException("科目版本年度事件写入与读回不一致");
        }
        return written;
    }

    @Override
    public synchronized List<AccountingSubjectVersionConfig> findVersions(
        TenantTableRouteService.SubjectInitializationScope scope, int year) {
        if (scope == null || year < 1) throw new TenantLifecycleFenceException("科目初始化版本读取范围无效");
        return subjectVersions.findInitializationVersionSummaries(scope, year).stream()
            .map(row -> row.toConfig(scope.getTenantCode(), year)).toList();
    }

    @Override
    public synchronized List<AccountingSubjectRecord> findByTenantAndYear(
        TenantTableRouteService.SubjectInitializationScope scope, int year) {
        if (scope == null || year < 1) throw new TenantLifecycleFenceException("科目初始化读取范围无效");
        return subjectSummaries.findInitializationSubjects(scope, year).stream()
            .map(row -> record(scope.getTenantCode(), row)).toList();
    }

    @Override
    public synchronized boolean hasVersionsBefore(TenantTableRouteService.SubjectInitializationScope scope, int year) {
        if (scope == null || year < 1) throw new TenantLifecycleFenceException("科目初始化历史版本检查范围无效");
        return subjectVersions.hasInitializationVersionsBefore(scope, year);
    }

    @Override
    public List<AccountingSubjectVersionConfig> lockSystemPresetCandidates(
        TenantTableRouteService.SubjectInitializationScope scope, int year) {
        if (scope == null || year < 1) throw new TenantLifecycleFenceException("系统预置锁定范围无效");
        return subjectVersions.lockSystemPresetCandidatesForInitialization(scope, year).stream()
            .map(row -> row.toConfig("SYSTEM", year)).toList();
    }

    @Override
    public List<AccountingSubjectRecord> findSystemPresetSubjects(
        TenantTableRouteService.SubjectInitializationScope scope, int year, String versionCode) {
        if (scope == null || year < 1 || versionCode == null || versionCode.isBlank()) {
            throw new TenantLifecycleFenceException("系统预置科目读取目标无效");
        }
        return subjectSummaries.findSystemPresetSubjectsForInitialization(scope, year, versionCode).stream()
            .map(row -> record("SYSTEM", row)).toList();
    }

    @Override
    public synchronized void save(TenantTableRouteService.SubjectInitializationScope scope,
        AccountingSubjectRecord record) {
        if (scope == null) throw new TenantLifecycleFenceException("科目初始化写入范围无效");
        requireRecordIdentity(scope.getTenantCode(), record);
        scope.requireWriteYear(record.year());
        requireOne(subjectSummaries.insertInitializedSubject(scope, row(record)), "科目初始化记录未命中唯一写入");
    }

    @Override
    public synchronized void saveAll(TenantTableRouteService.SubjectInitializationScope scope,
        List<AccountingSubjectRecord> records) {
        if (records == null) throw new TenantLifecycleFenceException("科目初始化批量数据无效");
        for (AccountingSubjectRecord record : records) save(scope, record);
    }

    @Override
    public synchronized void saveChange(TenantTableRouteService.SubjectInitializationScope scope,
        AccountingSubjectChangeRecord record) {
        if (scope == null || record == null || record.tenantCode() == null
            || !scope.getTenantCode().equalsIgnoreCase(record.tenantCode()) || record.year() < 1
            || record.versionCode() == null || record.versionCode().isBlank() || record.effectiveAt() == null) {
            throw new TenantLifecycleFenceException("科目初始化变更记录身份无效");
        }
        scope.requireWriteYear(record.year());
        requireOne(subjectSummaries.appendInitializationChange(scope, record), "科目初始化变更历史未命中唯一写入");
    }

    @Override
    public synchronized List<String> findOccupiedVersionCodes(
        TenantTableRouteService.SubjectInitializationScope scope, int year) {
        return subjectVersions.findInitializationOccupiedVersionCodes(scope, year);
    }

    @Override
    public synchronized List<String> findOccupiedVersionCodes(
        com.fms.tenant.TenantService.ProvisioningContext context, int year) {
        requireProvisioning(context, year);
        return subjectVersions.findProvisioningOccupiedVersionCodes(context, year);
    }

    @Override
    public synchronized AccountingSubjectVersionConfig saveVersion(
        TenantTableRouteService.SubjectInitializationScope scope, AccountingSubjectVersionConfig config) {
        if (scope == null || config == null || config.year() < 1
            || !scope.getTenantCode().equalsIgnoreCase(config.tenantCode())
            || config.versionCode() == null || config.versionCode().isBlank()
            || !"启用".equals(config.status()) || config.createdAt() == null
            || !AccountingSubjectVersionConfig.ACTIVE.equals(config.lifecycleStatus())) {
            throw new TenantLifecycleFenceException("科目初始化版本身份无效");
        }
        scope.requireWriteYear(config.year());
        if (!findVersions(scope, config.year()).isEmpty()) {
            throw new TenantLifecycleFenceException("科目初始化目标已存在年度版本");
        }
        String createdAt = config.createdAt().toString();
        List<AccountingSubjectVersionConfig> previous = config.year() <= 1 ? List.of()
            : findVersions(scope, config.year() - 1).stream()
                .filter(prior -> config.versionCode().equals(prior.versionCode())).toList();
        if (previous.size() > 1 || (!previous.isEmpty() && (previous.getFirst().autoReuse() != config.autoReuse()
            || !AccountingSubjectVersionConfig.ACTIVE.equals(previous.getFirst().lifecycleStatus())))) {
            throw new TenantLifecycleFenceException("科目初始化复用版本身份不唯一或属性不一致");
        }
        if (previous.isEmpty()) {
            requireOne(subjectVersions.insertInitializedVersionIdentity(scope, config.versionCode(), config.year(),
                config.autoReuse(), createdAt), "科目初始化版本身份未命中唯一写入");
        }
        requireOne(subjectVersions.insertInitializedYearVersion(scope, config.year(), config.versionCode(),
            config.status(), config.effectiveYears(), createdAt), "科目初始化年度版本关系未命中唯一写入");
        return config;
    }

    @Override
    public synchronized void saveYearEvent(TenantTableRouteService.SubjectInitializationScope scope,
        AccountingSubjectYearEventRow event) {
        if (scope == null || event == null || event.year() < 1 || event.versionCode() == null
            || !Set.of("启用", "停用").contains(event.actionCode()) || event.effectiveAtIso() == null
            || event.operatorIdentifier() == null || event.operatorIdentifier().isBlank()
            || event.changeReason() == null) {
            throw new TenantLifecycleFenceException("科目初始化年度事件身份无效");
        }
        scope.requireWriteYear(event.year());
        if (findVersions(scope, event.year()).stream().noneMatch(config -> event.versionCode().equals(config.versionCode()))) {
            throw new TenantLifecycleFenceException("科目初始化年度事件目标版本不存在");
        }
        try {
            java.time.Instant.parse(event.effectiveAtIso());
        } catch (java.time.format.DateTimeParseException failure) {
            throw new TenantLifecycleFenceException("科目初始化年度事件时刻无效");
        }
        requireOne(subjectVersions.appendInitializationYearEvent(scope, event), "科目初始化年度事件未命中唯一写入");
    }

    @Override
    public synchronized List<AccountingSubjectVersionConfig> findVersions(
        com.fms.tenant.TenantService.ProvisioningContext context, int year) {
        requireProvisioning(context, year);
        return subjectVersions.findProvisioningVersionSummaries(context, year).stream()
            .map(row -> row.toConfig(context.tenantCode(), year)).toList();
    }

    @Override
    public synchronized List<AccountingSubjectRecord> findByTenantAndYear(
        com.fms.tenant.TenantService.ProvisioningContext context, int year) {
        requireProvisioning(context, year);
        return subjectSummaries.findProvisioningSubjects(context, year).stream()
            .map(row -> record(context.tenantCode(), row)).toList();
    }

    @Override
    public List<AccountingSubjectVersionConfig> lockSystemPresetCandidates(
        com.fms.tenant.TenantService.ProvisioningContext context, int year) {
        requireProvisioning(context, year);
        return subjectVersions.lockProvisioningSystemPresetCandidates(context, year).stream()
            .map(row -> row.toConfig("SYSTEM", year)).toList();
    }

    @Override
    public List<AccountingSubjectRecord> findSystemPresetSubjects(
        com.fms.tenant.TenantService.ProvisioningContext context, int year, String versionCode) {
        requireProvisioning(context, year);
        if (!context.getFrozenSubjectPresetVersionCode().equals(versionCode)) {
            throw new TenantLifecycleFenceException("系统预置科目版本与企业创建预留不一致");
        }
        return subjectSummaries.findProvisioningSystemPresetSubjects(context, year, versionCode).stream()
            .map(row -> record("SYSTEM", row)).toList();
    }

    @Override
    public synchronized void save(com.fms.tenant.TenantService.ProvisioningContext context,
        AccountingSubjectRecord record) {
        requireProvisioning(context, record == null ? 0 : record.year());
        requireRecordIdentity(context.tenantCode(), record);
        requireOne(subjectSummaries.insertProvisionedSubject(context, row(record)), "企业创建科目未命中唯一写入");
    }

    @Override
    public synchronized void saveAll(com.fms.tenant.TenantService.ProvisioningContext context,
        List<AccountingSubjectRecord> records) {
        if (records == null) throw new TenantLifecycleFenceException("企业创建科目批量写入数据无效");
        for (AccountingSubjectRecord record : records) save(context, record);
    }

    @Override
    public synchronized void saveChange(com.fms.tenant.TenantService.ProvisioningContext context,
        AccountingSubjectChangeRecord record) {
        requireProvisioning(context, record == null ? 0 : record.year());
        if (record.tenantCode() == null || !context.tenantCode().equalsIgnoreCase(record.tenantCode())
            || record.versionCode() == null || record.versionCode().isBlank()
            || record.effectiveAt() == null) throw new TenantLifecycleFenceException("企业创建科目变更记录身份无效");
        requireOne(subjectSummaries.appendProvisioningChange(context, record), "企业创建科目变更历史未命中唯一写入");
    }

    @Override
    public synchronized AccountingSubjectVersionConfig saveVersion(
        com.fms.tenant.TenantService.ProvisioningContext context, AccountingSubjectVersionConfig config) {
        if (config == null) throw new TenantLifecycleFenceException("企业创建科目版本配置无效");
        requireProvisioning(context, config.year());
        if (!context.tenantCode().equalsIgnoreCase(config.tenantCode()) || config.versionCode() == null
            || config.versionCode().isBlank() || !"启用".equals(config.status()) || config.createdAt() == null
            || !AccountingSubjectVersionConfig.ACTIVE.equals(config.lifecycleStatus())) {
            throw new TenantLifecycleFenceException("企业创建科目版本身份无效");
        }
        if (!findVersions(context, config.year()).isEmpty()) {
            throw new TenantLifecycleFenceException("企业创建初始化目标已存在科目版本");
        }
        String createdAt = config.createdAt().toString();
        requireOne(subjectVersions.insertProvisionedVersionIdentity(context, config.versionCode(), config.year(),
            config.autoReuse(), createdAt), "企业创建科目版本身份未命中唯一写入");
        requireOne(subjectVersions.insertProvisionedYearVersion(context, config.year(), config.versionCode(),
            config.status(), config.effectiveYears(), createdAt), "企业创建年度科目版本关系未命中唯一写入");
        return config;
    }

    @Override
    public synchronized void saveYearEvent(com.fms.tenant.TenantService.ProvisioningContext context,
        AccountingSubjectYearEventRow event) {
        requireProvisioning(context, event == null ? 0 : event.year());
        if (event.versionCode() == null || !event.versionCode().startsWith(context.tenantCode() + "-" + event.year() + "-")
            || !Set.of("启用", "停用").contains(event.actionCode()) || event.effectiveAtIso() == null
            || event.operatorIdentifier() == null || event.operatorIdentifier().isBlank()
            || event.changeReason() == null) throw new TenantLifecycleFenceException("企业创建科目年度事件身份无效");
        try {
            java.time.Instant.parse(event.effectiveAtIso());
        } catch (java.time.format.DateTimeParseException failure) {
            throw new TenantLifecycleFenceException("企业创建科目年度事件时刻无效");
        }
        requireOne(subjectVersions.appendProvisionedYearEvent(context, event), "企业创建科目年度事件未命中唯一写入");
    }

    @Override
    public synchronized void markUsed(com.fms.tenant.TenantService.ProvisioningContext context,
        int year, String versionCode, String subjectCode, String usage) {
        requireProvisioning(context, year);
        AccountingSubjectRepository.validateBusinessSubjectUsage(subjectCode, usage);
        if (versionCode == null || versionCode.isBlank()
            || findVersions(context, year).stream().noneMatch(config -> versionCode.equals(config.versionCode()))) {
            throw new TenantLifecycleFenceException("企业创建科目引用标记版本关系无效");
        }
        subjectSummaries.markProvisionedSubjectUsed(context, year, versionCode, subjectCode, usage);
    }

    @Override
    public synchronized List<AccountingSubjectVersionConfig> findSystemPresetVersions(
        TenantTableRouteService.SystemSubjectPresetScope scope, int year) {
        requireSystemPresetScope(scope, year);
        var rows = scope.getAction() == TenantTableRouteService.SystemSubjectPresetAction.COPY_DRAFT
            ? scope.findCopyVersions(year) : subjectVersions.findSystemPresetVersions(scope, year);
        return rows.stream()
            .map(row -> row.toConfig("SYSTEM", year)).toList();
    }

    @Override
    public List<AccountingSubjectVersionConfig> findSystemPresetVersions(
        TenantTableRouteService.SubjectVersionManageScope scope, int year) {
        if (scope == null || year < 1 || scope.getAction() != TenantTableRouteService.SubjectVersionManageAction.COPY) {
            throw new TenantLifecycleFenceException("企业复制系统预置版本读取范围无效");
        }
        return subjectVersions.lockSystemPresetVersionsForEnterpriseCopy(scope, year).stream()
            .map(row -> row.toConfig("SYSTEM", year)).toList();
    }

    @Override
    public List<AccountingSubjectVersionConfig> lockSystemPresetVersionForCopy(
        TenantTableRouteService.SystemSubjectPresetScope scope, int year, String versionCode) {
        requireSystemPresetTarget(scope, year, versionCode);
        return scope.lockCopyVersion(year, versionCode).stream()
            .map(row -> row.toConfig("SYSTEM", year)).toList();
    }

    @Override
    // 等待公共版本行锁时不持有仓储监视器，已持行锁的写者仍须读取树和历史。
    public List<AccountingSubjectVersionConfig> lockSystemPresetVersionForStatusChange(
        TenantTableRouteService.SystemSubjectPresetScope scope, int year, String versionCode) {
        requireSystemPresetTarget(scope, year, versionCode);
        return scope.lockStatusVersion(year, versionCode).stream()
            .map(row -> row.toConfig("SYSTEM", year)).toList();
    }

    @Override
    public List<AccountingSubjectRecord> findSystemPresetSubjects(
        TenantTableRouteService.SystemSubjectPresetScope scope, int year, String versionCode) {
        requireSystemPresetTarget(scope, year, versionCode);
        var rows = scope.getAction() == TenantTableRouteService.SystemSubjectPresetAction.COPY_DRAFT
            ? scope.findCopySubjects(year, versionCode) : subjectSummaries.findSystemPresetSubjects(scope, year, versionCode);
        return rows.stream()
            .map(row -> record("SYSTEM", row)).toList();
    }

    @Override
    public synchronized List<AccountingSubjectChangeRecord> findSystemPresetChanges(
        TenantTableRouteService.SystemSubjectPresetScope scope, int year) {
        requireSystemPresetScope(scope, year);
        if (scope.getAction() == TenantTableRouteService.SystemSubjectPresetAction.COPY_DRAFT) {
            return scope.findCopyChanges(year).stream()
                .map(row -> ((AccountingSubjectChangeRow) row).toRecord("SYSTEM")).toList();
        }
        return subjectSummaries.findSystemPresetChanges(scope, year).stream()
            .map(row -> row.toRecord("SYSTEM")).toList();
    }

    @Override
    public synchronized long countSystemPresetSubjects(TenantTableRouteService.SystemSubjectPresetScope scope,
        int year, String versionCode) {
        requireSystemPresetTarget(scope, year, versionCode);
        return subjectSummaries.countSystemPresetSubjects(scope, year, versionCode);
    }

    @Override
    public List<AccountingSubjectRecord> findSystemPresetSubjectsForCopy(
        TenantTableRouteService.SubjectVersionManageScope scope, int year, String versionCode) {
        if (scope == null || year < 1 || versionCode == null || versionCode.isBlank()
            || scope.getAction() != TenantTableRouteService.SubjectVersionManageAction.COPY) {
            throw new TenantLifecycleFenceException("企业复制系统预置内容读取目标无效");
        }
        return subjectSummaries.findSystemPresetSubjectsForCopy(scope, year, versionCode).stream()
            .map(row -> record("SYSTEM", row)).toList();
    }

    @Override
    public void writeSystemPresetDraftSubject(TenantTableRouteService.SystemSubjectPresetScope scope,
        AccountingSubjectRecord subject, AccountingSubjectRecord changedParent, boolean insert,
        AccountingSubjectMapper.SystemPresetCopyChange change) {
        requireSystemPresetTarget(scope, subject.year(), subject.versionCode());
        scope.writeDraftSubject(row(subject), changedParent == null ? null : row(changedParent), insert, change);
    }

    @Override
    public synchronized void insertSystemPresetSubjects(
        TenantTableRouteService.SystemSubjectPresetScope scope, List<AccountingSubjectRecord> records) {
        if (scope == null || records == null || records.isEmpty()) {
            throw new TenantLifecycleFenceException("系统科目预置批量写入范围无效");
        }
        AccountingSubjectRecord first = records.getFirst();
        int year = first.year();
        String versionCode = first.versionCode();
        if (year < 1 || versionCode == null || versionCode.isBlank()
            || records.stream().anyMatch(record -> record == null || !"SYSTEM".equals(record.tenantCode())
                || record.year() != year || !versionCode.equals(record.versionCode()))) {
            throw new TenantLifecycleFenceException("系统科目预置批量记录身份不一致");
        }
        requireSystemPresetScope(scope, year);
        List<AccountingSubjectRow> rows = records.stream().map(this::row).toList();
        requireAffected(rows.size(), scope.insertCopySubjects(rows),
            "系统科目预置批量写入数量不符");
    }

    @Override
    public synchronized AccountingSubjectVersionConfig insertSystemPresetVersion(
        TenantTableRouteService.SystemSubjectPresetScope scope, AccountingSubjectVersionConfig config) {
        if (config == null || !"SYSTEM".equals(config.tenantCode()) || config.year() < 1
            || config.versionCode() == null || config.versionCode().isBlank() || config.createdAt() == null
            || !"草稿".equals(config.status())) {
            throw new TenantLifecycleFenceException("系统科目预置版本插入记录无效");
        }
        requireSystemPresetScope(scope, config.year());
        var version = new AccountingSubjectVersionMapper.SystemPresetCopyVersion(config.year(), config.versionCode(),
            config.status(), config.effectiveYears(), config.autoReuse(), config.createdAt().toString());
        requireOne(scope.insertCopyVersion(version), "系统科目预置版本未命中唯一插入");
        return config;
    }

    @Override
    public synchronized int updateSystemPresetVersionStatus(
        TenantTableRouteService.SystemSubjectPresetScope scope, int year, String versionCode, String status) {
        requireSystemPresetTarget(scope, year, versionCode);
        if (!Set.of("草稿", "已发布", "已取消发布").contains(status)) {
            throw new TenantLifecycleFenceException("系统科目预置版本状态无效");
        }
        int changed = scope.updateStatusVersion(year, versionCode, status);
        requireOne(changed, "系统科目预置版本状态未命中唯一记录");
        return changed;
    }

    @Override
    public synchronized void saveSystemPresetChange(
        TenantTableRouteService.SystemSubjectPresetScope scope, AccountingSubjectChangeRecord record) {
        if (scope == null || record == null || record.changeId() != 0
            || !"SYSTEM".equals(record.tenantCode()) || record.year() < 1 || record.versionCode() == null
            || record.versionCode().isBlank() || record.subjectCode() == null || record.subjectCode().isBlank()
            || record.effectiveAt() == null) throw new TenantLifecycleFenceException("系统科目预置变更身份无效");
        requireSystemPresetScope(scope, record.year());
        var change = new AccountingSubjectMapper.SystemPresetCopyChange(record.year(), record.versionCode(),
            record.subjectCode(), record.subjectName(), record.category(), record.level(), record.parentCode(),
            record.leaf(), record.enabled(), record.direction(), record.auxiliaryRule(), record.changeType(),
            record.changeSummary(), record.operator(), record.changeReason(), record.effectiveAt().toString());
        requireOne(scope.insertCopyChange(change), "系统科目预置变更历史未命中唯一写入");
    }

    private void requireSystemPresetScope(TenantTableRouteService.SystemSubjectPresetScope scope, int year) {
        if (scope == null || year < 1 || scope.getAction() == null) {
            throw new TenantLifecycleFenceException("系统科目预置操作范围无效");
        }
    }

    private void requireSystemPresetTarget(TenantTableRouteService.SystemSubjectPresetScope scope, int year,
        String versionCode) {
        if (versionCode == null || versionCode.isBlank()) {
            throw new TenantLifecycleFenceException("系统科目预置版本目标无效");
        }
        requireSystemPresetScope(scope, year);
    }

    private static void requireAffected(int expected, int affected, String message) {
        if (affected != expected) throw new TenantLifecycleFenceException(message);
    }

    private static void requireRecordIdentity(String tenantCode, AccountingSubjectRecord record) {
        if (tenantCode == null || record == null || record.tenantCode() == null || record.year() < 1
            || !tenantCode.equalsIgnoreCase(record.tenantCode()) || record.versionCode() == null
            || record.versionCode().isBlank() || record.subjectCode() == null || record.subjectCode().isBlank()) {
            throw new TenantLifecycleFenceException("科目记录身份无效");
        }
    }

    private static void requireProvisioning(com.fms.tenant.TenantService.ProvisioningContext context, int year) {
        com.fms.tenant.TenantService.ProvisioningContext.requireForMapper(context);
        if (year != context.getFrozenBusinessYear()) {
            throw new TenantLifecycleFenceException("企业创建科目年度与创建预留不一致");
        }
    }

    @Override
    public synchronized void saveChange(AccountingSubjectChangeRecord record) {
        throw unscopedAccess();
    }

    @Override
    public synchronized AccountingSubjectVersionConfig saveVersion(AccountingSubjectVersionConfig config) {
        throw unscopedAccess();
    }

    @Override
    public synchronized void deleteVersion(String tenantCode, int year, String versionCode) {
        throw unscopedAccess();
    }

    @Override
    public synchronized void delete(String tenantCode, int year, String subjectCode) {
        throw unscopedAccess();
    }

    @Override
    public synchronized void delete(String tenantCode, int year, String versionCode, String subjectCode) {
        throw unscopedAccess();
    }

    @Override
    public synchronized void clear() {
        throw unscopedAccess();
    }
    private AccountingSubjectRecord record(String tenantCode, AccountingSubjectRow row) {
        return record(tenantCode, row, objectMapper);
    }

    static AccountingSubjectRecord record(String tenantCode, AccountingSubjectRow row, ObjectMapper objectMapper) {
        return new AccountingSubjectRecord(tenantCode, row.getYear(), row.getVersionCode(), row.getSubjectCode(),
            row.getParentCode(), row.getSubjectName(), row.getCategory(), row.getDirection(), row.getLevel(),
            AccountingSubjectRow.decodeBooleanFlag("科目启用", row.getEnabled()), row.getSource(),
            AccountingSubjectRow.decodeBooleanFlag("科目末级", row.getLeaf()), row.getRemark(),
            usedBy(row.getUsedByJson(), objectMapper),
            row.getSourceTemplateCode(), row.getSourceTemplateVersion(), row.getGeneratedAtUtc(),
            row.getGeneratedByUserId(), row.getSubjectId(), row.getStableSubjectId(),
            row.getInheritedFromSubjectId(), row.getInheritedFromRevision(), row.getContentRevision());
    }

    private static String requireBusinessWriteVersionCode(List<AccountingSubjectYearVersionRow> targets, int year) {
        // 写事务不能把已证的缺年版当成空科目集合，否则下游可能把空集当成可提交的结果。
        String versionCode = activeBusinessVersionCode(targets, year);
        if (versionCode == null) throw new SubjectYearVersionMissingException(year);
        return versionCode;
    }

    private static String activeBusinessVersionCode(List<AccountingSubjectYearVersionRow> targets, int year) {
        if (targets.isEmpty()) return null;
        if (targets.size() != 1) throw new TenantLifecycleFenceException("年度科目存在多个启用版本");
        AccountingSubjectYearVersionRow target = targets.getFirst();
        if (target.year() != year || !"启用".equals(target.status())
            || !Integer.valueOf(year).equals(target.activeYear())
            || target.versionCode() == null || target.versionCode().isBlank()) {
            throw new TenantLifecycleFenceException("年度科目启用关系目标无效");
        }
        return target.versionCode();
    }

    private static Set<String> usedBy(String json, ObjectMapper objectMapper) {
        if (json == null || json.isBlank()) return Set.of();
        try {
            Set<String> references = objectMapper.readValue(json, new TypeReference<Set<String>>() {});
            return references == null ? Set.of() : Set.copyOf(references);
        } catch (JsonProcessingException | IllegalArgumentException | NullPointerException failure) {
            throw new IllegalStateException("科目引用标记读取失败", failure);
        }
    }
}
