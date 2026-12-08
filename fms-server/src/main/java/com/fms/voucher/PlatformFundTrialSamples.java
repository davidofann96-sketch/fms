package com.fms.voucher;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.AccountingStandard;
import com.fms.voucher.PlatformFundTrialFacts.Action;
import com.fms.voucher.PlatformFundTrialFacts.Authority;
import com.fms.voucher.PlatformFundTrialFacts.Confirmation;
import com.fms.voucher.PlatformFundTrialFacts.Counterpart;
import com.fms.voucher.PlatformFundTrialFacts.Direction;
import com.fms.voucher.PlatformFundTrialFacts.Leg;
import com.fms.voucher.PlatformFundTrialFacts.Link;
import com.fms.voucher.PlatformFundTrialFacts.Money;
import com.fms.voucher.PlatformFundTrialFacts.Resolution;
import com.fms.voucher.PlatformFundTrialFacts.Selection;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** 把 12 的隔离样例和独立预期按原样例键关联，由已登记事件版绑定试算。 */
@Component
final class PlatformFundTrialSamples {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final String SAMPLE_SET = "FUND-INITIAL-PLATFORM-TRIAL-2026";
    private static final String RESOURCE_PREFIX = "accounting/fund-platform-trial-";

    record Binding(String eventTypeId, String typeVersionId, String eventVersionNo, String auxiliaryVersionNo) { }
    record Sample(String code, int versionNo, String sha256, Binding binding, Confirmation facts, JsonNode expected) { }

    List<Sample> require(AccountingStandard standard, Action action, Binding binding) {
        if (standard == null || action == null || binding == null || !positiveId(binding.eventTypeId())
            || !positiveId(binding.typeVersionId()) || !positiveId(binding.eventVersionNo())
            || !positiveId(binding.auxiliaryVersionNo())) throw unavailable();
        JsonNode catalog = catalog("source-facts-v1.json");
        var profiles = index(rows(catalog, "profiles"), "profileCode");
        var facts = index(rows(catalog, "cases"), "caseCode");
        var expected = index(rows(catalog("independent-expectations-v1.json"), "cases"), "caseCode");
        if (profiles.size() != 2 || facts.size() != 44 || !facts.keySet().equals(expected.keySet())) throw unavailable();
        var selected = new ArrayList<Sample>();
        for (var item : facts.entrySet()) {
            var row = item.getValue();
            var output = expected.get(item.getKey());
            var profile = profiles.get(text(row, "profileCode"));
            if (profile == null || !text(row, "profileCode").equals(text(output, "profileCode"))) throw unavailable();
            if (standard(profile) != standard || !action.name().equals(text(row, "scene"))) continue;
            var evidence = JSON.createObjectNode();
            evidence.put("sampleSetCode", SAMPLE_SET).put("sampleSetVersion", 1);
            evidence.set("eventBinding", JSON.valueToTree(binding));
            evidence.set("profile", profile);
            evidence.set("facts", row);
            evidence.set("expected", output);
            var confirmation = confirmation(row, profile, standard, action, binding.auxiliaryVersionNo());
            selected.add(new Sample(item.getKey(), 1, AccountingRulePresetSources.trialDefinitionDigest(evidence),
                binding, confirmation, output));
        }
        var required = new LinkedHashSet<>(Set.of("GENERATE", "LINKED", "UPSTREAM", "UNKNOWN", "EXCEPTION"));
        switch (action) {
            case RECEIPT -> required.addAll(Set.of("AMOUNT_PRECISION", "LEG_DIRECTION"));
            case PAYMENT -> required.add("COUNTERPART_UNPROVEN");
            case TRANSFER -> required.addAll(Set.of("SAME_ACCOUNT", "SAME_DIRECTION", "MISMATCH_AMOUNT", "MISMATCH_CURRENCY"));
        }
        String prefix = (standard == AccountingStandard.enterprise ? "GENERAL-" : "SMALL-") + action.name() + "-";
        for (var sample : selected) {
            if (!sample.code().startsWith(prefix) || !required.remove(sample.code().substring(prefix.length()))) {
                throw unavailable();
            }
        }
        if (!required.isEmpty()) throw unavailable();
        return List.copyOf(selected);
    }

