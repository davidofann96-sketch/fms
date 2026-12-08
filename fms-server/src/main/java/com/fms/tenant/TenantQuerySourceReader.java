package com.fms.tenant;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.common.exception.BusinessException;
import com.fms.report.ReportInitializationPlan;
import com.fms.tenant.TenantQueryModels.ConfigurationFacts;
import com.fms.tenant.TenantQueryModels.ExactCapacity;
import com.fms.tenant.TenantQueryModels.InitializationComponent;
import com.fms.tenant.TenantQueryModels.InitializationSourceVersion;
import com.fms.tenant.TenantQueryModels.InitializationSummary;
import com.fms.tenant.TenantQueryModels.ModuleCode;
import com.fms.tenant.TenantQueryModels.ModuleConfiguration;
import com.fms.tenant.TenantQueryModels.SourceFact;
import com.fms.tenant.TenantQueryModels.SourceReason;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import com.fms.tenant.TenantQueryModels.ConfigurationRow;
import com.fms.tenant.TenantQueryModels.TenantConfiguration;
import com.fms.tenant.TenantQueryModels.ConfigurationValues;
import com.fms.tenant.TenantQueryModels.SystemParameters;
import com.fms.tenant.TenantQueryModels.ModuleEnablement;
import com.fms.tenant.TenantQueryModels.SourceState;
import java.util.EnumMap;
import org.springframework.http.HttpStatus;

