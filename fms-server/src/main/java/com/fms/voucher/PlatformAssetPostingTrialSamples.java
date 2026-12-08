package com.fms.voucher;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.AccountingStandard;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** 平台发布试算的随版样例，不提供企业资产确认事实或事件受理身份。 */
@Component
final class PlatformAssetPostingTrialSamples {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Set<String> BALANCED_BRANCHES = Set.of(
        "FULL_AUXILIARY", "PROVEN_NO_AUXILIARY", "OPTIONAL_AUXILIARY_SELECTED");
    private static final Map<String, String> REJECTED_BRANCHES = Map.of(
        "MISSING_ASSET_AUXILIARY", "MISSING_REQUIRED_AUXILIARY",
        "MISSING_COUNTERPART_AUXILIARY", "MISSING_REQUIRED_AUXILIARY",
        "MISSING_CONFIRMATION", "MISSING_CONFIRMATION",
        "WRONG_ASSET_SUBJECT", "ASSET_SUBJECT_SOURCE_MISMATCH",
        "WRONG_COUNTERPART_SUBJECT", "COUNTERPART_SUBJECT_SOURCE_MISMATCH");
    private static final Set<String> DEPRECIATION_BRANCHES = Set.of(
        "DIRECT_DEPARTMENT", "ORGANIZATION_RULE", "ORGANIZATION_DEFAULT", "MIXED_TERMINAL_AND_ZERO",
        "ALL_ZERO", "MISSING_WORKLOAD", "ORGANIZATION_MAPPING_MISSING", "ORGANIZATION_MAPPING_INACTIVE",
        "ORGANIZATION_MAPPING_AMBIGUOUS");
    private final AccountingEventTypeCatalog events;
    private final PlatformAssetDisposalTrialSamples disposalSamples;

    PlatformAssetPostingTrialSamples(AccountingEventTypeCatalog events, PlatformAssetDisposalTrialSamples disposalSamples) {
        this.events = events;
        this.disposalSamples = disposalSamples;
    }

    record Samples(JsonNode registration, List<Sample> cases) { }

    record Sample(String code, int versionNo, String sha256, JsonNode facts) { }

    Samples require(AccountingStandard standard) {
        if (standard == null) throw unavailable();
        JsonNode catalog = readCatalog();
        var event = events.requireAssetPostingTrialVersion();
        if (!event.eventTypeId().equals(catalog.path("eventTypeId").textValue())
            || !event.typeVersionId().equals(catalog.path("typeVersionId").textValue())
            || !event.versionNo().equals(catalog.path("eventVersionNo").asText())) throw unavailable();
        // 样例使用的借贷事实必须来自这个事件版正式登记的会计可见字段。
        var inputs = event.fields().stream().map(field ->
            field.scope() + "." + field.fieldCode() + ":" + field.dataType()).collect(java.util.stream.Collectors.toSet());
        if (!inputs.containsAll(Set.of("HEADER.accountingDate:DATE", "HEADER.currencyCode:STRING",
            "LINE.capitalizationValue:DECIMAL", "LINE.categoryAssetSubjectCode:STRING",
            "LINE.confirmedCounterpartSubjectCode:STRING"))) throw unavailable();
        Map<String, JsonNode> registrations = registrations(catalog.path("registrations"));
        String selected = standard == AccountingStandard.enterprise ? "GENERAL-ASSET-ACQUISITION"
            : "SMALL-ASSET-ACQUISITION";
        var branchesByRegistration = new HashMap<String, Set<String>>();
        var samples = new ArrayList<Sample>();
        for (JsonNode row : catalog.path("cases")) {
            String registrationCode = requiredText(row, "registrationCode");
            JsonNode registration = registrations.get(registrationCode);
            String code = requiredText(row, "code");
            String prefix = registrationCode + "-";
            if (registration == null || !code.startsWith(prefix) || !row.path("versionNo").isInt()
                || row.path("versionNo").intValue() != 1) throw unavailable();
            String branch = code.substring(prefix.length());
            var observed = branchesByRegistration.computeIfAbsent(registrationCode, ignored -> new HashSet<>());
            if (!observed.add(branch)) throw unavailable();
            validateExpected(registration, row, branch);
            if (selected.equals(registrationCode)) {
                samples.add(new Sample(code, 1, caseDigest(catalog, registration, row), row));
            }
        }
        // 两准则均需完成登记校验，不能用另一准则或部分反例代替缺失分支。
        int requiredBranchCount = BALANCED_BRANCHES.size() + REJECTED_BRANCHES.size();
        for (String code : registrations.keySet()) {
            if (branchesByRegistration.getOrDefault(code, Set.of()).size() != requiredBranchCount) throw unavailable();
        }
        return new Samples(registrations.get(selected), List.copyOf(samples));
    }