    boolean matchesStoredProof(AccountingEventTypeCatalog events, JsonNode definition, JsonNode proof) {
        var action = events.fundTrialAction(definition.path("eventTypeId").textValue());
        if (action == null) return true;
        var event = events.requireFundTrialVersion(action);
        var eventVersion = event.versions().getFirst();
        var compatibility = definition.path("compatibility");
        var standard = switch (compatibility.path("accountingStandard").asText("")) {
            case "enterprise" -> AccountingStandard.enterprise;
            case "small" -> AccountingStandard.small;
            default -> null;
        };
        var dependencies = proof.path("dependencies");
        String auxiliaryVersion = dependencies.path("auxiliaryVersionNo").textValue();
        if (standard == null || !positiveId(auxiliaryVersion)
            || !compatibility.path("auxiliaryVersionNo").equals(dependencies.path("auxiliaryVersionNo"))
            || !eventVersion.typeVersionId().equals(definition.path("typeVersionId").textValue())) return false;

        var subjects = dependencies.path("subjects");
        var subject = subjects.path(0);
        var template = dependencies.path("template");
        if (subjects.size() != 1 || !standard.name().equals(subject.path("accountingStandard").textValue())
            || !subject.path("sourceRevision").asText("").matches("[0-9a-f]{64}")
            || !AccountingRulePresetSources.fundTemplate(action).code().equals(template.path("templateCode").textValue())
            || !template.path("configurationSha256").asText("").matches("[0-9a-f]{64}")) return false;
        var auxiliaryTypes = new HashSet<String>();
        for (var type : dependencies.path("auxiliaryTypes")) {
            String dimCode = type.path("dimCode").textValue();
            if (!auxiliaryVersion.equals(type.path("versionNo").textValue())
                || dimCode == null || dimCode.isBlank() || !auxiliaryTypes.add(dimCode)) return false;
        }

        var binding = new Binding(event.eventTypeId(), eventVersion.typeVersionId(), eventVersion.versionNo(), auxiliaryVersion);
        var remaining = new HashMap<String, Sample>();
        require(standard, action, binding).forEach(sample -> remaining.put(sample.code(), sample));
        var results = proof.path("samples");
        if (results.size() != remaining.size()) return false;
        var usedTypes = new HashSet<String>();
        // 没有辅助取值的场景也须保留05版本，类型清单只记试算实际使用的来源和目标类型。
        for (var stored : results) {
            var sample = remaining.remove(stored.path("sampleCode").textValue());
            var result = stored.path("result");
            if (sample == null || !Integer.toString(sample.versionNo()).equals(stored.path("versionNo").textValue())
                || !sample.sha256().equals(stored.path("sampleSha256").textValue())
                || !AccountingRulePresetSources.trialDefinitionDigest(result).equals(stored.path("resultSha256").textValue())
                || !matchesResult(sample, result, subject, template, usedTypes)) return false;
        }
        return remaining.isEmpty() && auxiliaryTypes.equals(usedTypes);
    }

    private static boolean matchesResult(Sample sample, JsonNode result, JsonNode subject, JsonNode template, Set<String> usedTypes) {
        var facts = sample.facts();
        if (!facts.eventId().equals(result.path("fundEventRef").textValue())
            || !facts.version().equals(result.path("fundVersion").textValue())
            || !facts.confirmationEvidenceRef().equals(result.path("confirmationRef").textValue())) return false;
        var display = result.path("displaySource");
        for (String field : List.of("templateCode", "presetId", "versionNo", "configurationSha256")) {
            if (!template.path(field).equals(display.path(field))) return false;
        }
        var expected = sample.expected();
        var groups = result.path("groups");
        if (!groups.isArray() || groups.size() != expected.path("expectedVoucherCount").intValue()) return false;
        return switch (expected.path("outcome").asText("")) {
            case "TRIAL_VOUCHER" -> matchesVoucher(sample, result, groups.path(0), subject, usedTypes);
            case "LINK_ONLY" -> matchesLink(sample, result);
            case "BLOCKED" -> "REJECTED".equals(result.path("outcome").textValue())
                && expected.path("reason").equals(result.path("reason")) && !result.has("linkedSource");
            default -> false;
        };
    }

