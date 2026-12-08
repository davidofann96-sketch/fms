package com.fms.voucher;

import static com.fms.voucher.AccountingRuleTrial.Side.CREDIT;
import static com.fms.voucher.AccountingRuleTrial.Side.DEBIT;
import static com.fms.voucher.PlatformAssetDisposalTrialFacts.invalid;
import static com.fms.voucher.PlatformAssetDisposalTrialFacts.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.subject.AccountingSubjectService.PlatformTrialSubjectSource;
import com.fms.voucher.AccountingRuleTrial.AuxiliaryValue;
import com.fms.voucher.AccountingRuleTrial.Calculation;
import com.fms.voucher.AccountingRuleTrial.Side;
import com.fms.voucher.PlatformAssetDisposalTrialEvaluator.DisplaySource;
import com.fms.voucher.PlatformAssetDisposalTrialFacts.ConfirmedLine;
import com.fms.voucher.PlatformAssetDisposalTrialFacts.Fund;
import com.fms.voucher.PlatformAssetDisposalTrialSamples.Sample;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class PlatformAssetDisposalTrialEvidence {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final PlatformAssetDisposalTrialFacts facts;
    private final JsonNode roles;
    private final String assetGroup;
    private final Map<String, ConfirmedLine> confirmed = new LinkedHashMap<>();
    private final Map<String, ObjectNode> fundGroups = new HashMap<>();
    private final List<Effect> effects = new ArrayList<>();

    record Effect(String role, Side side, String subject, BigDecimal amount, String source, String unit,
                  String group, String evidenceRef, ConfirmedLine confirmation, JsonNode combination) {
        Map<String, Object> fields(PlatformAssetDisposalTrialFacts facts) {
            var values = new LinkedHashMap<String, Object>();
            values.put("effectRole", role);
            values.put("effectDirection", side.name());
            values.put("effectAmount", amount);
            if (confirmation == null) {
                values.put("kind", "ASSET_VALUE");
                values.put("originalValue", facts.asset().originalValue());
                values.put("accumulatedDepreciation", facts.asset().accumulated());
                values.put("netValue", facts.asset().netValue());
            } else {
                values.put("kind", confirmation.income() ? "DISPOSAL_INCOME" : "DISPOSAL_EXPENSE");
                values.put("confirmedAmount", confirmation.amount());
            }
            return values;
        }
    }

    PlatformAssetDisposalTrialEvidence(PlatformAssetDisposalTrialFacts facts, JsonNode registration, String gainSubject) {
        this.facts = facts;
        this.roles = registration.path("isolatedSubjectsByRole");
        this.assetGroup = facts.disposalId();
        facts.lines().forEach(line -> confirmed.put(line.key(), line));
        var asset = facts.asset();
        add("CLEARING", DEBIT, asset.netValue(), asset.key(), "NET_VALUE", null, null);
        add("ACCUMULATED_DEPRECIATION", DEBIT, asset.accumulated(), asset.key(), "WRITE_OFF", null, null);
        add("ORIGINAL_VALUE", CREDIT, asset.originalValue(), asset.key(), "WRITE_OFF", null, null);
        for (var line : facts.lines()) {
            if (!text(roles, openRole(line)).equals(line.openSubject())) {
                throw invalid("处置原往来科目超出同准则登记范围");
            }
            if (line.income()) add("RECEIVABLE", DEBIT, line.unsettled(), line.key(), "OPEN_ITEM", line, null);
            add("CLEARING", line.income() ? CREDIT : DEBIT, line.unsettled(), line.key(), "OPEN_ITEM", line, null);
            if (!line.income()) add("PAYABLE", CREDIT, line.unsettled(), line.key(), "OPEN_ITEM", line, null);
        }
        BigDecimal gain = facts.gainOrLoss();
        if (gain.signum() > 0) {
            add("CLEARING", DEBIT, gain, asset.key(), "GAIN_LOSS", null, null);
            add("DISPOSAL_GAIN_LOSS", CREDIT, gain, asset.key(), "GAIN_LOSS", null, gainSubject);
        } else if (gain.signum() < 0) {
            add("DISPOSAL_GAIN_LOSS", DEBIT, gain.abs(), asset.key(), "GAIN_LOSS", null, gainSubject);
            add("CLEARING", CREDIT, gain.abs(), asset.key(), "GAIN_LOSS", null, null);
        }
        for (var fund : facts.sameTime()) {
            var line = confirmed.get(fund.lineKey());
            if (!fund.linked()) {
                var group = fundGroup(fund);
                var bank = new Effect("BANK", line.income() ? DEBIT : CREDIT, fund.bankSubject(), fund.amount(), line.key(),
                    group + "/BANK", group, fund.id() + "/" + fund.version(), line, JSON.createObjectNode());
                var clearing = new Effect("CLEARING", line.income() ? CREDIT : DEBIT, text(roles, "CLEARING"), fund.amount(),
                    line.key(), group + "/CLEARING", group, fund.id() + "/" + fund.version(), line, JSON.createObjectNode());
                if (line.income()) {
                    effects.add(bank);
                    effects.add(clearing);
                } else {
                    effects.add(clearing);
                    effects.add(bank);
                }
            }
        }
    }

    List<Effect> effects() { return effects; }

    private void add(String role, Side side, BigDecimal amount, String source, String part,
                     ConfirmedLine line, String selectedSubject) {
        if (amount.signum() == 0) return;
        String subject = selectedSubject == null ? text(roles, role) : selectedSubject;
        JsonNode combination = ("RECEIVABLE".equals(role) || "PAYABLE".equals(role))
            ? line.openCombination() : JSON.createObjectNode();
        effects.add(new Effect(role, side, subject, amount, source, source + "/" + part + "/" + role, assetGroup,
            facts.evidenceRef(), line, combination));
    }

    ObjectNode verify(Sample sample, Calculation result, DisplaySource display, PlatformTrialSubjectSource subjects) {
        if (result.allTargetsZero() || result.groups().isEmpty()) throw invalid("处置试算缺少非零凭证组");
        var proof = result("BALANCED", display);
        var groups = proof.withArray("groups");
        var byUnit = new HashMap<String, Effect>();
        effects.forEach(effect -> byUnit.put(effect.unit(), effect));
        var origin = proof.putArray("assetOriginEffects");
        BigDecimal confirmedDebit = BigDecimal.ZERO;
        BigDecimal confirmedCredit = BigDecimal.ZERO;
        for (var group : result.groups()) {
            var actual = groups.addObject().put("groupKey", group.key()).put("difference", six(group.difference()));
            var lines = actual.putArray("entries");
            for (var line : group.lines()) {
                var target = line.target();
                var wanted = byUnit.remove(target.sourceUnitKey());
                if (wanted == null || !group.key().equals(wanted.group()) || line.side() != wanted.side()
                    || line.functionalAmount().compareTo(wanted.amount()) != 0) {
                    throw invalid("处置解释器的实际金额、方向或凭证组与原事实不符");
                }
                ObjectNode value = entry(wanted.role(), line.side(), target.subjectKey(), line.functionalAmount(),
                    wanted.source(), target.auxiliaryValues());
                lines.add(value.deepCopy().put("sourceUnitKey", wanted.unit()).put("sourceEvidenceRef",
                    wanted.evidenceRef()).put("ruleEntryKey", target.entryKey()));
                if (assetGroup.equals(group.key())) origin.add(value);
            }
            confirmedDebit = confirmedDebit.add(group.debit());
            confirmedCredit = confirmedCredit.add(group.credit());
            if (!assetGroup.equals(group.key())) fundGroups.put(group.key(), groupAmounts(group.debit(), group.credit(), lines));
        }
        if (!byUnit.isEmpty() || origin.isEmpty()) throw invalid("处置解释器遗漏实际原成分");
        var newFunds = proof.putArray("sameTimeNewFundGroups");
        var existing = proof.putArray("linkOnlyFundGroups");
        for (var fund : facts.sameTime()) {
            requireBank(subjects, fund);
            var value = fundIdentity(fund, fund.lineKey());
            if (fund.linked()) {
                existing.add(value.put("originalPostedEntryRef", fund.postedReference())
                    .put("originalPostedEntryId", fund.postedEntryId()).put("originalPostedEntryVersion", fund.postedEntryVersion())
                    .put("originalPostedEntryStatus", "POSTED").put("createsNewVoucherGroup", false)
                    .put("matchedClearingEntryId", fund.postedClearingEntryId()).put("duplicateBankOrClearingEffect", "REJECTED"));
                // 当日总额包含已记账的关联影响，试算凭证组不重复生成它。
                confirmedDebit = confirmedDebit.add(fund.amount());
                confirmedCredit = confirmedCredit.add(fund.amount());
            } else {
                var group = fundGroups.remove(fundGroup(fund));
                if (group == null) throw invalid("处置试算遗漏12已证同次收付");
                newFunds.add(value.set("expectedOnce", group));
            }
        }
        if (!fundGroups.isEmpty()) throw invalid("处置试算产生额外资金凭证组");
        var later = proof.putArray("laterSettlementGroups");
        var remaining = proof.putArray("remainingOpenItems");
        var balances = new LinkedHashMap<String, BigDecimal>();
        confirmed.forEach((key, line) -> balances.put(key, line.unsettled()));
        for (var fund : facts.later()) {
            requireBank(subjects, fund);
            var line = confirmed.get(fund.lineKey());
            PlatformAssetDisposalTrialEvaluator.requireSubject(subjects, openRole(line), line.openSubject());
            BigDecimal left = balances.compute(line.key(), (key, amount) -> amount.subtract(fund.amount()));
            var rows = JSON.createArrayNode();
            var bank = entry("BANK", line.income() ? DEBIT : CREDIT, fund.bankSubject(), fund.amount(), line.key(), List.of());
            var open = entry(openRole(line), line.income() ? CREDIT : DEBIT, line.openSubject(), fund.amount(),
                line.key(), values(line.openCombination()));
            if (line.income()) rows.add(bank).add(open);
            else rows.add(open).add(bank);
            ObjectNode value = fundIdentity(fund, fund.postedReference()).put("originalPostedEntryRef", fund.postedReference())
                .put("originalPostedEntryVersion", fund.postedEntryVersion()).put("originalOpenAmount", six(line.unsettled()))
                .put("remainingOpenAmount", six(left)).put("originalPostedEntryId", fund.postedEntryId())
                .put("originalPostedEntryStatus", "POSTED");
            later.add(value.set("expectedOnce", groupAmounts(fund.amount(), fund.amount(), rows)));
        }
        if (!balances.equals(facts.remaining())) throw invalid("期后结算累计未结金额不一致");
        for (var balance : balances.entrySet()) {
            if (balance.getValue().signum() > 0) remaining.addObject().put("sourceLineKey", balance.getKey())
                .put("subjectCode", confirmed.get(balance.getKey()).openSubject()).put("amount", six(balance.getValue()));
        }
        proof.put("originalDisposalNetGainOrLoss", six(facts.gainOrLoss()))
            .put("sameTimeNewFundGroupCount", newFunds.size()).put("linkOnlyFundGroupCount", existing.size())
            .put("laterSettlementGroupCount", later.size());
        proof.set("combinedConfirmedDayTotals", groupAmounts(confirmedDebit, confirmedCredit, null));
        proof.putArray("laterSettlementUnchanged").add("originalDisposalNetGainOrLoss")
            .add("netValue").add("assetWriteOff");
        proof.put("disposalId", facts.disposalId()).put("disposalFactVersion", facts.sourceVersion())
            .put("disposalMethod", facts.method()).put("sourceEvidenceRef", facts.evidenceRef()).put("assetId", facts.assetId());
        var fundSources = proof.putArray("fundSources");
        for (var fund : facts.sameTime()) appendFundSource(fundSources, fund);
        for (var fund : facts.later()) appendFundSource(fundSources, fund);
        for (String field : List.of("assetOriginEffects", "sameTimeNewFundGroups", "linkOnlyFundGroups",
            "laterSettlementGroups", "remainingOpenItems", "originalDisposalNetGainOrLoss", "combinedConfirmedDayTotals",
            "laterSettlementUnchanged", "sameTimeNewFundGroupCount", "linkOnlyFundGroupCount", "laterSettlementGroupCount")) {
            if (!proof.path(field).equals(sample.expected().path(field))) {
                throw invalid("处置样例的计算输出与登记预期不一致：" + sample.code() + "/" + field);
            }
        }
        if (!"BALANCED_AMOUNT_AND_SOURCE_CANDIDATE".equals(sample.expected().path("disposition").textValue())) {
            throw invalid("按拒绝登记的处置样例产生了凭证组");
        }
        return proof;
    }

    static ObjectNode reject(Sample sample, String reason, DisplaySource display) {
        var expected = sample.expected();
        boolean expectedRejection = "BLOCKED_UNVERIFIED_FUNDS".equals(reason)
            ? reason.equals(expected.path("disposition").textValue()) && zero(expected.path("assetVoucherGroupCount"))
                && zero(expected.path("newFundVoucherGroupCount"))
            : "REJECTED".equals(expected.path("disposition").textValue())
                && reason.equals(expected.path("reasonSemantic").textValue())
                && zero(expected.path("matchedVoucherGroupCount"))
                && expected.path("eligibleForPublication").isBoolean() && !expected.path("eligibleForPublication").booleanValue();
        if (!expectedRejection) throw invalid("处置样例产生了未登记的拒绝：" + reason);
        return result("REJECTED", display).put("reason", reason).put("eligibleForPublication", false);
    }

    private static void appendFundSource(ArrayNode sources, Fund fund) {
        sources.addObject().put("fundFactId", fund.id()).put("fundFactVersion", fund.version())
            .put("accountingDate", fund.date().toString()).put("authority", fund.authority())
            .put("disposalSourceLineKey", fund.lineKey());
    }

    private void requireBank(PlatformTrialSubjectSource subjects, Fund fund) {
        if (!text(roles, "BANK").equals(fund.bankSubject())) throw invalid("12 已确认账户科目超出当前登记范围");
        PlatformAssetDisposalTrialEvaluator.requireSubject(subjects, "BANK", fund.bankSubject());
    }

    private static ObjectNode result(String outcome, DisplaySource display) {
        var proof = JSON.createObjectNode().put("outcome", outcome);
        proof.putArray("groups");
        proof.putObject("displaySource").put("templateCode", display.templateCode()).put("presetId", display.presetId())
            .put("versionNo", display.versionNo()).put("configurationSha256", display.configurationSha256());
        return proof;
    }

    private static String openRole(ConfirmedLine line) { return line.income() ? "RECEIVABLE" : "PAYABLE"; }

    private String fundGroup(Fund fund) { return facts.disposalId() + "/" + fund.id() + "/" + fund.version(); }

    private static ObjectNode fundIdentity(Fund fund, String offset) {
        return JSON.createObjectNode().put("fundFactId", fund.id()).put("offsetKey", offset)
            .put("disposalSourceLineKey", fund.lineKey());
    }

    private static ObjectNode groupAmounts(BigDecimal debit, BigDecimal credit, ArrayNode rows) {
        var value = JSON.createObjectNode().put("totalDebit", six(debit)).put("totalCredit", six(credit));
        if (rows != null) {
            var lines = value.putArray("lines");
            for (var row : rows) {
                var line = (ObjectNode) row.deepCopy();
                line.remove(List.of("ruleEntryKey", "sourceUnitKey", "sourceEvidenceRef"));
                lines.add(line);
            }
        }
        return value;
    }

    private static List<AuxiliaryValue> values(JsonNode original) {
        var values = new ArrayList<AuxiliaryValue>();
        original.fieldNames().forEachRemaining(key -> values.add(new AuxiliaryValue(key, text(original, key))));
        return values;
    }

    private static ObjectNode entry(String role, Side side, String subject, BigDecimal amount, String source,
                                    List<AuxiliaryValue> values) {
        var line = JSON.createObjectNode().put("role", role).put("direction", side.name()).put("amount", six(amount))
            .put("sourceLineKey", source).put("subjectCode", subject);
        if (!values.isEmpty()) {
            var combination = line.putObject("auxiliaryCombination");
            values.forEach(value -> combination.put(value.dimCode(), value.valueKey()));
        }
        return line;
    }

    private static String six(BigDecimal amount) { return amount.setScale(6, RoundingMode.UNNECESSARY).toPlainString(); }

    private static boolean zero(JsonNode value) { return value.isInt() && value.intValue() == 0; }
}
