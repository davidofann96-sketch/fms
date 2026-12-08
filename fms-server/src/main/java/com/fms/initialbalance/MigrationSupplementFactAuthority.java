package com.fms.initialbalance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.auxiliary.AuxiliaryService;
import com.fms.common.exception.BusinessException;
import com.fms.period.AccountingPeriodService.InitialBalanceAnchor;
import com.fms.report.CashFlowItemCatalog;
import com.fms.subject.AccountingSubjectResponse;
import com.fms.subject.AccountingSubjectService;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** 余额迁移草稿的人工核对依据。以原文逐列核对金额和口径，以当前企业的真实来源定位对象。 */
@Service
public final class MigrationSupplementFactAuthority {
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    private static final Set<String> LOCATORS = Set.of("sourceNamespace", "sourceLedgerKey", "sourceObjectKey", "sourceLineKey");
    private static final Map<String, String> PURPOSE_NAMES = Map.of("账簿本年累计", "LEDGER_YTD",
        "报表期初", "REPORT_OPENING", "正常损益", "NORMAL_PROFIT", "建账前现金流", "CASH_FLOW", "比较数据", "COMPARATIVE");
    private final AccountingSubjectService subjects;
    private final InitialBalanceService balances;
    private final AuxiliaryService auxiliary;
    private final CashFlowItemCatalog cashFlow;

    public MigrationSupplementFactAuthority(AccountingSubjectService subjects, InitialBalanceService balances,
        AuxiliaryService auxiliary, CashFlowItemCatalog cashFlow) {
        this.subjects = subjects;
        this.balances = balances;
        this.auxiliary = auxiliary;
        this.cashFlow = cashFlow;
    }

    public record Evidence(JsonNode basis, JsonNode stableIdentity) { }

    public Evidence validate(AccountingBusinessReadScope scope, InitialBalanceAnchor anchor,
        MigrationSupplementService.SaveRequest request, BigDecimal functional, BigDecimal original) {
        scope.checkCurrentAction();
        var basis = request.basis();
        if (basis == null || !basis.isObject() || !"RECONCILED_ORIGINAL_ROW".equals(basis.path("kind").textValue())) {
            throw invalid("请提供已核对的原系统原行，凭证号或单独的说明不能作为迁移依据");
        }
        if (anchor.period().startDate() == null || !scope.getTenantCode().equals(anchor.period().tenantCode())
            || !"BALANCE_MIGRATION".equals(anchor.bookkeeping().migrationMode())
            || !request.rangeEnd().isBefore(anchor.period().startDate())) {
            throw invalid("累计必须属于本企余额迁移明细起点之前的实际区间");
        }
        boolean needsCorrections = ("LEDGER_YTD".equals(request.purpose()) || "CASH_FLOW".equals(request.purpose()))
            && (functional.signum() < 0 || original != null && original.signum() < 0);
        if (!needsCorrections && basis.has("negativeEvidence")) throw invalid("本项累计不适用负净额的原单和更正依据");
        var evidence = JSON.objectNode().put("kind", "RECONCILED_ORIGINAL_ROW");
        var identity = JSON.objectNode();
        var row = new OriginalRow(basis);
        // 明细和同范围核对都复用这组来源定位，所以正额、零额也须从实际原行逐项核实。
        for (String key : LOCATORS) {
            String value = text(basis, key, 256);
            row.equal(row.cell(key), value, key);
            evidence.put(key, value);
            identity.put(key, value);
        }
        String currencyStatus = text(basis, "originalCurrencyStatus", 32);
        if (!(original != null ? "PROVIDED".equals(currencyStatus)
            : Set.of("NOT_PROVIDED", "NOT_APPLICABLE").contains(currencyStatus))) throw invalid("原币来源状态与原币数值不符");
        evidence.put("originalCurrencyStatus", currencyStatus);
        String purpose = row.cell("purpose");
        row.equal(PURPOSE_NAMES.getOrDefault(purpose, purpose), request.purpose(), "用途");
        row.equal(row.cell("metricCode"), request.metricCode(), "指标");
        row.equal(row.cell("rangeStart"), request.rangeStart().toString(), "起日");
        row.equal(row.cell("rangeEnd"), request.rangeEnd().toString(), "止日");
        if (row.mapped("businessYear")) {
            row.equal(row.cell("businessYear"), Integer.toString(request.businessYear()), "所属年度");
        } else if (request.businessYear() != request.rangeStart().getYear() || request.businessYear() != request.rangeEnd().getYear()) {
            throw invalid("跨年或与自然年不同的累计须从原行核实所属业务年度");
        }
        row.equal(direction(row.cell("direction")), request.direction(), "方向");
        if (Set.of("LEDGER_YTD", "REPORT_OPENING").contains(request.purpose())
            && !Set.of("DEBIT", "CREDIT").contains(request.direction())) throw invalid("本科目累计需要明确借贷方向");
        row.equal(row.cell("functionalCurrency"), request.functionalCurrency(), "本币");
        row.amount("functionalAmount", functional);
        if (request.originalCurrency() != null) {
            if ("NOT_APPLICABLE".equals(currencyStatus)) throw invalid("原币不适用时不能指定原币");
            row.equal(row.cell("originalCurrency"), request.originalCurrency(), "原币");
        } else if (row.mapped("originalCurrency") && !row.cell("originalCurrency").isEmpty()) {
            throw invalid("原行含原币币种，须按原值保存");
        }
        if (original != null) row.amount("originalAmount", original);
        else if (row.mapped("originalAmount") && !row.cell("originalAmount").isEmpty()) {
            throw invalid("原行含原币金额，须按原值保存");
        }
        var object = JSON.objectNode();
        if ("CASH_FLOW".equals(request.purpose())) {
            String item = text(basis, "cashFlowItemKey", 256);
            if (basis.hasNonNull("stableSubjectId") || basis.hasNonNull("subjectVersionCode")
                || basis.hasNonNull("combination") && (!basis.get("combination").isArray() || !basis.get("combination").isEmpty())
                || cashFlow.items(scope, anchor.bookkeeping().accountingStandard()).stream()
                    .filter(candidate -> item.equals(candidate.itemKey())).count() != 1) {
                throw invalid("现金流项目不在本企当前可核目录，或夹带其他对象");
            }
            row.equal(row.cell("objectCode"), item, "现金流项目");
            object.put("cashFlowItemKey", item);
        } else {
            if (basis.hasNonNull("cashFlowItemKey")) throw invalid("科目用途不能夹带现金流项目");
            verifySubject(scope, basis, row, object);
        }
        identity.setAll(object);
        evidence.setAll(object);
        if (needsCorrections) {
            evidence.set("negativeEvidence", NegativeMigrationSourceEvidence.verify(basis.get("negativeEvidence"),
                row, identity, request, functional, original));
        }
        row.finish(evidence);
        return new Evidence(evidence, identity);
    }