    Samples requireDepreciation(AccountingStandard standard) {
        var unavailable = new BusinessException(1090, "平台正常折旧登记样例缺失、重复或无法核实",
            HttpStatus.SERVICE_UNAVAILABLE);
        var resource = new ClassPathResource("accounting/asset-depreciation-platform-trial-samples-v1.json");
        try (var stream = resource.getInputStream()) {
            var catalog = JSON.readTree(stream);
            var event = events.requireAssetDepreciationTrialVersion();
            if (catalog == null || !event.eventTypeId().equals(catalog.path("eventTypeId").textValue())
                || !event.typeVersionId().equals(catalog.path("typeVersionId").textValue())
                || !event.versionNo().equals(catalog.path("eventVersionNo").asText())
                || !"ASSET_DEPRECIATION".equals(catalog.path("sourceAction").textValue())
                || !"11".equals(catalog.path("businessOwner").textValue())
                || !"CNY".equals(catalog.path("currencyCode").textValue())
                || !"DOMAIN_FACT".equals(catalog.path("sourceAuthorityKind").textValue())
                || !"ISOLATED_TRIAL_SAMPLE".equals(catalog.path("evidenceKind").textValue())
                || !catalog.path("registrations").isArray() || !catalog.path("cases").isArray()) throw unavailable;
            var registrations = new HashMap<String, JsonNode>();
            for (JsonNode row : catalog.path("registrations")) {
                String code = row.path("code").asText();
                boolean registered = switch (code) {
                    case "GENERAL-ASSET-DEPRECIATION" -> "enterprise".equals(row.path("standard").textValue())
                        && "SYS-GENERAL-2026-v2".equals(row.path("subjectVersionCode").textValue());
                    case "SMALL-ASSET-DEPRECIATION" -> "small".equals(row.path("standard").textValue())
                        && "SYS-SMALL-2026-v1".equals(row.path("subjectVersionCode").textValue());
                    default -> false;
                };
                if (!registered || !row.path("subjectYear").isInt() || row.path("subjectYear").intValue() != 2026
                    || registrations.putIfAbsent(code, row) != null) throw unavailable;
            }
            String selected = standard == AccountingStandard.enterprise ? "GENERAL-ASSET-DEPRECIATION"
                : standard == AccountingStandard.small ? "SMALL-ASSET-DEPRECIATION" : "";
            if (registrations.size() != 2 || !registrations.containsKey(selected)) throw unavailable;
            var branches = new HashMap<String, Set<String>>();
            var cases = new ArrayList<Sample>();
            for (JsonNode row : catalog.path("cases")) {
                String registrationCode = row.path("registrationCode").asText();
                var registration = registrations.get(registrationCode);
                String code = row.path("code").asText();
                String prefix = registrationCode + "-";
                if (registration == null || !code.startsWith(prefix)
                    || !row.path("versionNo").isInt() || row.path("versionNo").intValue() != 1) throw unavailable;
                String branch = code.substring(prefix.length());
                if (!DEPRECIATION_BRANCHES.contains(branch)
                    || !branches.computeIfAbsent(registrationCode, key -> new HashSet<>()).add(branch)) throw unavailable;
                if (registrationCode.equals(selected)) {
                    cases.add(new Sample(code, 1, caseDigest(catalog, registration, row), row));
                }
            }
            for (String code : registrations.keySet()) {
                if (!DEPRECIATION_BRANCHES.equals(branches.get(code))) throw unavailable;
            }
            return new Samples(registrations.get(selected), List.copyOf(cases));
        } catch (IOException invalid) {
            throw unavailable;
        }
    }