    private static boolean matchesVoucher(Sample sample, JsonNode result, JsonNode group, JsonNode subject, Set<String> usedTypes) {
        var expected = sample.expected();
        if (!"BALANCED".equals(result.path("outcome").textValue()) || result.has("linkedSource")
            || !expected.path("voucherWord").equals(result.path("voucherWord"))
            || !sample.facts().eventId().equals(group.path("groupKey").textValue())
            || !"0.000000".equals(group.path("difference").textValue())) return false;
        var trial = PlatformFundTrialFacts.read(sample.facts());
        var entries = group.path("entries");
        if (!entries.isArray() || trial.effects().size() != entries.size()) return false;
        var byKey = new HashMap<String, PlatformFundTrialFacts.Effect>();
        trial.effects().forEach(effect -> byKey.put(effect.sourceKey(), effect));
        var comparison = JSON.createArrayNode();
        for (var entry : entries) {
            var effect = byKey.remove(entry.path("sourceLineKey").textValue());
            if (effect == null) return false;
            var selection = effect.selection();
            var money = effect.money();
            // 分录的借贷、科目与两种金额必须来自同一冻结原行。
            if (!effect.evidenceRef().equals(entry.path("sourceEvidenceRef").textValue())
                || !effect.side().name().equals(entry.path("side").textValue())
                || !selection.subjectCode().equals(entry.path("subjectCode").textValue())
                || !money.currency().equals(entry.path("currencyCode").textValue())
                || !money.amount().setScale(6).toPlainString().equals(entry.path("originalAmount").textValue())
                || !money.functionalSix().toPlainString().equals(entry.path("amount").textValue())
                || selection.subjectYear() != subject.path("year").intValue()
                || !selection.subjectVersionCode().equals(subject.path("versionCode").textValue())) return false;
            usedTypes.addAll(selection.auxiliaryValues().keySet());
            entry.path("auxiliary").forEach(value -> usedTypes.add(value.path("dimCode").textValue()));
            var row = comparison.addObject();
            for (String field : List.of("subjectCode", "amount", "side", "auxiliary")) row.set(field, entry.path(field));
        }
        return byKey.isEmpty() && expected.path("lines").equals(comparison);
    }

    private static boolean matchesLink(Sample sample, JsonNode result) {
        var linked = result.path("linkedSource");
        var resolution = sample.facts().resolution();
        var source = resolution.link();
        return source != null && "LINK_ONLY".equals(result.path("outcome").textValue())
            && sample.expected().path("reason").equals(result.path("reason"))
            && resolution.authority().name().equals(linked.path("authority").textValue())
            && source.objectId().equals(linked.path("objectRef").textValue())
            && source.objectVersion().equals(linked.path("objectVersion").textValue())
            && resolution.evidenceRef().equals(linked.path("resolutionEvidenceRef").textValue())
            && JSON.valueToTree(source.matchedLegs()).equals(linked.path("accountLegs"));
    }

