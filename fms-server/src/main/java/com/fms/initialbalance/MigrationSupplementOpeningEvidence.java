package com.fms.initialbalance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.initialbalance.InitialBalanceService.MigrationTransferBalance;
import com.fms.initialbalance.MigrationSupplementFactAuthority.OriginalRow;
import com.fms.period.AccountingPeriodService.InitialBalanceAnchor;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import java.math.BigDecimal;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.stereotype.Service;

import static com.fms.initialbalance.MigrationSupplementFactAuthority.direction;
import static com.fms.initialbalance.MigrationSupplementFactAuthority.invalid;
import static com.fms.initialbalance.MigrationSupplementFactAuthority.text;

/** 将可用于报表年初复算的原件绑定到一条实存的借方或贷方累计。另一方向仍须从其独立提交的修订读取。 */
@Service
final class MigrationSupplementOpeningEvidence {
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    private final InitialBalanceService balances;

    MigrationSupplementOpeningEvidence(InitialBalanceService balances) {
        this.balances = balances;
    }

    ObjectNode verify(AccountingBusinessReadScope scope, InitialBalanceAnchor anchor,
        MigrationSupplementService.SaveRequest request, JsonNode verifiedBasis, BigDecimal functional, BigDecimal original) {
        JsonNode proof = request.basis().get("openingEvidence");
        if (!"LEDGER_YTD".equals(request.purpose()) || proof == null || !proof.isObject()
            || !proof.path("transferRow").isObject() || !proof.path("annualRow").isObject()) {
            throw invalid("年初推导依据须随本年累计同时提供转入余额对账原行和年度累计对账原行");
        }

        Map<String, String> valueIds = new TreeMap<>();
        for (JsonNode selection : verifiedBasis.path("combination")) {
            valueIds.put(text(selection, "dimCode", 128), text(selection, "valueId", 19));
        }
        var transfer = balances.resolveMigrationTransferBalance(scope, anchor, text(verifiedBasis, "stableSubjectId", 19),
            text(verifiedBasis, "subjectVersionCode", 128), valueIds);
        // 原件使用原辅助值编码，真实余额按稳定值ID读取。两种标识的对应已随本条累计的原行逐项核过。
        Map<String, String> valueCodes = valueIds.isEmpty() ? Map.of()
            : combinationCodes(new OriginalRow(verifiedBasis).cell("combination"));
        JsonNode transferInput = proof.get("transferRow");
        JsonNode annualInput = proof.get("annualRow");
        var transferRow = new OriginalRow(transferInput);
        var annualRow = new OriginalRow(annualInput);
        ObjectNode transferSource = verifyScope(transferRow, request, verifiedBasis, transfer, valueCodes);
        ObjectNode annualSource = verifyScope(annualRow, request, verifiedBasis, transfer, valueCodes);

        var result = JSON.objectNode();
        result.set("checkedTransfer", transferBinding(transferRow, transfer, scope.getYear(), request));
        result.set("checkedAnnual", annualBinding(annualRow, transfer, request, functional, original));
        transferRow.finish(transferSource);
        annualRow.finish(annualSource);
        result.set("transferRow", transferSource);
        result.set("annualRow", annualSource);
        return result;
    }

    private static ObjectNode verifyScope(OriginalRow row, MigrationSupplementService.SaveRequest request,
        JsonNode verifiedBasis, MigrationTransferBalance transfer, Map<String, String> valueCodes) {
        var source = JSON.objectNode();
        for (String field : new String[]{"sourceNamespace", "sourceLedgerKey", "sourceObjectKey", "sourceLineKey"}) {
            source.put(field, row.cell(field));
            text(source, field, 256);
        }
        for (String field : new String[]{"sourceNamespace", "sourceLedgerKey"}) {
            row.equal(source.get(field).textValue(), text(verifiedBasis, field, 256), field);
        }
        row.equal(row.cell("objectCode"), transfer.subjectCode(), "科目");
        row.equal(row.cell("subjectVersionCode"), transfer.versionCode(), "科目版本");
        String combination = row.cell("combination");
        if (valueCodes.isEmpty()) {
            if (!Set.of("SUBJECT_TOTAL", "科目总额").contains(combination)) throw invalid("对账原件须明确为科目总额");
        } else if (!valueCodes.equals(combinationCodes(combination))) {
            throw invalid("对账原件的完整辅助组合与本条累计不一致");
        }
        row.equal(row.cell("functionalCurrency"), request.functionalCurrency(), "本位币");
        if (request.originalCurrency() != null || row.mapped("originalCurrency")) {
            row.equal(row.cell("originalCurrency"), request.originalCurrency() == null ? "" : request.originalCurrency(), "原币");
        }
        return source;
    }