/** 配置来源字段的严格白名单解析；普通结果不授予业务权限。 */
public final class TenantQuerySourceReader {
    private static final ObjectMapper JSON = new ObjectMapper(
        new JsonFactory().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION))
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(DeserializationFeature.USE_BIG_INTEGER_FOR_INTS)
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    public TenantModuleAvailability readModuleAvailability(TenantQueryModels.ModuleCode module, TenantQueryTarget target,
            com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transactionContext) {
        return TenantModuleAvailability.read(this, target, module, transactionContext);
    }

    public TenantQueryModels.EditInput readEditInput(TenantQueryTarget target) {
        return TenantQueryTarget.require(target).readEditInput(this);
    }

    public TenantQueryModels.ConfigInput readConfigInput(TenantQueryTarget target) {
        return TenantQueryTarget.require(target).readConfigInput(this);
    }

    public TenantQueryModels.TenantConfiguration readConfiguration(TenantQueryTarget target) {
        return TenantQueryTarget.require(target).readConfiguration(this);
    }

    static ConfigurationFacts parseConfigurationFacts(String json) {
        var root = readRoot(json);
        return new ConfigurationFacts(readCapacity(root.get("maxUserCount")), readModules(root.get("modules")));
    }

    static JsonNode readRoot(String json) {
        if (json == null) throw sourceFailure();
        final JsonNode root;
        try { root = JSON.readTree(json); }
        catch (IOException | RuntimeException invalid) { throw sourceFailure(); }
        if (root == null || !root.isObject()) throw sourceFailure();
        return root;
    }

    private static SourceFact<ExactCapacity> readCapacity(JsonNode value) {
        if (value == null) return SourceFact.unknown(SourceReason.MISSING);
        if (!value.isTextual()) throw sourceFailure();
        try { return SourceFact.known(new ExactCapacity(value.textValue())); }
        catch (IllegalArgumentException invalid) { throw sourceFailure(); }
    }

    static SourceFact<ModuleConfiguration> readModules(JsonNode value) {
        if (value == null) return SourceFact.unknown(SourceReason.MISSING);
        if (!value.isObject()) throw sourceFailure();
        var modules = new EnumMap<ModuleCode, Boolean>(ModuleCode.class);
        boolean unrecognized = false;
        var fields = value.fields();
        while (fields.hasNext()) {
            var field = fields.next();
            final ModuleCode code;
            try { code = ModuleCode.valueOf(field.getKey()); }
            catch (IllegalArgumentException unknown) { unrecognized = true; continue; }
            if (!field.getValue().isBoolean()) throw sourceFailure();
            boolean enabled = field.getValue().booleanValue();
            if (!enabled && (code == ModuleCode.generalLedger || code == ModuleCode.auditLog
                || code == ModuleCode.auxiliary)) throw sourceFailure();
            modules.put(code, enabled);
        }
        if (modules.size() != ModuleCode.values().length) return SourceFact.unknown(SourceReason.INCOMPLETE);
        if (unrecognized) return SourceFact.unknown(SourceReason.UNRECOGNIZED);
        return SourceFact.known(new ModuleConfiguration(modules));
    }



    public TenantQueryModels.InitializationSummary readInitializationSummary(TenantQueryTarget target) {
        return TenantQueryTarget.require(target).readInitializationSummary(this);
    }

    public TenantQueryModels.AdministratorSummary readAdministrator(TenantQueryTarget target, TenantQueryModels.InitializationSummary summary) {
        return TenantQueryTarget.require(target).readAdministrator(this, summary);
    }

    TenantQueryModels.ParsedInitialization decodeInitializationRows(List<TenantQueryModels.InitializationRow> rows) {
        if (rows == null || rows.size() > TenantQueryModels.InitializationComponent.values().length) throw sourceFailure();
        var components = new EnumMap<TenantQueryModels.InitializationComponent, TenantQueryModels.ComponentSummary>(TenantQueryModels.InitializationComponent.class);
        var references = new EnumMap<TenantQueryModels.InitializationComponent, TenantQueryModels.ComponentReference>(TenantQueryModels.InitializationComponent.class);
        TenantQueryModels.AdministratorReference administrator = null;
        for (var row : rows) {
            if (row == null) throw sourceFailure();
            String operation = initializationIdentifier(row.operationId(), 64);
            long sequence = sourceLong(row.resultSeq(), false);
            final TenantQueryModels.InitializationComponent code;
            final TenantQueryModels.InitializationState state;
            try {
                code = TenantQueryModels.InitializationComponent.valueOf(initializationIdentifier(row.componentCode(), 48));
                state = TenantQueryModels.InitializationState.valueOf(sourceText(row.resultState(), false));
            } catch (IllegalArgumentException invalid) { throw sourceFailure(); }
            if (components.containsKey(code) || state == TenantQueryModels.InitializationState.UNKNOWN) throw sourceFailure();
            String version = sourceText(row.sourceVersion(), true);
            String count = null;
            TenantQueryModels.InitializationFailure failure = null;
            String executedAt = null;
            if (state == TenantQueryModels.InitializationState.SUCCEEDED) {
                if (version == null || row.failureCode() != null) throw sourceFailure();
                long number = sourceLong(row.objectCount(), true);
                if (code == TenantQueryModels.InitializationComponent.ADMIN_USER && number != 1
                    || code == TenantQueryModels.InitializationComponent.PRESET_ROLES && number != 5
                    || code == TenantQueryModels.InitializationComponent.SETTLEMENT_METHODS && number != 6) throw sourceFailure();
                count = Long.toString(number);
                executedAt = sourceTime(row.executedAt());
                if (code == TenantQueryModels.InitializationComponent.ADMIN_USER) {
                    String reference = sourceText(row.resultRef(), false);
                    if (!reference.matches("[1-9][0-9]*")) throw sourceFailure();
                    final long userId;
                    try { userId = Long.parseLong(reference); }
                    catch (NumberFormatException invalid) { throw sourceFailure(); }
                    administrator = new TenantQueryModels.AdministratorReference(operation, sequence, userId);
                } else if (row.resultRef() != null) throw sourceFailure();
            } else if (state == TenantQueryModels.InitializationState.FAILED) {
                if (row.objectCount() != null || row.resultRef() != null) throw sourceFailure();
                try { failure = TenantQueryModels.InitializationFailure.valueOf(sourceText(row.failureCode(), false)); }
                catch (IllegalArgumentException invalid) { throw sourceFailure(); }
                executedAt = sourceTime(row.executedAt());
            } else {
                if (version != null || row.objectCount() != null || row.resultRef() != null
                    || row.failureCode() != null || row.executedAt() != null) throw sourceFailure();
            }
            components.put(code, new TenantQueryModels.ComponentSummary(state, version, count, failure, executedAt));
            references.put(code, new TenantQueryModels.ComponentReference(operation, sequence));
        }
        // 基础就绪由共同项、科目、期间与基础报表共同判定。可选辅助维度与映射不参与聚合。
        var required = java.util.EnumSet.of(TenantQueryModels.InitializationComponent.ADMIN_USER,
            TenantQueryModels.InitializationComponent.PRESET_ROLES, TenantQueryModels.InitializationComponent.SETTLEMENT_METHODS,
            TenantQueryModels.InitializationComponent.ACCOUNTING_SUBJECTS, TenantQueryModels.InitializationComponent.SUBJECT_YEAR_VERSION,
            TenantQueryModels.InitializationComponent.ACCOUNTING_PERIODS, TenantQueryModels.InitializationComponent.REPORT_TEMPLATES,
            TenantQueryModels.InitializationComponent.REPORT_GENERATION_RULES);
        boolean incomplete = required.stream().anyMatch(code -> components.containsKey(code)
            && components.get(code).state() != TenantQueryModels.InitializationState.SUCCEEDED);
        boolean complete = required.stream().allMatch(code -> components.containsKey(code)
            && components.get(code).state() == TenantQueryModels.InitializationState.SUCCEEDED);
        SourceFact<Boolean> initialized = incomplete ? SourceFact.known(false) : complete ? SourceFact.known(true)
            : SourceFact.unknown(SourceReason.MISSING);
        for (var code : TenantQueryModels.InitializationComponent.values()) {
            components.putIfAbsent(code, new TenantQueryModels.ComponentSummary(TenantQueryModels.InitializationState.UNKNOWN, null, null, null, null));
        }
        return new TenantQueryModels.ParsedInitialization(initialized, java.util.Map.copyOf(components), java.util.Map.copyOf(references), administrator);
    }

    JsonNode decodeFrozenInitializationSources(List<String> rows) {
        if (rows == null || rows.size() != 1 || rows.getFirst() == null) throw sourceFailure();
        try {
            JsonNode source = JSON.readTree(rows.getFirst());
            if (source == null || !source.isObject()) throw sourceFailure();
            return source;
        } catch (IOException malformed) {
            throw sourceFailure();
        }
    }

    List<InitializationSourceVersion> initializationSourceVersions(InitializationSummary summary,
        InitializationComponent code, JsonNode sources) {
        var reference = summary.componentReference(code);
        var component = summary.components().get(code);
        // 只用当前组件原操作留存的同源快照。后续操作和平台新版本不能解释旧结果。
        if (reference == null || component.state() != TenantQueryModels.InitializationState.SUCCEEDED
            || !reference.operationId().equals(sources.path("operationId").textValue())) return null;
        JsonNode source = sources.path(code.name());
        if (!component.sourceVersion().equals(source.path("source_version").textValue())) return null;
        return displayPresetVersions(code, source, component);
    }

    private static List<InitializationSourceVersion> displayPresetVersions(InitializationComponent code, JsonNode source,
        TenantQueryModels.ComponentSummary component) {
        return switch (code) {
            case ASSET_CATEGORIES -> {
                var value = displaySource("ASSET_CATEGORY_PRESET", source, "template_code", "version_code");
                yield value == null ? null : List.of(value);
            }
            case REPORT_TEMPLATES -> displayFrozenReportVersions(source.path("source_versions"), component);
            case CARRY_FORWARD_RULES -> displayFrozenCarryForwardVersions(source.path("sources"), component);
            case VOUCHER_RULES -> displayAdoptedOrigins("ACCOUNTING_RULE_PRESET", source.path("sources"), component.objectCount());
            case VOUCHER_SUBJECT_MAPPINGS -> displayAdoptedOrigins("SUBJECT_MAPPING_PRESET", source.path("sources"), component.objectCount());
            case VOUCHER_AUXILIARY_MAPPINGS -> displayAdoptedOrigins("AUX_MAPPING_PRESET", source.path("sources"), component.objectCount());
            case BUSINESS_VOUCHER_TEMPLATES -> {
                var versions = displaySources("VOUCHER_MAPPING_PRESET", source.path("sources"), "template_code", "version_code");
                yield versions != null && Integer.toString(versions.size()).equals(component.objectCount()) ? versions : null;
            }
            default -> null;
        };
    }

    private static List<InitializationSourceVersion> displayFrozenReportVersions(JsonNode entries,
        TenantQueryModels.ComponentSummary component) {
        String prefix = "REPORT_TEMPLATES:";
        if (!entries.isArray() || !Integer.toString(entries.size()).equals(component.objectCount())
            || !component.sourceVersion().startsWith(prefix)) return null;
        try {
            var sources = new java.util.ArrayList<ReportInitializationPlan.Source>(entries.size());
            for (var entry : entries) {
                sources.add(new ReportInitializationPlan.Source(entry.path("template_code").textValue(),
                    entry.path("version_code").textValue(), entry.path("content_sha256").textValue(),
                    entry.path("copy_configuration_sha256").textValue()));
            }
            var plan = new ReportInitializationPlan(sources, component.sourceVersion().substring(prefix.length()));
            return plan.sources().stream().map(version ->
                new InitializationSourceVersion("SYSTEM_REPORT_TEMPLATE", version.templateCode(), version.versionCode())).toList();
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    private static List<InitializationSourceVersion> displayFrozenCarryForwardVersions(JsonNode entries,
        TenantQueryModels.ComponentSummary component) {
        if (!entries.isArray() || entries.isEmpty() || !Integer.toString(entries.size()).equals(component.objectCount())) return null;
        try {
            var sources = new java.util.ArrayList<TenantCreationPublishedPresets.Preset>(entries.size());
            for (var entry : entries) {
                if (!entry.isObject()) return null;
                sources.add(JSON.treeToValue(entry, TenantCreationPublishedPresets.Preset.class));
            }
            if (sources.stream().map(TenantCreationPublishedPresets.Preset::templateCode).distinct().count() != sources.size()
                || !TenantCreationPublishedPresets.carryForwardSourceVersion(sources).equals(component.sourceVersion())) return null;
            return displaySources("CARRY_FORWARD_PRESET", entries, "templateCode", "versionCode");
        } catch (IOException | IllegalArgumentException malformed) {
            return null;
        }
    }

    private static List<InitializationSourceVersion> displayAdoptedOrigins(String type, JsonNode copies, String count) {
        if (!copies.isArray() || !Integer.toString(copies.size()).equals(count)) return null;
        var result = new java.util.ArrayList<InitializationSourceVersion>();
        for (var copy : copies) {
            var origin = copy.path("origin");
            var version = displaySource(type, origin, "sourceCode", "sourceVersionCode");
            if (version == null || !type.equals(origin.path("sourceType").textValue())) return null;
            result.add(version);
        }
        return List.copyOf(result);
    }

    List<InitializationSourceVersion> manualReportSourceVersions(InitializationSummary summary, JsonNode sources,
        TenantQueryMapper mapper, TenantQueryTarget target) {
        var code = InitializationComponent.REPORT_TEMPLATES;
        var component = summary.components().get(code);
        var current = summary.componentReference(code);
        if (current == null || component.state() != TenantQueryModels.InitializationState.SUCCEEDED) return null;
        var locator = sources.path("manualReportRef");
        String seq = Long.toString(current.resultSeq());
        if (!current.operationId().equals(locator.path("operationId").textValue())
            || !seq.equals(locator.path("resultSeq").textValue())) return null;
        String actor = locator.path("actorId").textValue();
        String key = locator.path("requestKey").textValue();
        if (actor == null || !actor.matches("[1-9][0-9]{0,18}") || !TenantInitializationOperation.canonicalUuid(key)) return null;
        String path = "$.manualOperations.\"" + actor + "\".\"" + key + "\"";
        var original = decodeFrozenInitializationSources(mapper.selectManualReportSource(target, path));
        // 原回执、现行组件行和完整来源摘要一致时，才对外投影平台模板名及发布版号。
        if (!"SUCCEEDED".equals(original.path("status").textValue())
            || !current.operationId().equals(original.path("operationId").textValue())
            || !seq.equals(original.path("resultSeq").textValue()) || !original.path("reportSource").isObject()) return null;
        try {
            var plan = JSON.treeToValue(original.path("reportSource"), ReportInitializationPlan.class);
            if (!(code.name() + ":" + plan.sha256()).equals(component.sourceVersion())
                || !Integer.toString(plan.sources().size()).equals(component.objectCount())) return null;
            return plan.sources().stream().map(source ->
                new InitializationSourceVersion("SYSTEM_REPORT_TEMPLATE", source.templateCode(), source.versionCode())).toList();
        } catch (IOException malformed) {
            return null;
        }
    }

    List<InitializationSourceVersion> manualPresetSourceVersions(InitializationSummary summary, JsonNode sources,
        TenantQueryMapper mapper, TenantQueryTarget target, InitializationComponent code) {
        String locator = switch (code) {
            case ASSET_CATEGORIES -> "manualAssetRef";
            case CARRY_FORWARD_RULES -> "manualCarryRef";
            case VOUCHER_RULES -> "manualVoucherRuleRef";
            case BUSINESS_VOUCHER_TEMPLATES -> "manualBusinessVoucherRef";
            case VOUCHER_SUBJECT_MAPPINGS -> "manualSubjectMappingRef";
            case VOUCHER_AUXILIARY_MAPPINGS -> "manualAuxiliaryMappingRef";
            default -> throw sourceFailure();
        };
        var component = summary.components().get(code);
        if (component.state() != TenantQueryModels.InitializationState.SUCCEEDED) return null;
        var original = TenantInitializationFailure.reference(sources.path(locator), summary.componentReference(code));
        if (original == null) return null;
        var receipt = decodeFrozenInitializationSources(mapper.selectManualComponentSource(target, original.receiptPath(), code));
        var source = receipt.path("componentSource");
        // 只以与当前组件实际结果一致的原回执解释当时采用的版本。
        if (!"SUCCEEDED".equals(receipt.path("status").textValue())
            || !original.operationId().equals(receipt.path("operationId").textValue())
            || !Long.toString(original.resultSeq()).equals(receipt.path("resultSeq").textValue())
            || !component.sourceVersion().equals(source.path("source_version").textValue())) return null;
        return displayPresetVersions(code, source, component);
    }

    private static List<InitializationSourceVersion> displaySources(String type, JsonNode entries,
        String codeField, String versionField) {
        if (!entries.isArray() || entries.isEmpty()) return null;
        var result = new java.util.ArrayList<InitializationSourceVersion>(entries.size());
        for (var entry : entries) {
            var value = displaySource(type, entry, codeField, versionField);
            if (value == null) return null;
            result.add(value);
        }
        return List.copyOf(result);
    }

    private static InitializationSourceVersion displaySource(String type, JsonNode value, String codeField,
        String versionField) {
        String code = value.path(codeField).textValue();
        String version = value.path(versionField).textValue();
        return publicVersionCode(code) && publicVersionCode(version) ? new InitializationSourceVersion(type, code, version) : null;
    }

    private static boolean publicVersionCode(String value) {
        return value != null && value.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,95}")
            && !value.matches("[A-Fa-f0-9]{64}");
    }

    TenantQueryModels.AdministratorSummary decodeAdministratorRows(List<TenantQueryModels.AdministratorRow> rows, long expectedUserId) {
        if (rows == null || rows.size() != 1 || rows.getFirst() == null) throw sourceFailure();
        var row = rows.getFirst();
        if (!sourceCountIsOne(row.memberCount()) || !sourceCountIsOne(row.userCount())
            || !sourceCountIsOne(row.identityCount()) || sourceLong(row.memberId(), false) != expectedUserId
            || sourceLong(row.userId(), false) != expectedUserId || sourceLong(row.identityId(), false) != expectedUserId) throw sourceFailure();
        int enabled = sourceFlag(row.enabled()), deleted = sourceFlag(row.deleted());
        if (sourceFlag(row.memberEnabled()) != enabled || sourceFlag(row.memberDeleted()) != deleted) throw sourceFailure();
        if (!(row.username() instanceof byte[] username) || !(row.memberUsername() instanceof byte[] alias)
            || username.length == 0 || username.length > 256 || !java.util.Arrays.equals(username, alias)) throw sourceFailure();
        final String decoded;
        try { decoded = java.nio.charset.StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(username)).toString(); }
        catch (java.nio.charset.CharacterCodingException invalid) { throw sourceFailure(); }
        String name = row.realName() == null ? null : sourceName(row.realName());
        if (deleted == 1) return new TenantQueryModels.AdministratorSummary(TenantQueryModels.AdministratorState.REMOVED, null, null);
        return new TenantQueryModels.AdministratorSummary(TenantQueryModels.AdministratorState.KNOWN,
            new TenantQueryModels.AdministratorProfile(decoded, name), null);
    }

    private static String initializationIdentifier(Object value, int characterLimit) {
        if (!(value instanceof byte[] bytes) || bytes.length == 0 || bytes.length > characterLimit * 4) throw sourceFailure();
        final String text;
        try {
            text = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes.clone())).toString();
        } catch (java.nio.charset.CharacterCodingException invalid) { throw sourceFailure(); }
        if (text.isBlank() || text.codePointCount(0, text.length()) > characterLimit) throw sourceFailure();
        return text;
    }

    private static String sourceText(Object value, boolean nullable) {
        if (value == null && nullable) return null;
        if (!(value instanceof String text) || text.isBlank()
            || !java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(text)) throw sourceFailure();
        return text;
    }

    private static String sourceName(Object value) {
        if (!(value instanceof String text) || !java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(text)) throw sourceFailure();
        return text;
    }

    private static long sourceLong(Object value, boolean allowZero) {
        if (!(value instanceof Long number) || number < (allowZero ? 0 : 1)) throw sourceFailure();
        return number;
    }

    private static boolean sourceCountIsOne(Object value) {
        return Long.valueOf(1).equals(value) || BigInteger.ONE.equals(value);
    }

    private static int sourceFlag(Object value) {
        if (value instanceof Boolean flag) return flag ? 1 : 0;
        if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
            long flag = ((Number) value).longValue();
            if (flag == 0 || flag == 1) return (int) flag;
        }
        throw sourceFailure();
    }

    private static String sourceTime(Object value) {
        java.time.LocalDateTime time;
        if (value instanceof java.time.LocalDateTime local) time = local;
        else if (value instanceof java.sql.Timestamp timestamp) time = timestamp.toLocalDateTime();
        else throw sourceFailure();
        if (time.getNano() % 1000 != 0) throw sourceFailure();
        return time.atOffset(ZoneOffset.ofHours(8)).toString();
    }

    TenantConfiguration decodeConfigurationRows(List<ConfigurationRow> rows) {
        if (rows == null || rows.size() > 1) throw sourceFailure();
        if (rows.isEmpty()) return TenantConfiguration.unknown(SourceReason.MISSING);
        var row = rows.getFirst();
        if (row == null || !Long.valueOf(1).equals(row.id()) || !"1".equals(row.schemaVersion())) throw sourceFailure();
        var root = readRoot(row.configJson());
        var capacity = readCapacity(root.get("maxUserCount"));
        var modules = readModules(root.get("modules"));
        var parameters = readParameters(root.get("systemParameters"));
        var enabledAt = readEnabledAt(root.get("moduleEnabledAt"), modules);
        return TenantConfiguration.known(new ConfigurationValues(
            readEnum(row.accountingStandard(), AccountingStandard.class),
            readEnum(row.carryForwardMethod(), CarryForwardMethod.class), capacity, modules, parameters,
            enabledAt, readRevision(root.get("config_revision"))));
    }

    TenantQueryModels.EditInput decodeEditInputRows(List<ConfigurationRow> rows, TenantQueryModels.DirectorySnapshot directory) {
        var configuration = decodeConfigurationRows(rows);
        if (configuration.state() == SourceState.UNKNOWN) return new TenantQueryModels.EditInput(directory.tenantCode(), directory.tenantName(), directory.shortName(),
            TenantQueryModels.InputFact.unknown(), TenantQueryModels.InputFact.unknown(), TenantQueryModels.InputFact.unknown());
        var values = configuration.value();
        var capacity = values.maxUserCount().state() == SourceState.KNOWN
            ? TenantQueryModels.InputFact.known(values.maxUserCount().value().value()) : TenantQueryModels.InputFact.<String>unknown();
        var root = readRoot(rows.getFirst().configJson());
        var rawRemark = root.get("remark");
        TenantQueryModels.InputFact<String> remark;
        if (rawRemark == null) remark = TenantQueryModels.InputFact.unknown();
        else if (rawRemark.isNull()) remark = TenantQueryModels.InputFact.known(null);
        else if (rawRemark.isTextual()) {
            if (!java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(rawRemark.textValue())) throw sourceFailure();
            remark = TenantQueryModels.InputFact.known(rawRemark.textValue());
        } else throw sourceFailure();
        return new TenantQueryModels.EditInput(directory.tenantCode(), directory.tenantName(), directory.shortName(), capacity,
            TenantQueryModels.InputFact.from(values.configRevision()), remark);
    }

    TenantQueryModels.ConfigInput decodeConfigInputRows(List<ConfigurationRow> rows) {
        var configuration = decodeConfigurationRows(rows);
        if (configuration.state() == SourceState.UNKNOWN) return new TenantQueryModels.ConfigInput(TenantQueryModels.InputFact.unknown(),
            TenantQueryModels.InputFact.unknown(), new TenantQueryModels.ConfigInputParameters(TenantQueryModels.InputFact.unknown(),
                TenantQueryModels.InputFact.unknown(), TenantQueryModels.InputFact.unknown(), TenantQueryModels.InputFact.unknown()));
        var values = configuration.value();
        var modules = values.modules().state() == SourceState.KNOWN
            ? TenantQueryModels.InputFact.known(values.modules().value().modules())
            : TenantQueryModels.InputFact.<java.util.Map<ModuleCode, Boolean>>unknown();
        var parameters = values.systemParameters();
        return new TenantQueryModels.ConfigInput(TenantQueryModels.InputFact.from(values.configRevision()), modules,
            new TenantQueryModels.ConfigInputParameters(TenantQueryModels.InputFact.from(parameters.allowSameAuditor()),
                TenantQueryModels.InputFact.from(parameters.maxVoucherLine()), TenantQueryModels.InputFact.from(parameters.defaultDeprMethod()),
                TenantQueryModels.InputFact.from(parameters.defaultResidualRate())));
    }

    private static <T extends Enum<T>> SourceFact<T> readEnum(String value, Class<T> type) {
        if (value == null) return SourceFact.unknown(SourceReason.MISSING);
        try { return SourceFact.known(Enum.valueOf(type, value)); }
        catch (IllegalArgumentException invalid) { return SourceFact.unknown(SourceReason.UNRECOGNIZED); }
    }

    static SourceFact<String> readRevision(JsonNode value) {
        if (value == null) return SourceFact.unknown(SourceReason.MISSING);
        if (!value.isTextual() || !value.textValue().matches("[1-9][0-9]*")) {
            return SourceFact.unknown(SourceReason.UNRECOGNIZED);
        }
        return SourceFact.known(value.textValue());
    }

    static SystemParameters readParameters(JsonNode value) {
        if (value != null && !value.isObject()) throw sourceFailure();
        JsonNode auditor = value == null ? null : value.get("ALLOW_SAME_AUDITOR");
        SourceFact<Integer> sameAuditor = SourceFact.unknown(SourceReason.MISSING);
        if (auditor != null) {
            if (!auditor.isIntegralNumber() || !(BigInteger.ZERO.equals(auditor.bigIntegerValue())
                || BigInteger.ONE.equals(auditor.bigIntegerValue()))) throw sourceFailure();
            sameAuditor = SourceFact.known(auditor.intValue());
        }
        var maxLine = readParameterText(value, "MAX_VOUCHER_LINE");
        if (maxLine != null && (!maxLine.matches("[1-9][0-9]*") || "1".equals(maxLine))) throw sourceFailure();
        var method = readParameterText(value, "DEFAULT_DEPR_METHOD");
        if (method != null && !Set.of("平均年限法", "工作量法", "双倍余额递减法", "年数总和法").contains(method)) throw sourceFailure();
        var rate = readParameterText(value, "DEFAULT_RESIDUAL_RATE");
        if (rate != null && (!rate.matches("(0|[1-9][0-9]*)(\\.[0-9]*[1-9])?")
            || new BigDecimal(rate).compareTo(BigDecimal.valueOf(100)) > 0)) throw sourceFailure();
        return new SystemParameters(sameAuditor, optionalText(maxLine), optionalText(method), optionalText(rate));
    }

    private static String readParameterText(JsonNode parameters, String key) {
        var value = parameters == null ? null : parameters.get(key);
        if (value == null) return null;
        if (!value.isTextual()) throw sourceFailure();
        return value.textValue();
    }

    private static SourceFact<String> optionalText(String value) {
        return value == null ? SourceFact.unknown(SourceReason.MISSING) : SourceFact.known(value);
    }

    private static SourceFact<ModuleEnablement> readEnabledAt(JsonNode value, SourceFact<ModuleConfiguration> modules) {
        if (value == null) return SourceFact.unknown(SourceReason.MISSING);
        if (!value.isObject()) throw sourceFailure();
        var times = new EnumMap<ModuleCode, SourceFact<String>>(ModuleCode.class);
        boolean unrecognized = false;
        var fields = value.fields();
        while (fields.hasNext()) {
            var field = fields.next();
            final ModuleCode code;
            try { code = ModuleCode.valueOf(field.getKey()); }
            catch (IllegalArgumentException unknown) { unrecognized = true; continue; }
            var time = field.getValue();
            if (!time.isTextual() || !time.textValue().endsWith("+08:00")) throw sourceFailure();
            try {
                if (!OffsetDateTime.parse(time.textValue()).getOffset().equals(ZoneOffset.ofHours(8))) throw sourceFailure();
            } catch (java.time.DateTimeException invalid) { throw sourceFailure(); }
            times.put(code, SourceFact.known(time.textValue()));
        }
        if (unrecognized) return SourceFact.unknown(SourceReason.UNRECOGNIZED);
        if (modules.state() != SourceState.KNOWN) return SourceFact.unknown(SourceReason.INCOMPLETE);
        var current = new EnumMap<ModuleCode, SourceFact<String>>(ModuleCode.class);
        modules.value().modules().forEach((code, enabled) -> {
            if (enabled) current.put(code, times.getOrDefault(code, SourceFact.unknown(SourceReason.MISSING)));
        });
        return SourceFact.known(new ModuleEnablement(current));
    }

    private static BusinessException sourceFailure() {
        return new BusinessException(1090, "企业查询来源暂不可核，请稍后重试", HttpStatus.SERVICE_UNAVAILABLE);
    }
}