    private void verifySubject(AccountingBusinessReadScope scope, JsonNode basis, OriginalRow row, ObjectNode object) {
        String stableId = text(basis, "stableSubjectId", 19);
        String version = text(basis, "subjectVersionCode", 128);
        if (!scope.getVersionCode().equals(version)) throw invalid("请重选本企当前首次迁移科目版本");
        var versionSubjects = subjects.findBusinessSubjects(scope);
        var matches = versionSubjects.stream().filter(s -> stableId.equals(s.stableSubjectId())).toList();
        if (matches.size() != 1) throw invalid("无法定位本企本版唯一科目");
        AccountingSubjectResponse subject = matches.getFirst();
        if (!subject.enabled() || !subject.leaf() || !scope.getTenantCode().equals(subject.tenantCode())
            || scope.getYear() != subject.year() || !version.equals(subject.versionCode())) throw invalid("迁移科目不属于本企可用末级范围");
        row.equal(row.cell("objectCode"), subject.subjectCode(), "科目");
        object.put("stableSubjectId", stableId).put("subjectVersionCode", version);
        var requirements = balances.migrationSupplementRequirements(scope, subject, versionSubjects);
        JsonNode selections = basis.get("combination");
        if (selections == null || !selections.isArray()) throw invalid("请明确完整辅助组合，未分项时传空数组");
        var values = new TreeMap<String, AuxiliaryService.BusinessValue>();
        for (var selection : selections) {
            String dimension = text(selection, "dimCode", 128);
            String value = text(selection, "valueId", 19);
            if (!requirements.containsKey(dimension) || !value.matches("[1-9][0-9]{0,18}")
                || values.containsKey(dimension)) throw invalid("组合维度重复或不适用");
            long id;
            try {
                id = Long.parseLong(value);
            } catch (NumberFormatException ex) {
                throw invalid("辅助值标识无效");
            }
            auxiliary.findBusinessDimension(scope, dimension).filter(AuxiliaryService.BusinessDimension::enabled)
                .orElseThrow(() -> invalid("原组合维度不可用"));
            var verified = auxiliary.findBusinessValueById(scope, dimension, id)
                .filter(AuxiliaryService.BusinessValue::enabled).orElseThrow(() -> invalid("原组合辅助值不可用"));
            values.put(dimension, verified);
        }
        // 科目总额和完整组合是两个统计粒度；只在录入分项时要求该组合满足原期初必填维度。
        if (!values.isEmpty() && requirements.entrySet().stream().anyMatch(e -> e.getValue() && !values.containsKey(e.getKey()))) {
            throw invalid("完整组合缺少必需的维度和值");
        }
        var combination = object.putArray("combination");
        var cells = new TreeMap<String, String>();
        values.forEach((dim, value) -> {
            combination.addObject().put("dimCode", dim).put("valueId", value.valueId());
            cells.put(dim, value.valueCode());
        });
        if (!cells.isEmpty() || row.mapped("combination")) {
            // 显式逐对解出整个原组合，防止维度或值含分隔符时由拼接产生同一文本。
            if (!combinationCodes(row.cell("combination")).equals(cells)) throw invalid("原行完整辅助组合与所选值不符");
        }
    }