    private static ObjectNode transferBinding(OriginalRow row, MigrationTransferBalance transfer, int year,
        MigrationSupplementService.SaveRequest request) {
        row.equal(row.cell("transferDate"), transfer.asOf().toString(), "转入时点");
        row.equal(direction(row.cell("direction")), transfer.direction(), "实际转入余额方向");
        row.amount("functionalAmount", transfer.amount());
        var checked = JSON.objectNode().put("periodId", transfer.periodId()).put("sourceYear", year)
            .put("versionCode", transfer.versionCode()).put("stableSubjectId", transfer.stableSubjectId())
            .put("subjectCode", transfer.subjectCode()).put("asOf", transfer.asOf().toString())
            .put("direction", transfer.direction()).put("amount", decimal(transfer.amount()))
            .put("functionalCurrency", request.functionalCurrency()).put("originalCurrency", request.originalCurrency());
        var combination = checked.putObject("combination");
        transfer.combination().forEach(combination::put);
        if (row.mapped("originalAmount")) {
            if (request.originalCurrency() == null) throw invalid("转入对账原件提供原币金额时须能定位原币币种");
            // BE-02/03的实际转入值为本位币金额；原件的原币金额单独保留来源。
            checked.put("sourceOriginalAmount", decimal(amount(row, "originalAmount")));
        }
        return checked;
    }

    private static ObjectNode annualBinding(OriginalRow row, MigrationTransferBalance transfer,
        MigrationSupplementService.SaveRequest request, BigDecimal functional, BigDecimal original) {
        row.equal(row.cell("businessYear"), Integer.toString(request.businessYear()), "所属财政年度");
        row.equal(row.cell("fiscalYearStart"), request.rangeStart().toString(), "原账套年度起始日");
        row.equal(row.cell("rangeStart"), request.rangeStart().toString(), "统计起日");
        row.equal(row.cell("rangeEnd"), request.rangeEnd().toString(), "统计止日");
        if (!transfer.asOf().minusDays(1).equals(request.rangeEnd())
            || !transfer.asOf().isBefore(request.rangeStart().plusYears(1))) {
            throw invalid("年初推导须使用同一财政年度年初至实际转入前一日的完整累计");
        }
        row.equal(row.cell("metricCode"), request.metricCode(), "累计指标");
        if (!Set.of("ALL_POSTINGS", "全部发生额").contains(row.cell("population"))) {
            throw invalid("累计对账原件须明确包括该科目或完整组合在该区间的全部发生额");
        }
        BigDecimal debit = amount(row, "debitAmount");
        BigDecimal credit = amount(row, "creditAmount");
        boolean debitFact = "DEBIT".equals(request.direction());
        requireCurrentTotal(debitFact ? debit : credit, functional);
        var checked = JSON.objectNode().put("businessYear", request.businessYear())
            .put("rangeStart", request.rangeStart().toString()).put("rangeEnd", request.rangeEnd().toString())
            .put("metricCode", request.metricCode()).put("population", "ALL_POSTINGS")
            .put("debitAmount", decimal(debit)).put("creditAmount", decimal(credit))
            .put("functionalCurrency", request.functionalCurrency()).put("originalCurrency", request.originalCurrency());
        if (original != null) {
            BigDecimal originalDebit = amount(row, "originalDebitAmount");
            BigDecimal originalCredit = amount(row, "originalCreditAmount");
            requireCurrentTotal(debitFact ? originalDebit : originalCredit, original);
            checked.put("originalDebitAmount", decimal(originalDebit)).put("originalCreditAmount", decimal(originalCredit));
        }
        return checked;
    }

    private static void requireCurrentTotal(BigDecimal total, BigDecimal expected) {
        if (total.compareTo(expected) != 0) throw invalid("年度对账原件中本方向总额与该条本年累计不一致");
    }

    private static Map<String, String> combinationCodes(String original) {
        Map<String, String> result = new TreeMap<>();
        for (String part : original.split(",", -1)) {
            String[] pair = part.split("=", -1);
            if (pair.length != 2 || pair[0].isBlank() || pair[1].isBlank()
                || result.putIfAbsent(pair[0], pair[1]) != null) throw invalid("对账原件的完整辅助组合无法唯一解释");
        }
        return result;
    }

    private static BigDecimal amount(OriginalRow row, String field) {
        String raw = row.cell(field);
        if (raw.length() > 64 || !raw.matches("[+-]?[0-9]+(?:\\.[0-9]+)?")) throw invalid("对账原件缺少精确金额 " + field);
        BigDecimal value = new BigDecimal(raw).stripTrailingZeros();
        if (value.scale() > 6 || value.precision() - value.scale() > 12) throw invalid("对账原件金额超出迁移精度 " + field);
        return value;
    }

    private static String decimal(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }
}
