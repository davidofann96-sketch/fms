package com.fms.tenant;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.auxiliary.AuxiliaryPresetVersionService.Version;
import com.fms.printtemplate.PrintInitializationPlan;
import com.fms.report.ReportInitializationPlan;
import com.fms.subject.SubjectInitializationPlan;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;

/** 企业预留中的非敏感创建输入及已冻结的组件来源。 */
final class TenantCreationRequestSnapshot {
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private TenantCreationRequestSnapshot() {}

    static String freeze(TenantCreateRequest request) {
        return freeze(request, (PrintInitializationPlan) null);
    }

    static String freeze(TenantCreateRequest request, PrintInitializationPlan printPlan) {
        return freeze(request, new InitializationPlans(printPlan == null ? 1 : 2, printPlan, null, null, null, null, null)).toString();
    }

    static String freeze(TenantCreateRequest request, PrintInitializationPlan printPlan, YearMonth businessMonth,
            SubjectInitializationPlan subjectPlan, Version auxiliaryPreset, ReportInitializationPlan reportPlan,
            TenantCreationPublishedPresets publishedPresets) {
        return freeze(request, new InitializationPlans(8, printPlan, businessMonth, subjectPlan, auxiliaryPreset,
            reportPlan, publishedPresets)).toString();
    }

    private static JsonNode freeze(TenantCreateRequest request, InitializationPlans plans) {
        request.requireBookkeepingInputs();
        request.requireCapacity();
        if (plans.schemaVersion() > 1 && request.initializationMode() != InitializationMode.auto) throw invalid();
        var snapshot = JSON.createObjectNode();
        snapshot.put("schemaVersion", plans.schemaVersion());
        snapshot.put("requestDigest", TenantCreationDigests.request(request));
        snapshot.set("input", JSON.valueToTree(request));
        if (plans.printPlan() != null) snapshot.set("printTemplates", JSON.valueToTree(plans.printPlan()));
        if (plans.schemaVersion() >= 3) {
            requireFrozenSubjectSource(plans);
            if (plans.schemaVersion() >= 4 && (!request.bookStartMonth().equals(plans.businessMonth())
                || plans.subjectPlan().year() != request.bookStartFiscalYear())) throw invalid();
            snapshot.put("businessYearMonth", plans.businessMonth().toString());
            snapshot.set("subjectPreset", JSON.valueToTree(plans.subjectPlan()));
        }
        if (plans.schemaVersion() >= 5) {
            requireAuxiliarySource(plans.auxiliaryPreset());
            snapshot.set("auxiliaryTypes", JSON.valueToTree(plans.auxiliaryPreset()));
        }
        if (plans.schemaVersion() >= 7) {
            if (plans.reportPlan() == null || !plans.reportPlan().sources().stream()
                .map(ReportInitializationPlan.Source::templateCode).toList()
                .equals(ReportInitializationPlan.templateCodes(request.accountingStandard()))) throw invalid();
            snapshot.set("reportTemplates", JSON.valueToTree(plans.reportPlan()));
        }
        if (plans.schemaVersion() == 8) {
            if (plans.publishedPresets() == null) throw invalid();
            snapshot.set("publishedPresets", JSON.valueToTree(plans.publishedPresets()));
        }
        return snapshot;
    }

    static void requireMatches(String snapshot, String requestDigest, TenantCreateRequest request) {
        if (!TenantCreationDigests.request(request).equals(requestDigest)) throw invalid();
        JsonNode parsed = read(snapshot);
        var original = packageSnapshot(parsed);
        var expected = freeze(request, readPlans(original));
        if (original.equals(expected)) return;
        var originalCapacity = original.path("input").path("maxUserCount");
        if (!originalCapacity.isIntegralNumber() || !originalCapacity.canConvertToInt()
            || !Integer.toString(originalCapacity.intValue()).equals(request.maxUserCount())) throw invalid();
        var comparable = (com.fasterxml.jackson.databind.node.ObjectNode) expected;
        ((com.fasterxml.jackson.databind.node.ObjectNode) comparable.get("input")).set("maxUserCount", originalCapacity);
        if (!original.equals(comparable)) throw invalid();
    }

    record CommonSources(String administrator, String roles, String settlements) { }

    static boolean allowsLegacyCreationReceipt(String snapshot) {
        var schemaVersion = read(snapshot).path("schemaVersion");
        if (!schemaVersion.isInt() || schemaVersion.intValue() < 1 || schemaVersion.intValue() > 8) throw invalid();
        // 冻结共同来源的新格式与同事务保存的操作号、企业身份一起使用。
        return schemaVersion.intValue() < 6;
    }