    static Map<String, String> combinationCodes(String combinationText) {
        Map<String, String> actual = new HashMap<>();
        if (!combinationText.isEmpty()) {
            for (String part : combinationText.split(",", -1)) {
                String[] pair = part.split("=", -1);
                if (pair.length != 2 || pair[0].isBlank() || pair[1].isBlank()
                    || actual.putIfAbsent(pair[0], pair[1]) != null) throw invalid("原行的辅助组合无法唯一解释");
            }
        }
        return actual;
    }

    static String purposeCode(String raw) { return PURPOSE_NAMES.getOrDefault(raw, raw); }

    static String direction(String raw) {
        return switch (raw) {
            case "借", "借方" -> "DEBIT";
            case "贷", "贷方" -> "CREDIT";
            default -> raw;
        };
    }

    static String text(JsonNode node, String key, int limit) {
        JsonNode token = node == null ? null : node.get(key);
        if (token == null || !token.isTextual()) throw invalid("迁移依据缺少有效字段 " + key);
        String value = token.textValue();
        if (value.isBlank() || !value.equals(value.strip()) || value.length() > limit
            || !StandardCharsets.UTF_8.newEncoder().canEncode(value)
            || value.chars().anyMatch(Character::isISOControl)) throw invalid("迁移依据字段无效 " + key);
        return value;
    }

    /** 金额和范围取自实际粘贴的原行。映射只指定原列，无法用另一组请求数值代替原件。 */
    static final class OriginalRow {
        final String original;
        final JsonNode mapping;
        final Map<String, String> fields = new HashMap<>();
        final Set<String> used = new HashSet<>();
        final Set<String> usedHeaders = new HashSet<>();

        OriginalRow(JsonNode basis) {
            // 文件引用只能由原导入批次反读。随请求附上的文本不能证明它来自该文件行。
            if (basis.has("fileRow")) throw invalid("无法从原导入批次核实该文件行，请提供可核对的原件原文");
            JsonNode raw = basis.get("originalText");
            mapping = basis.get("columns");
            if (raw == null || !raw.isTextual() || raw.textValue().length() > 65536
                || mapping == null || !mapping.isObject()) throw invalid("请提供原列标题、原行及列对应关系");
            original = raw.textValue();
            if (!StandardCharsets.UTF_8.newEncoder().canEncode(original)
                || original.chars().anyMatch(code -> Character.isISOControl(code) && code != '\t' && code != '\r' && code != '\n')) {
                throw invalid("原文包含无法无损保存的字符");
            }
            String[] lines = original.lines().toArray(String[]::new);
            if (lines.length != 2) throw invalid("原文须包含一行标题和一行对应的制表符分隔原记录");
            String[] headers = lines[0].split("\t", -1);
            String[] cells = lines[1].split("\t", -1);
            if (headers.length != cells.length) throw invalid("原行列数与标题不一致");
            for (int i = 0; i < headers.length; i++) {
                if (headers[i].isBlank() || fields.putIfAbsent(headers[i], cells[i]) != null) {
                    throw invalid("原列标题为空或重复，无法唯一定位原值");
                }
            }
        }

        boolean mapped(String field) { return mapping.has(field); }

        String checkedCell(String field) {
            if (!used.contains(field)) throw invalid("原累计尚未核对 " + field);
            return fields.get(mapping.get(field).textValue());
        }

        String cell(String field) {
            String header = text(mapping, field, 256);
            if (!usedHeaders.add(header) || !fields.containsKey(header)) throw invalid("原件列缺失或重复绑定 " + field);
            used.add(field);
            return fields.get(header);
        }

        void equal(String actual, String expected, String label) {
            if (!actual.equals(expected)) throw invalid("原行" + label + "与本次录入不一致");
        }

        void amount(String field, BigDecimal expected) {
            String value = cell(field);
            if (!value.matches("[+-]?[0-9]+(?:\\.[0-9]+)?") || new BigDecimal(value).compareTo(expected) != 0) {
                throw invalid("原行金额与本次录入的精确值不一致");
            }
        }

        void finish(ObjectNode evidence) {
            if (mapped("sourceRevision")) {
                evidence.put("sourceRevision", cell("sourceRevision"));
                text(evidence, "sourceRevision", 256);
            }
            if (mapping.size() != used.size()) throw invalid("存在未核实或不适用的原列映射");
            evidence.put("originalText", original).set("columns", mapping.deepCopy());
        }
    }

    static BusinessException invalid(String message) {
        return new BusinessException(4001, message, HttpStatus.BAD_REQUEST);
    }
}