    private static Confirmation confirmation(JsonNode row, JsonNode profile, AccountingStandard standard,
                                             Action action, String auxiliaryVersion) {
        var date = LocalDate.parse(text(row, "fundDate"));
        var amount = row.path("amount");
        var original = decimal(amount, "original");
        var base = decimal(amount, "base");
        var rate = decimal(amount, "exchangeRate");
        var baseCurrency = text(amount, "baseCurrency");
        if (!"CONFIRMED".equals(text(row, "businessState")) || rate.signum() <= 0
            || original.multiply(rate).compareTo(base) != 0 || !baseCurrency.equals(text(profile, "baseCurrency"))
            || date.getYear() != profile.path("fiscalYear").intValue()
            || !("TRIAL-" + YearMonth.from(date)).equals(text(profile, "periodRef"))) throw unavailable();
        String eventId = text(row, "fundEventRef");
        String version = text(row, "fundVersion");
        String evidence = text(row, "confirmationRef");
        Money money = new Money(text(amount, "currency"), original, baseCurrency, base, evidence);
        var account = index(rows(profile, "accounts"), "accountRef");
        var legs = new ArrayList<Leg>();
        for (var leg : rows(row, "accountLegs")) {
            String accountRef = text(leg, "accountRef");
            var binding = account.get(accountRef);
            if (binding == null || !text(leg, "accountRevision").equals(text(binding, "revision"))) throw unavailable();
            Direction direction = Direction.valueOf(text(leg, "direction"));
            BigDecimal legAmount = decimal(leg, "amount");
            String currency = text(leg, "currency");
            var legMoney = new Money(currency, legAmount, baseCurrency, legAmount.multiply(rate), evidence);
            String subject = text(binding, "subjectCode");
            var selection = selection(subject, profile, row, direction == Direction.IN ? "debit" : "credit",
                auxiliaryVersion, accountRef);
            legs.add(new Leg(text(leg, "legRef"), accountRef, accountRef + "/" + text(binding, "revision"),
                text(binding, "currency"), binding.path("enabled").asBoolean(false), direction, legMoney, selection));
        }
        var other = row.path("counterpart");
        Counterpart counterpart = null;
        if (!other.isNull()) {
            var credit = action == Action.RECEIPT;
            String expectedDim = credit ? "CUSTOMER" : "SUPPLIER";
            String source = text(other, "sourceRef");
            var sources = index(rows(profile, "auxiliarySelections"), "sourceRef");
            var sourceFact = sources.get(source);
            boolean proven = other.path("confirmed").asBoolean(false) && (credit ? "CREDIT" : "DEBIT").equals(text(other, "side"))
                && expectedDim.equals(text(other, "source")) && sourceFact != null
                && expectedDim.equals(text(sourceFact, "dimCode")) && "ENABLED".equals(text(sourceFact, "valueState"));
            String subject = text(other, "subjectCode");
            var selection = selection(subject, profile, row, credit ? "credit" : "debit", auxiliaryVersion, source);
            String auxiliary = selection.auxiliaryValues().get(expectedDim);
            if (auxiliary != null && (sourceFact == null || !auxiliary.equals(text(sourceFact, "valueRef")))) proven = false;
            counterpart = new Counterpart(source, source, proven ? evidence : null, selection);
        }
        return new Confirmation(eventId, version, date, standard, action, evidence, money, List.copyOf(legs), counterpart,
            resolution(row.path("accountingSource"), eventId, version, legs));
    }

    private static Selection selection(String code, JsonNode profile, JsonNode row, String side,
                                       String auxiliaryVersion, String source) {
        var declared = profile.path("auxiliaryTrialProfile");
        var observed = row.path("auxiliaryFacts");
        var requirements = rows(declared.path("requirements"), code);
        var combinations = rows(observed, side);
        if (!declared.path("requiresExactPublicDependencyBinding").asBoolean(false)
            || !"VOUCHER".equals(text(declared, "bindingPurpose")) || !"VOUCHER".equals(text(observed, "business"))
            || !text(declared, "revision").equals(text(observed, "version"))
            || !text(declared, "profileRef").equals(text(observed, "profileRef")) || combinations.size() > 1) throw unavailable();
        var required = new LinkedHashSet<String>();
        for (var requirement : requirements) {
            if (!requirement.isTextual() || requirement.textValue().isBlank() || !required.add(requirement.textValue())) {
                throw unavailable();
            }
        }
        var selected = new LinkedHashMap<String, String>();
        var sources = index(rows(profile, "auxiliarySelections"), "sourceRef");
        for (var combination : combinations) {
            var amount = row.path("amount");
            if (combination.path("combinationOrdinal").asInt() != 1
                || decimal(combination, "originalAmount").compareTo(decimal(amount, "original")) != 0
                || decimal(combination, "baseAmount").compareTo(decimal(amount, "base")) != 0) throw unavailable();
            for (var item : rows(combination, "items")) {
                String dimension = text(item, "dimCode");
                String value = text(item, "valueRef");
                var origin = sources.get(text(item, "sourceRef"));
                if (origin == null || !dimension.equals(text(origin, "dimCode")) || !value.equals(text(origin, "valueRef"))
                    || !"ENABLED".equals(text(origin, "valueState")) || selected.putIfAbsent(dimension, value) != null) throw unavailable();
            }
        }
        return new Selection(profile.path("fiscalYear").intValue(), text(profile, "subjectVersionCode"), code, source,
            auxiliaryVersion, text(observed, "profileRef") + "/" + text(observed, "version"), required, selected);
    }

