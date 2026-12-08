package com.fms.voucher;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fms.common.exception.BusinessException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** 模块 11 登记的隔离原事实和预期，供 07 平台试算使用。 */
@Component
final class PlatformAssetDisposalTrialSamples {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Set<String> BASE_BRANCHES = Set.of("OPEN_AND_LATER_PARTIAL", "SAME_TIME_NEW_CASH",
        "SAME_EFFECT_ALREADY_POSTED", "PARTIAL_SAME_TIME_THEN_SETTLE", "UNKNOWN_CASH_SOURCE",
        "ZERO_NET_NONZERO_COMPONENTS");
    private static final Set<String> NEGATIVE_BRANCHES =
        Set.of("MISSING_GAIN_LOSS_MAPPING", "WRONG_GAIN_LOSS_SUBJECT");
    private final AccountingEventTypeCatalog events;

    PlatformAssetDisposalTrialSamples(AccountingEventTypeCatalog events) {
        this.events = events;
    }

    record Samples(JsonNode registration, List<Sample> cases) { }

    record Sample(String code, int versionNo, String sha256, JsonNode facts, JsonNode mappingOverride,
                  JsonNode expected) { }

    Samples require(String standard, String disposalMethod) {
        String template = templateCode(disposalMethod);
        if (standard == null || !Set.of("enterprise", "small").contains(standard)) throw unavailable();
        var event = events.requireAssetDisposalTrialVersion();
        if (!"1101201".equals(event.eventTypeId()) || !"1101202".equals(event.typeVersionId())
            || !"1".equals(event.versionNo())) throw unavailable();
        JsonNode catalog = readCatalog(template, disposalMethod);
        var registrations = new LinkedHashMap<String, JsonNode>();
        for (JsonNode row : rows(catalog, "registrations", 2)) {
            String key = text(row, "standard");
            String code = registrationCode(key, template);
            if (!code.equals(text(row, "code")) || registrations.putIfAbsent(key, row) != null
                || !"记".equals(text(row, "voucherType"))) throw unavailable();
        }
        var baseByCode = new LinkedHashMap<String, JsonNode>();
        for (JsonNode row : rows(catalog, "cases", 12)) putCase(baseByCode, row);
        var negativeByCode = new LinkedHashMap<String, JsonNode>();
        for (JsonNode row : rows(catalog, "gainLossRejectionCases", 4)) putCase(negativeByCode, row);

        var selected = new ArrayList<Sample>();
        for (var registration : registrations.entrySet()) {
            String code = registrationCode(registration.getKey(), template);
            var base = baseByCode.values().stream().filter(row -> code.equals(row.path("registrationCode").textValue())).toList();
            var negative = negativeByCode.values().stream()
                .filter(row -> code.equals(row.path("registrationCode").textValue())).toList();
            checkBranches(code, base, BASE_BRANCHES);
            checkBranches(code, negative, NEGATIVE_BRANCHES);
            if (!standard.equals(registration.getKey())) continue;
            for (var row : base) {
                selected.add(sample(event, registration.getValue(), row, row, MissingNode.getInstance()));
            }
            for (var row : negative) {
                var source = baseByCode.get(text(row, "inputCaseCode"));
                var override = row.path("replaceIsolatedGainLossConfiguration");
                if (source == null || !code.equals(source.path("registrationCode").textValue())
                    || !code.concat("-OPEN_AND_LATER_PARTIAL").equals(text(source, "code"))
                    || !(override.isNull() || override.isObject())) throw unavailable();
                selected.add(sample(event, registration.getValue(), row, source, override));
            }
        }
        return new Samples(registrations.get(standard), List.copyOf(selected));
    }

    static String templateCode(String method) {
        return switch (method) {
            case "出售" -> "ASSET_SALE";
            case "报废" -> "ASSET_SCRAP";
            case null, default -> throw unavailable();
        };
    }

    private static JsonNode readCatalog(String template, String method) {
        String suffix = "ASSET_SALE".equals(template) ? "sale" : "scrap";
        var resource = new ClassPathResource("accounting/asset-disposal-" + suffix + "-platform-trial-samples-v1.json");
        try (var stream = resource.getInputStream()) {
            JsonNode catalog = JSON.readTree(stream);
            if (catalog == null || !catalog.isObject() || !method.equals(text(catalog, "disposalMethod"))
                || !"11".equals(text(catalog, "businessOwner")) || !"CNY".equals(text(catalog, "currencyCode"))
                || !"DOMAIN_FACT".equals(text(catalog, "sourceAuthorityKind"))
                || !"ISOLATED_TRIAL_SAMPLE_CANDIDATE".equals(text(catalog, "evidenceKind"))) throw unavailable();
            return catalog;
        } catch (IOException failure) {
            throw unavailable();
        }
    }

    private static String registrationCode(String standard, String template) {
        return switch (standard) {
            case "enterprise" -> "GENERAL-" + template.replace('_', '-');
            case "small" -> "SMALL-" + template.replace('_', '-');
            default -> throw unavailable();
        };
    }

    private static JsonNode rows(JsonNode catalog, String field, int count) {
        var rows = catalog.path(field);
        if (!rows.isArray() || rows.size() != count) throw unavailable();
        return rows;
    }

    private static void putCase(Map<String, JsonNode> cases, JsonNode row) {
        var version = row.path("versionNo");
        if (!version.isInt() || version.intValue() != 1 || !row.path("expected").isObject()
            || cases.putIfAbsent(text(row, "code"), row) != null) throw unavailable();
    }

    private static void checkBranches(String code, List<JsonNode> rows, Set<String> required) {
        var keys = new LinkedHashSet<String>();
        for (var row : rows) keys.add(text(row, "code"));
        if (required.size() != rows.size() || !required.stream().allMatch(branch -> keys.contains(code + "-" + branch))) {
            throw unavailable();
        }
    }

    private static Sample sample(AccountingEventTypeCatalog.AssetTrialVersion event, JsonNode registration,
                                 JsonNode definition, JsonNode facts, JsonNode override) {
        var evidence = JSON.createObjectNode()
            .put("eventTypeId", event.eventTypeId()).put("typeVersionId", event.typeVersionId())
            .put("eventVersionNo", event.versionNo()).put("evidenceKind", "ISOLATED_TRIAL_SAMPLE_CANDIDATE");
        evidence.set("registration", registration);
        evidence.set("definition", definition);
        evidence.set("facts", facts);
        return new Sample(text(definition, "code"), definition.path("versionNo").intValue(),
            AccountingRulePresetSources.trialDefinitionDigest(evidence), facts, override, definition.path("expected"));
    }

    private static String text(JsonNode node, String field) {
        String value = node.path(field).textValue();
        if (value == null || value.isBlank()) throw unavailable();
        return value;
    }

    private static BusinessException unavailable() {
        return new BusinessException(1090, "平台固定资产处置登记样例缺失、重复或无法核实", HttpStatus.SERVICE_UNAVAILABLE);
    }
}