    static String freezeCommonSources(String snapshot, TenantCreateRequest request) {
        var parsed = (com.fasterxml.jackson.databind.node.ObjectNode) read(snapshot);
        boolean auto = request.initializationMode() == InitializationMode.auto;
        int expectedPackageSchema = auto ? 8 : 1;
        if (parsed.path("schemaVersion").intValue() != expectedPackageSchema) throw invalid();
        if (!auto) parsed.put("schemaVersion", 6);
        parsed.set("commonSources", JSON.valueToTree(currentCommonSources(request)));
        return parsed.toString();
    }

    static CommonSources requireCurrentCommonSources(String snapshot, TenantCreateRequest request) {
        var parsed = read(snapshot);
        var sources = currentCommonSources(request);
        var version = parsed.path("schemaVersion");
        if (!version.isInt() || version.intValue() < 6 || version.intValue() > 8
            || !parsed.path("commonSources").equals(JSON.valueToTree(sources))) {
            throw new TenantLifecycleFenceException("原企业创建预留的共同组件来源缺失或已变化");
        }
        return sources;
    }

    private static CommonSources currentCommonSources(TenantCreateRequest request) {
        String roles = sourceVersion("PRESET_ROLES", com.fms.role.RoleService.provisioningPresetSource());
        var admin = JSON.createObjectNode().put("tenant", request.tenantCode())
            .put("loginUsername", request.tenantCode() + "_admin").put("realName", request.initialAdministratorRealName())
            .put("role", "company_admin").put("roleSource", roles)
            .put("loginNormalization", com.fms.auth.LoginIdentityKeys.CURRENT_VERSION).put("forceChangePassword", true);
        return new CommonSources(sourceVersion("ADMIN_USER", admin), roles,
            sourceVersion("SETTLEMENT_METHODS", com.fms.fund.FundService.provisioningSettlementSource()));
    }

    static String freezeComponentSample(String snapshot, String planSha256) {
        var parsed = (com.fasterxml.jackson.databind.node.ObjectNode) read(snapshot);
        requireComponentSample(snapshot, null);
        if (!planSha256.matches("[A-F0-9]{64}") || parsed.path("schemaVersion").asInt(-1) != 6
            || !"skip".equals(parsed.path("input").path("initializationMode").textValue())) throw invalid();
        return parsed.put("componentSamplePlanSha256", planSha256).toString();
    }

    static void requireComponentSample(String snapshot, String expected) {
        JsonNode actual = read(snapshot).get("componentSamplePlanSha256");
        if (expected == null ? actual != null : actual == null || !expected.equals(actual.textValue())) throw invalid();
    }

