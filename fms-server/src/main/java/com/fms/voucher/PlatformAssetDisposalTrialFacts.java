package com.fms.voucher;

import com.fasterxml.jackson.databind.JsonNode;
import com.fms.common.exception.BusinessException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;

/** B 处置试算的冻结来源，只解读登记事实。分录角色与凭证结果由07的当版规则解释。 */
record PlatformAssetDisposalTrialFacts(String disposalId, String assetId, String sourceVersion,
    LocalDate date, String method, String currency, String evidenceRef,
    Asset asset, List<ConfirmedLine> lines, List<Fund> sameTime, List<Fund> later, BigDecimal gainOrLoss,
    Map<String, BigDecimal> remaining, boolean cashSourceUnknown) {

    record Asset(String key, BigDecimal originalValue, BigDecimal accumulated, BigDecimal netValue) { }

    record ConfirmedLine(String key, boolean income, BigDecimal amount, String counterpartyId, String openSubject,
        JsonNode openCombination, BigDecimal sameTime, BigDecimal unsettled) {
        String cashDirection() { return income ? "RECEIPT" : "PAYMENT"; }
    }

    record Fund(String id, String version, LocalDate date, String lineKey, String bankSubject,
        BigDecimal amount, String authority, String postedReference, String postedEntryId, String postedEntryVersion,
        String postedClearingEntryId) {
        boolean linked() { return "LINK_EXISTING".equals(authority); }
    }

    private record DraftLine(ConfirmedLine line, boolean unknown) { }

    static PlatformAssetDisposalTrialFacts read(JsonNode facts, String requiredMethod, String clearingSubject) {
        var header = facts.path("header");
        String method = text(header, "disposalMethod");
        String currency = text(header, "currencyCode");
        var date = date(header, "accountingDate");
        if (!(method.equals("出售") || method.equals("报废")) || !method.equals(requiredMethod)
            || !"CNY".equals(currency) || !date.equals(date(header, "confirmationDate"))
            || !"WHOLE_ASSET".equals(text(header, "confirmedScope"))) {
            throw invalid("处置方法、确切范围或确认时点不符");
        }
        String disposalId = id(header, "disposalId");
        String assetId = id(header, "assetId");
        String sourceVersion = id(header, "sourceVersion");
        text(header, "scopeEvidenceRef");
        text(header, "currentDepreciationProof");
        String evidence = text(header, "sourceEvidenceRef");
        var asset = asset(facts.path("assetLine"));
        var sourceLines = new LinkedHashMap<String, DraftLine>();
        for (var row : array(facts, "confirmedDisposalLines")) {
            var line = line(row);
            if (asset.key().equals(line.line().key()) || sourceLines.putIfAbsent(line.line().key(), line) != null) {
                throw invalid("收入、费用与原资产必须分别绑定唯一原行");
            }
        }
        var lines = sourceLines.values().stream().map(DraftLine::line).toList();
        var sameTime = new ArrayList<Fund>();
        var later = new ArrayList<Fund>();
        var fundIds = new HashSet<String>();
        var linkedEntries = new HashSet<String>();
        var sameTimeAmounts = new LinkedHashMap<String, BigDecimal>();
        var stillOpen = new LinkedHashMap<String, BigDecimal>();
        for (var value : sourceLines.values()) {
            if (!value.unknown()) stillOpen.put(value.line().key(), value.line().unsettled());
        }
        for (var row : array(facts, "sameTimeFundEvidence")) {
            var line = requireLine(row, sourceLines);
            var fund = fund(row, line, date, currency, clearingSubject, false, fundIds, linkedEntries);
            sameTime.add(fund);
            sameTimeAmounts.merge(fund.lineKey(), fund.amount(), BigDecimal::add);
        }
        for (var value : sourceLines.values()) {
            var line = value.line();
            if (!value.unknown() && line.sameTime().compareTo(sameTimeAmounts.getOrDefault(line.key(), BigDecimal.ZERO)) != 0) {
                throw invalid("同次实际收付与逐原行的确定拆分不符");
            }
        }
        var settledAgainst = new LinkedHashMap<String, List<String>>();
        for (var row : array(facts, "laterFundEvidence")) {
            var line = requireLine(row, sourceLines);
            var fund = fund(row, line, date, currency, clearingSubject, true, fundIds, linkedEntries);
            BigDecimal balance = stillOpen.get(line.key()).subtract(fund.amount());
            if (balance.signum() < 0) throw invalid("期后结算超出同一原往来明确未结额");
            // 原往来只能由实际分录及版本承接，不能按对方显示名或同金额选择。
            var key = List.of(fund.postedReference(), fund.postedEntryId(), fund.postedEntryVersion());
            var previous = settledAgainst.putIfAbsent(line.key(), key);
            if (previous != null && !previous.equals(key) || linkedEntries.contains(fund.postedEntryId())
                || settledAgainst.entrySet().stream().anyMatch(entry -> !entry.getKey().equals(line.key())
                    && entry.getValue().get(1).equals(fund.postedEntryId()))) {
                throw invalid("期后结算的原往来身份发生复用或漂移");
            }
            stillOpen.put(line.key(), balance);
            later.add(fund);
        }
        boolean unknown = sourceLines.values().stream().anyMatch(DraftLine::unknown);
        // 损益来自已确认收入费用和原净值。期后资金只减少原往来。
        BigDecimal gain = lines.stream().map(line -> line.income() ? line.amount() : line.amount().negate())
            .reduce(asset.netValue().negate(), BigDecimal::add);
        return new PlatformAssetDisposalTrialFacts(disposalId, assetId, sourceVersion, date, method, currency,
            evidence, asset, lines, List.copyOf(sameTime),
            List.copyOf(later), gain, java.util.Collections.unmodifiableMap(stillOpen), unknown);
    }

    private static Asset asset(JsonNode row) {
        BigDecimal original = amount(row, "originalValue", 6);
        BigDecimal accumulated = amount(row, "accumulatedDepreciation", 6);
        BigDecimal net = amount(row, "netValue", 6);
        if (original.subtract(accumulated).compareTo(net) != 0) throw invalid("处置净值与已确认原值及累计折旧不符");
        return new Asset(text(row, "sourceLineKey"), original, accumulated, net);
    }

    private static DraftLine line(JsonNode row) {
        boolean income = switch (text(row, "kind")) {
            case "DISPOSAL_INCOME" -> true;
            case "DISPOSAL_EXPENSE" -> false;
            default -> throw invalid("未知的处置收支成分");
        };
        text(row, "confirmationEvidenceRef");
        text(row, "auxiliaryRequirementsEvidenceRef");
        var combination = row.path("openItemAuxiliaryCombination");
        if (!combination.isObject()) throw invalid("处置往来缺少本原行的完整辅助组合");
        var amount = amount(row, "confirmedAmount", 6);
        if (amount.signum() <= 0) throw invalid("确认收支原行必须有实际金额");
        var split = row.path("settlementSplit");
        String status = text(split, "cashEvidenceStatus");
        boolean unknown = "UNKNOWN".equals(status);
        BigDecimal same = null;
        BigDecimal open = null;
        if (unknown) {
            if (!"UNKNOWN".equals(split.path("authorityResolution").textValue())
                || split.has("unsettledAmount") || split.has("sameTimeActualAmount")) throw invalid("未知资金包含推定金额");
        } else {
            same = amount(split, "sameTimeActualAmount", 2).setScale(6);
            open = amount(split, "unsettledAmount", 6);
            if (!(same.signum() > 0 ? "CONFIRMED" : "PROVEN_NOT_SETTLED").equals(status)
                || same.add(open).compareTo(amount) != 0) throw invalid("已证同次收付和未结额未完整覆盖原确认金额");
        }
        return new DraftLine(new ConfirmedLine(text(row, "sourceLineKey"), income, amount, id(row, "counterpartyId"),
            text(row, "openItemSubjectCode"), combination.deepCopy(), same, open), unknown);
    }

    private static ConfirmedLine requireLine(JsonNode fund, Map<String, DraftLine> sourceLines) {
        var original = sourceLines.get(text(fund, "sourceLineKey"));
        if (original == null || original.unknown() || !original.line().counterpartyId().equals(id(fund, "counterpartyId"))
            || !original.line().cashDirection().equals(text(fund, "direction"))) {
            throw invalid("资金事实未指向确切的本次原成分、对象或方向");
        }
        return original.line();
    }

    private static Fund fund(JsonNode evidence, ConfirmedLine line, LocalDate disposalDate, String currency,
        String clearingSubject, boolean later, Set<String> fundIds, Set<String> linkedEntries) {
        var date = date(evidence, "date");
        String fundId = id(evidence, "fundFactId");
        String version = id(evidence, "fundFactVersion");
        String bank = text(evidence, "bankSubjectCode");
        String authority = text(evidence, "authorityResolution");
        var amount = amount(evidence, "amount", 2).setScale(6);
        if (!fundIds.add(fundId) || amount.signum() <= 0 || !currency.equals(text(evidence, "currencyCode"))
            || !(later ? date.isAfter(disposalDate) : date.equals(disposalDate))) throw invalid("资金重复或日期、金额、币种不合格");
        id(evidence, "bankAccountId");
        text(evidence, "confirmationEvidenceRef");
        if (later && "NEW_SETTLEMENT_FUND_EFFECT".equals(authority)) {
            return new Fund(fundId, version, date, line.key(), bank, amount, authority,
                text(evidence, "originalPostedEntryRef"), id(evidence, "originalPostedEntryId"),
                id(evidence, "originalPostedEntryVersion"), null);
        }
        if (!later && "NEW_STANDARD_FUND_EFFECT".equals(authority)) {
            if (evidence.has("originalPostedEntryRef") || evidence.has("originalPostedEntryId")
                || evidence.has("originalPostedEntryVersion") || evidence.has("originalPostedEffect")) {
                throw invalid("已有记账影响不能声明为新资金效果");
            }
            return new Fund(fundId, version, date, line.key(), bank, amount, authority, null, null, null, null);
        }
        if (later || !"LINK_EXISTING".equals(authority)) throw invalid("唯一会计来源与资金场景不符");
        String postedId = id(evidence, "originalPostedEntryId");
        String postedVersion = id(evidence, "originalPostedEntryVersion");
        String clearing = verifyLinkedEffect(evidence.path("originalPostedEffect"), line, date, currency, amount, bank,
            clearingSubject, postedId, postedVersion, linkedEntries);
        return new Fund(fundId, version, date, line.key(), bank, amount, authority, text(evidence, "originalPostedEntryRef"),
            postedId, postedVersion, clearing);
    }

    private static String verifyLinkedEffect(JsonNode original, ConfirmedLine line, LocalDate date, String currency,
        BigDecimal amount, String bank, String clearingSubject, String postedId, String postedVersion, Set<String> linkedEntries) {
        var entries = array(original, "lines");
        if (entries.size() != 2 || !"POSTED".equals(text(original, "status"))
            || !postedVersion.equals(id(original, "entryVersion")) || !currency.equals(text(original, "currencyCode"))
            || !date.equals(date(original, "date"))) throw invalid("已有凭证必须是同日同币种的已记账原版");
        boolean bankFound = false;
        String clearingId = null;
        for (var entry : entries) {
            String id = id(entry, "originalPostedEntryId");
            String role = text(entry, "role");
            boolean account = "BANK".equals(role);
            String direction = account == line.income() ? "DEBIT" : "CREDIT";
            if (!linkedEntries.add(id) || !line.key().equals(text(entry, "sourceLineKey"))
                || !direction.equals(text(entry, "direction")) || amount.compareTo(amount(entry, "amount", 6)) != 0
                || !(account ? bank : clearingSubject).equals(text(entry, "subjectCode"))) {
                throw invalid("已有记账原分录的银行或清理影响不能证明等同本次资金");
            }
            if (account && postedId.equals(id) && !bankFound) bankFound = true;
            else if ("CLEARING".equals(role) && clearingId == null) clearingId = id;
            else throw invalid("已有记账缺少分别绑定的银行和清理原分录");
        }
        if (!bankFound || clearingId == null) throw invalid("无法完整关联原记账影响");
        return clearingId;
    }

    static JsonNode array(JsonNode source, String key) {
        var value = source.path(key);
        if (!value.isArray()) throw invalid("缺少原事实清单 " + key);
        return value;
    }

    static String id(JsonNode node, String key) {
        var value = text(node, key);
        if (!value.matches("[1-9][0-9]{0,18}")) throw invalid("原事实稳定身份无效 " + key);
        try {
            Long.parseLong(value);
            return value;
        } catch (NumberFormatException overflow) {
            throw invalid("原事实稳定身份超出范围 " + key);
        }
    }

    static String text(JsonNode source, String key) {
        var value = source.path(key).textValue();
        if (value == null || value.isBlank()) throw invalid("缺少确切原事实 " + key);
        return value;
    }

    private static LocalDate date(JsonNode source, String key) {
        try {
            return LocalDate.parse(text(source, key));
        } catch (DateTimeParseException malformed) {
            throw invalid("处置原事实日期无效 " + key);
        }
    }

    private static BigDecimal amount(JsonNode source, String key, int scale) {
        String value = text(source, key);
        if (!value.matches("[0-9]{1,12}\\.[0-9]{" + scale + "}")) throw invalid("原确认金额格式无效 " + key);
        return new BigDecimal(value);
    }

    static BusinessException invalid(String message) {
        return new BusinessException(4002, "平台资产处置试算失败：" + message, HttpStatus.BAD_REQUEST);
    }
}