    boolean matchesStoredProof(JsonNode definition, JsonNode proof) {
        String type = definition.path("eventTypeId").textValue();
        if (events.isAssetDisposalType(type)) return matchesDisposalProof(definition, proof);
        boolean depreciation = events.isAssetDepreciationType(type);
        if (!depreciation && !events.isAssetPostingType(type)) return true;
        var event = depreciation ? events.requireAssetDepreciationTrialVersion() : events.requireAssetPostingTrialVersion();
        if (!event.typeVersionId().equals(definition.path("typeVersionId").textValue())) return false;
        AccountingStandard standard = switch (definition.path("compatibility").path("accountingStandard").asText("")) {
            case "enterprise" -> AccountingStandard.enterprise;
            case "small" -> AccountingStandard.small;
            default -> null;
        };
        if (standard == null) return false;
        var registered = depreciation ? requireDepreciation(standard) : require(standard);
        var dependencies = proof.path("dependencies");
        if (!matchesCatalogs(registered.registration(), dependencies)) return false;
        var results = proof.path("samples");
        if (!results.isArray() || results.size() != registered.cases().size()) return false;
        var remaining = new HashMap<String, Sample>();
        for (var sample : registered.cases()) remaining.put(sample.code(), sample);
        for (var result : results) {
            var sample = remaining.remove(result.path("sampleCode").textValue());
            if (sample == null || !Integer.toString(sample.versionNo()).equals(result.path("versionNo").textValue())
                || !sample.sha256().equals(result.path("sampleSha256").textValue())) return false;
            var actual = result.path("result");
            if (depreciation ? !matchesDepreciation(sample.facts(), actual) : !matchesPosting(sample.facts(), actual)) return false;
        }
        return remaining.isEmpty();
    }

    private boolean matchesDisposalProof(JsonNode definition, JsonNode proof) {
        var event = events.requireAssetDisposalTrialVersion();
        var compatibility = definition.path("compatibility");
        String method = compatibility.path("disposalMethod").textValue();
        String standard = compatibility.path("accountingStandard").asText("");
        if (!event.typeVersionId().equals(definition.path("typeVersionId").textValue())
            || !Set.of("enterprise", "small").contains(standard)
            || !("出售".equals(method) || "报废".equals(method))) return false;
        var registered = disposalSamples.require(standard, method);
        var dependencies = proof.path("dependencies");
        if (!matchesCatalogs(registered.registration(), dependencies)) return false;
        var dimensionCodes = new HashSet<String>();
        dependencies.path("auxiliaryTypes").forEach(type -> dimensionCodes.add(type.path("dimCode").textValue()));
        for (var required : registered.registration().path("subjectAuxiliaryRequirements").path("requiredByRole")) {
            if (!required.isArray()) return false;
            for (var dimension : required) {
                if (!dimensionCodes.contains(dimension.textValue())) return false;
            }
        }

        var template = dependencies.path("template");
        if (!PlatformAssetDisposalTrialSamples.templateCode(method).equals(template.path("templateCode").textValue())
            || !template.path("configurationSha256").asText("").matches("[0-9a-f]{64}")) return false;
        var results = proof.path("samples");
        if (!results.isArray() || results.size() != registered.cases().size()) return false;
        var remaining = new HashMap<String, PlatformAssetDisposalTrialSamples.Sample>();
        for (var sample : registered.cases()) remaining.put(sample.code(), sample);
        // 原键回查与采用读同一份证明。登记样例、实际分录、展示版和拒绝分支均须能与原发布对应。
        for (var result : results) {
            var sample = remaining.remove(result.path("sampleCode").textValue());
            var actual = result.path("result");
            if (sample == null || !Integer.toString(sample.versionNo()).equals(result.path("versionNo").textValue())
                || !sample.sha256().equals(result.path("sampleSha256").textValue())
                || !actual.isObject()
                || !AccountingRulePresetSources.trialDefinitionDigest(actual).equals(result.path("resultSha256").textValue())
                || !matchesDisposalResult(sample.expected(), actual, method, template)) return false;
        }
        return remaining.isEmpty();
    }

    private static boolean matchesDisposalResult(JsonNode expected, JsonNode actual, String method, JsonNode template) {
        var display = actual.path("displaySource");
        for (String field : List.of("presetId", "versionNo", "templateCode", "configurationSha256")) {
            if (!template.path(field).isTextual() || !template.path(field).equals(display.path(field))) return false;
        }
        var groups = actual.path("groups");
        if (!groups.isArray()) return false;
        String disposition = expected.path("disposition").asText("");
        if ("BLOCKED_UNVERIFIED_FUNDS".equals(disposition) || "REJECTED".equals(disposition)) {
            String reason = "REJECTED".equals(disposition) ? expected.path("reasonSemantic").asText("") : disposition;
            return !reason.isBlank() && reason.equals(actual.path("reason").textValue())
                && "REJECTED".equals(actual.path("outcome").textValue()) && groups.isEmpty()
                && actual.path("eligibleForPublication").isBoolean() && !actual.path("eligibleForPublication").booleanValue();
        }
        if (!"BALANCED_AMOUNT_AND_SOURCE_CANDIDATE".equals(disposition)
            || !"BALANCED".equals(actual.path("outcome").textValue())
            || !method.equals(actual.path("disposalMethod").textValue())
            || groups.size() != 1 + expected.path("sameTimeNewFundGroupCount").asInt(-1)
            || groups.isEmpty()) return false;
        var fields = expected.fields();
        while (fields.hasNext()) {
            var field = fields.next();
            if (!"disposition".equals(field.getKey()) && !field.getValue().equals(actual.path(field.getKey()))) return false;
        }
        return true;
    }