    private static Resolution resolution(JsonNode row, String eventId, String version, List<Leg> legs) {
        String kind = text(row, "kind");
        Authority authority = "FUND_EVENT".equals(kind) ? Authority.FUND_SOURCE : Authority.valueOf(kind);
        String proof = row.path("proof").textValue();
        boolean voucher = authority == Authority.LINKED_VOUCHER;
        boolean upstream = authority == Authority.LINKED_UPSTREAM;
        Link link = null;
        if (voucher || upstream) {
            var source = row.path(voucher ? "posted" : "upstream");
            var opposite = row.path(voucher ? "upstream" : "posted");
            if (opposite.isObject() || !eventId.equals(text(source, "fundEventRef")) || !version.equals(text(source, "fundVersion"))
                || !text(row, "resolutionRef").equals(text(source, "claimedUnderRef"))
                || !(voucher ? "POSTED" : "EFFECTIVE").equals(text(source, "status"))) throw unavailable();
            var legIndex = index(rows(source, "accountLegs"), "accountLegRef");
            var matched = new LinkedHashMap<String, String>();
            if (legIndex.size() != legs.size()) throw unavailable();
            for (var leg : legs) {
                var entry = legIndex.get(leg.key());
                if (entry == null || !leg.direction().name().equals(text(entry, "direction"))
                    || !leg.money().currency().equals(text(entry, "currency"))
                    || leg.money().amount().compareTo(decimal(entry, "amount")) != 0) throw unavailable();
                matched.put(leg.key(), text(entry, voucher ? "voucherEntryRef" : "sourceLineRef"));
            }
            link = new Link(text(source, voucher ? "voucherRef" : "authorityRef"),
                text(source, voucher ? "voucherRevision" : "authorityVersion"), Map.copyOf(matched));
        } else if (row.path("posted").isObject() || row.path("upstream").isObject()) {
            throw unavailable();
        }
        return new Resolution(authority, eventId, version, proof, link);
    }

    private static AccountingStandard standard(JsonNode row) {
        return switch (text(row, "standard")) {
            case "GENERAL" -> AccountingStandard.enterprise;
            case "SMALL" -> AccountingStandard.small;
            default -> throw unavailable();
        };
    }

    private static JsonNode catalog(String file) {
        var resource = new ClassPathResource(RESOURCE_PREFIX + file);
        try (var stream = resource.getInputStream()) {
            var data = JSON.readTree(stream);
            if (data == null || !SAMPLE_SET.equals(text(data, "sampleSetCode")) || !"1".equals(data.path("sampleSetVersion").textValue())
                || !"PLATFORM_TRIAL_ONLY".equals(text(data, "purpose"))) throw unavailable();
            return data;
        } catch (IOException ex) {
            throw unavailable();
        }
    }

    private static Map<String, JsonNode> index(JsonNode values, String key) {
        var byKey = new LinkedHashMap<String, JsonNode>();
        for (var value : values) {
            if (byKey.putIfAbsent(text(value, key), value) != null) throw unavailable();
        }
        return byKey;
    }

    private static JsonNode rows(JsonNode row, String field) {
        var value = row.path(field);
        if (!value.isArray()) throw unavailable();
        return value;
    }

    private static String text(JsonNode row, String field) {
        String value = row.path(field).textValue();
        if (value == null || value.isBlank()) throw unavailable();
        return value;
    }

    private static BigDecimal decimal(JsonNode row, String field) {
        try {
            return new BigDecimal(text(row, field));
        } catch (NumberFormatException invalid) {
            throw unavailable();
        }
    }

    private static boolean positiveId(String value) {
        return value != null && value.matches("[1-9][0-9]{0,18}");
    }

    private static BusinessException unavailable() {
        return new BusinessException(1090, "两准则资金登记样例与来源依据无法核实", HttpStatus.SERVICE_UNAVAILABLE);
    }
}