    private static String sourceVersion(String component, JsonNode definition) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(definition));
            return component + ":" + java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException | com.fasterxml.jackson.core.JsonProcessingException failure) {
            throw new IllegalStateException("企业共同组件来源摘要生成失败", failure);
        }
    }

    /** 第六版保留旧正文，第七版起冻结报表，第八版加入摘要库与资产分类来源。 */
    private static JsonNode packageSnapshot(JsonNode parsed) {
        var schemaVersion = parsed.path("schemaVersion");
        if (!schemaVersion.isInt()) throw invalid();
        int version = schemaVersion.intValue();
        if (version < 6 || version > 8) return parsed;
        var sources = parsed.path("commonSources");
        if (!sources.isObject() || sources.size() != 3
            || !sources.path("administrator").asText("").matches("ADMIN_USER:[0-9a-f]{64}")
            || !sources.path("roles").asText("").matches("PRESET_ROLES:[0-9a-f]{64}")
            || !sources.path("settlements").asText("").matches("SETTLEMENT_METHODS:[0-9a-f]{64}")) throw invalid();
        var mode = parsed.path("input").path("initializationMode");
        boolean auto = parsed.has("printTemplates");
        if (!mode.isTextual() || !(auto ? "auto" : "skip").equals(mode.textValue()) || (version >= 7 && !auto)) {
            throw invalid();
        }
        var original = (com.fasterxml.jackson.databind.node.ObjectNode) parsed.deepCopy();
        original.remove("commonSources");
        if (original.has("componentSamplePlanSha256")) {
            if (version != 6 || auto || !original.path("componentSamplePlanSha256").asText("").matches("[A-F0-9]{64}")) throw invalid();
            original.remove("componentSamplePlanSha256");
        }
        if (version == 6) original.put("schemaVersion", auto ? 5 : 1);
        return original;
    }

    static PrintInitializationPlan printPlan(String snapshot) {
        return readPlans(packageSnapshot(read(snapshot))).printPlan();
    }

    static SubjectInitializationPlan subjectPlan(String snapshot) {
        return readPlans(packageSnapshot(read(snapshot))).subjectPlan();
    }

    static YearMonth subjectBusinessMonth(String snapshot) {
        return readPlans(packageSnapshot(read(snapshot))).businessMonth();
    }

    static Version auxiliaryPreset(String snapshot) {
        return readPlans(packageSnapshot(read(snapshot))).auxiliaryPreset();
    }

    static ReportInitializationPlan reportPlan(String snapshot) {
        return readPlans(packageSnapshot(read(snapshot))).reportPlan();
    }

    static TenantCreationPublishedPresets publishedPresets(String snapshot) {
        return readPlans(packageSnapshot(read(snapshot))).publishedPresets();
    }

    private static InitializationPlans readPlans(JsonNode parsed) {
        JsonNode schemaVersion = parsed.get("schemaVersion");
        if (schemaVersion == null || !schemaVersion.isInt()) throw invalid();
        int version = schemaVersion.intValue();
        if (version == 1 && !parsed.has("printTemplates")) return new InitializationPlans(1, null, null, null, null, null, null);
        if (version < 2 || version == 6 || version > 8) throw invalid();

        JsonNode printSource = parsed.path("printTemplates");
        if (!printSource.isObject()) throw invalid();
        try {
            var printPlan = JSON.treeToValue(printSource, PrintInitializationPlan.class);
            if (version == 2) return new InitializationPlans(2, printPlan, null, null, null, null, null);

            JsonNode subjectSource = parsed.path("subjectPreset");
            JsonNode monthSource = parsed.path("businessYearMonth");
            int expectedFields = 6 + (version >= 5 ? 1 : 0) + (version >= 7 ? 1 : 0) + (version == 8 ? 1 : 0);
            if (parsed.size() != expectedFields
                || !parsed.path("requestDigest").isTextual() || !parsed.path("input").isObject()
                || !subjectSource.isObject() || !monthSource.isTextual()) throw invalid();

            var subjectPlan = JSON.treeToValue(subjectSource, SubjectInitializationPlan.class);
            YearMonth businessMonth = YearMonth.parse(monthSource.textValue());
            Version auxiliaryPreset = null;
            if (version >= 5) {
                JsonNode auxiliarySource = parsed.path("auxiliaryTypes");
                auxiliaryPreset = JSON.treeToValue(auxiliarySource, Version.class);
                requireAuxiliarySource(auxiliaryPreset);
                if (!auxiliarySource.equals(JSON.valueToTree(auxiliaryPreset))) throw invalid();
            }
            ReportInitializationPlan reportPlan = null;
            if (version >= 7) {
                JsonNode reportSource = parsed.path("reportTemplates");
                if (!reportSource.isObject()) throw invalid();
                reportPlan = JSON.treeToValue(reportSource, ReportInitializationPlan.class);
                if (!reportSource.equals(JSON.valueToTree(reportPlan))) throw invalid();
            }
            TenantCreationPublishedPresets publishedPresets = null;
            if (version == 8) {
                JsonNode source = parsed.path("publishedPresets");
                if (!source.isObject()) throw invalid();
                publishedPresets = JSON.treeToValue(source, TenantCreationPublishedPresets.class);
                if (!source.equals(JSON.valueToTree(publishedPresets))) throw invalid();
            }
            var plans = new InitializationPlans(version, printPlan, businessMonth, subjectPlan, auxiliaryPreset, reportPlan,
                publishedPresets);
            requireFrozenSubjectSource(plans);
            if (!businessMonth.toString().equals(monthSource.textValue())
                || !subjectSource.equals(JSON.valueToTree(subjectPlan)) || !printSource.equals(JSON.valueToTree(printPlan))) {
                throw invalid();
            }
            return plans;
        } catch (com.fasterxml.jackson.core.JsonProcessingException | DateTimeParseException malformedPlan) {
            throw invalid();
        }
    }

    private static void requireFrozenSubjectSource(InitializationPlans plans) {
        if (plans.printPlan() == null || plans.subjectPlan() == null || plans.businessMonth() == null
            || plans.schemaVersion() == 3 && plans.businessMonth().getYear() != plans.subjectPlan().year()) throw invalid();
    }

    private static void requireAuxiliarySource(Version source) {
        if (source == null || source.version() == null || source.version().isBlank()
            || source.items() == null || source.items().isEmpty()) throw invalid();
    }

    private record InitializationPlans(int schemaVersion, PrintInitializationPlan printPlan, YearMonth businessMonth,
            SubjectInitializationPlan subjectPlan, Version auxiliaryPreset, ReportInitializationPlan reportPlan,
            TenantCreationPublishedPresets publishedPresets) { }

    /** 已按当前请求核验的快照允许数据库JSON调整键顺序及格式。 */
    static boolean same(String first, String second) {
        return read(first).equals(read(second));
    }

    private static JsonNode read(String snapshot) {
        if (snapshot == null || snapshot.isBlank()) throw invalid();
        try {
            JsonNode parsed = JSON.readTree(snapshot);
            if (parsed == null || !parsed.isObject()) throw invalid();
            return parsed;
        }
        catch (java.io.IOException invalidJson) { throw invalid(); }
    }

    private static TenantLifecycleFenceException invalid() {
        return new TenantLifecycleFenceException("企业创建预留命令快照不能验证");
    }
}