    private static boolean matchesCatalogs(JsonNode registration, JsonNode dependencies) {
        var subjects = dependencies.path("subjects");
        var subject = subjects.path(0);
        if (!subjects.isArray() || subjects.size() != 1
            || !registration.path("standard").equals(subject.path("accountingStandard"))
            || !registration.path("subjectYear").equals(subject.path("year"))
            || !registration.path("subjectVersionCode").equals(subject.path("versionCode"))
            || !subject.path("sourceRevision").asText("").matches("[0-9a-f]{64}")) return false;
        var types = dependencies.path("auxiliaryTypes");
        if (!types.isArray() || types.isEmpty()) return false;
        var version = types.path(0).path("versionNo");
        if (!positiveId(version)) return false;
        var seen = new HashSet<String>();
        for (var type : types) {
            String code = type.path("dimCode").textValue();
            if (code == null || code.isBlank() || !seen.add(code) || !version.equals(type.path("versionNo"))) return false;
        }
        // 本版登记的每种辅助都被至少一条成功分录实际使用，不能用空维度证明采用资格。
        var required = registration.path("auxiliaryValues").fieldNames();
        while (required.hasNext()) if (!seen.contains(required.next())) return false;
        return true;
    }

    private static boolean matchesDepreciation(JsonNode facts, JsonNode actual) {
        if (!(actual instanceof ObjectNode result) || !facts.path("result").equals(result.path("state"))) return false;
        var comparable = result.deepCopy();
        comparable.remove("state");
        return facts.path("expected").equals(comparable);
    }

    private static boolean matchesPosting(JsonNode facts, JsonNode actual) {
        var expected = facts.path("expected");
        var groups = actual.path("groups");
        if (!facts.path("result").equals(actual.path("outcome")) || !groups.isArray()
            || groups.size() != expected.path("voucherGroupCount").intValue()) return false;
        if ("REJECTED".equals(actual.path("outcome").textValue())) {
            var missing = actual.has("missingRequiredAuxiliary") ? actual.path("missingRequiredAuxiliary") : JSON.createArrayNode();
            return actual.size() == (missing.isEmpty() ? 3 : 4) && expected.path("reason").equals(actual.path("failureReason"))
                && expected.path("missingRequiredAuxiliary").equals(missing);
        }
        if (actual.size() != 2 || groups.size() != 1) return false;
        var group = groups.path(0);
        var entries = group.path("entries");
        if (group.size() != 3 || !"0.000000".equals(group.path("difference").textValue()) || !entries.isArray()
            || !facts.path("line").path("sourceLineKey").equals(group.path("groupKey"))) return false;
        var lines = JSON.createArrayNode();
        for (var entry : entries) {
            if (!(entry instanceof ObjectNode row) || !"CNY".equals(row.path("currencyCode").textValue())
                || !row.path("auxiliaryValues").isArray()) return false;
            var comparable = row.deepCopy();
            comparable.remove("currencyCode");
            var auxiliary = comparable.putObject("auxiliaryValues");
            for (var item : row.path("auxiliaryValues")) {
                String code = item.path("dimensionCode").textValue();
                String value = item.path("sampleValueKey").textValue();
                if (item.size() != 2 || code == null || value == null || auxiliary.has(code)) return false;
                auxiliary.put(code, value);
            }
            lines.add(comparable);
        }
        return expected.path("voucherLines").equals(lines);
    }

    private static boolean positiveId(JsonNode value) {
        String text = value.textValue();
        if (text == null || !text.matches("[1-9][0-9]{0,18}")) return false;
        try {
            return Long.parseLong(text) > 0;
        } catch (NumberFormatException overflow) {
            return false;
        }
    }

    private static JsonNode readCatalog() {
        var resource = new ClassPathResource("accounting/asset-posting-platform-trial-samples-v1.json");
        try (var stream = resource.getInputStream()) {
            JsonNode catalog = JSON.readTree(stream);
            if (catalog == null || !catalog.isObject() || !"ASSET_POSTING".equals(catalog.path("sourceAction").textValue())
                || !"1101001".equals(catalog.path("eventTypeId").textValue())
                || !"1101002".equals(catalog.path("typeVersionId").textValue())
                || !catalog.path("eventVersionNo").isInt() || catalog.path("eventVersionNo").intValue() != 1
                || !"11".equals(catalog.path("businessOwner").textValue())
                || !"CNY".equals(catalog.path("currencyCode").textValue())
                || !"DOMAIN_FACT".equals(catalog.path("sourceAuthorityKind").textValue())
                || !"ISOLATED_TRIAL_SAMPLE".equals(catalog.path("evidenceKind").textValue())
                || !catalog.path("registrations").isArray() || !catalog.path("cases").isArray()) throw unavailable();
            return catalog;
        } catch (IOException invalid) {
            throw unavailable();
        }
    }

    private static Map<String, JsonNode> registrations(JsonNode rows) {
        var registrations = new HashMap<String, JsonNode>();
        for (JsonNode row : rows) {
            String code = requiredText(row, "code");
            String standard = requiredText(row, "standard");
            String subjectVersion = requiredText(row, "subjectVersionCode");
            boolean matches = switch (standard) {
                case "enterprise" -> "GENERAL-ASSET-ACQUISITION".equals(code) && "SYS-GENERAL-2026-v2".equals(subjectVersion);
                case "small" -> "SMALL-ASSET-ACQUISITION".equals(code) && "SYS-SMALL-2026-v1".equals(subjectVersion);
                default -> false;
            };
            String amount = requiredText(row, "capitalizationValue");
            if (!matches || !row.path("subjectYear").isInt() || row.path("subjectYear").intValue() != 2026
                || !amount.matches("(?:0|[1-9][0-9]{0,11})\\.[0-9]{6}") || "0.000000".equals(amount)
                || registrations.putIfAbsent(code, row) != null) throw unavailable();
        }
        if (registrations.size() != 2) throw unavailable();
        return registrations;
    }

    private static void validateExpected(JsonNode registration, JsonNode row, String branch) {
        JsonNode expected = row.path("expected");
        JsonNode groups = expected.path("voucherGroupCount");
        JsonNode lines = expected.path("voucherLines");
        if (!groups.isInt() || !lines.isArray() || !expected.path("missingRequiredAuxiliary").isArray()) throw unavailable();
        if (BALANCED_BRANCHES.contains(branch)) {
            JsonNode amount = registration.path("capitalizationValue");
            if (!"BALANCED".equals(row.path("result").textValue()) || groups.intValue() != 1 || lines.size() != 2
                || !amount.equals(row.path("amount")) || !amount.equals(row.path("line").path("capitalizationValue"))) {
                throw unavailable();
            }
            return;
        }
        // 反例保留故意缺失或不匹配的原事实，登记只核其预期拒绝而不预先修正输入。
        String reason = REJECTED_BRANCHES.get(branch);
        if (reason == null || !"REJECTED".equals(row.path("result").textValue())
            || groups.intValue() != 0 || !lines.isEmpty() || !reason.equals(expected.path("reason").textValue())) {
            throw unavailable();
        }
    }

    private static String caseDigest(JsonNode catalog, JsonNode registration, JsonNode row) {
        // 发布证据绑定事件版、登记和该次完整案例，含有意缺失的事实及预期结果。
        var evidence = JSON.createObjectNode();
        for (String field : List.of("eventTypeId", "typeVersionId", "eventVersionNo", "currencyCode", "sourceAuthorityKind",
            "sourceAction", "businessOwner", "evidenceKind")) {
            evidence.set(field, catalog.path(field));
        }
        evidence.set("registration", registration);
        evidence.set("case", row);
        return AccountingRulePresetSources.trialDefinitionDigest(evidence);
    }

    private static String requiredText(JsonNode row, String field) {
        String value = row.path(field).textValue();
        if (value == null || value.isBlank()) throw unavailable();
        return value;
    }

    private static BusinessException unavailable() {
        return new BusinessException(1090, "平台固定资产入账登记样例缺失、重复或无法核实", HttpStatus.SERVICE_UNAVAILABLE);
    }
}
