package com.fms.period;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.auth.PlatformIdentityAuthorizationReader;
import com.fms.auth.PlatformIdentityAuthorizationReader.PlatformManagementActor;
import com.fms.common.exception.BusinessException;
import com.fms.period.CarryForwardPresetMapper.Main;
import com.fms.period.CarryForwardPresetMapper.Version;
import com.fms.tenant.AccountingStandard;
import com.fms.voucher.AccountingRulePresetSources;
import com.fms.voucher.AccountingRulePresetSources.CarryForwardBinding;
import com.fms.voucher.AccountingRulePresetSources.CarryForwardSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import javax.sql.DataSource;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class CarryForwardPresetService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String RECORD_TYPE = "CARRY_FORWARD_PRESET";
    private static final Set<String> DEFINITION_FIELDS = Set.of("ruleType", "accountingStandard", "sourceAccount",
        "targetAccount", "direction", "frequency");
    private static final Set<String> LINKED_DEFINITION_FIELDS = Set.of("ruleType", "accountingStandard", "sourceAccount",
        "targetAccount", "direction", "frequency", "accountingRuleSource");
    private final PlatformIdentityAuthorizationReader identities;
    private final SqlSessionTemplate sessions;
    private final DataSource primary;
    private final AccountingRulePresetSources ruleSources;

    public CarryForwardPresetService(PlatformIdentityAuthorizationReader identities, SqlSessionTemplate sessions,
                                     DataSource primary, AccountingRulePresetSources ruleSources) {
        this.identities = identities;
        this.sessions = sessions;
        this.primary = primary;
        this.ruleSources = ruleSources;
    }

    public record AccountingRuleSource(String presetId, String versionNo) { }

    public record Definition(String ruleType, AccountingStandard accountingStandard, String sourceAccount,
                             String targetAccount, String direction, String frequency,
                             @JsonInclude(JsonInclude.Include.NON_NULL) AccountingRuleSource accountingRuleSource) {}
    public record Preset(String presetId, String templateCode, String sourceVersionNo, String sourceRevision,
                         String versionCode, Definition definition) {}
    public record AdoptionSource(Preset preset, CarryForwardSource ruleSource) {}
    public record Detail(String presetId, String templateCode, String currentVersionNo, String revision,
                         boolean enabled, String sourceVersionNo, String versionRevision,
                         String versionCode, Definition definition) {}
    public record Publication(String presetId, String sourceVersionNo, String revision) {}
    public record Availability(String revision, boolean enabled) {}

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Detail get(String code, String sourceVersionNo) {
        var mapper = mapper();
        identities.requireCurrentVoucherPresetActor();
        Main main = requireExisting(mapper.readByCode(codeBytes(code)));
        Long current = currentVersion(main.pointer());
        Long selected = sourceVersionNo == null ? current : Long.valueOf(positiveId(sourceVersionNo, "sourceVersionNo"));
        String currentText = current == null ? null : current.toString();
        if (selected == null) {
            return new Detail(main.id().toString(), code, currentText, main.revision().toString(), main.enabled() == 1,
                null, null, null, null);
        }
        Version version = mapper.version(main.id(), main.code(), selected);
        if (version == null && !Objects.equals(selected, current)) throw missing();
        Definition definition = storedDefinition(main.id(), code, main.revision(), selected, version);
        return new Detail(main.id().toString(), code, currentText, main.revision().toString(), main.enabled() == 1,
            selected.toString(), version.revision().toString(), version.versionCode(), definition);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Publication publish(String code, byte[] body) {
        var mapper = mapper();
        var actor = identities.requireCurrentVoucherPresetActor();
        byte[] encodedCode = codeBytes(code);
        JsonNode request = readRequest(body, Set.of("requestKey", "expectedRevision", "versionCode", "definition"));
        String key = textField(request, "requestKey");
        if (!validRequestKey(key)) throw new IllegalArgumentException("结转模板发布请求键无效");
        JsonNode observed = request.get("expectedRevision");
        Long expected = observed.isNull() ? null : positiveId(observed.textValue(), "expectedRevision");
        String versionCode = textField(request, "versionCode");
        if (!validVersionCode(versionCode)) throw new IllegalArgumentException("结转模板版本标记无效");
        Definition definition = readDefinition(request.get("definition"));
        String digest = publishDigest(code, expected, versionCode, definition);

        Main main = mapper.lockByCode(encodedCode);
        boolean created = false;
        if (main == null) {
            if (expected != null) throw stale();
            requireInitialMapping(definition);
            long id = allocateId(mapper);
            mapper.createOrLockMain(id, encodedCode);
            main = mapper.lockByCode(encodedCode);
            if (main == null) throw unavailable();
            created = main.id() != null && main.id() == id;
        }
        validateMain(main);
        Publication replay = replay(mapper, main, actor, key, digest);
        if (replay != null) return replay;
        if (!created && !Objects.equals(main.revision(), expected)) throw stale();

        Long previousVersion = created ? null : currentVersion(main.pointer());
        if (previousVersion != null) {
            var previous = mapper.version(main.id(), encodedCode, previousVersion);
            var previousDefinition = storedDefinition(main.id(), code, main.revision(), previousVersion, previous);
            if (versionCode.equals(previous.versionCode()) && definition.equals(previousDefinition)) {
                throw conflict("正文及版本标记无变化，未发布新版本");
            }
        } else if (!created) {
            requireInitialMapping(definition);
        }
        // 旧发布请求仍可按原收据读回。首次发布必须在同一事务验证其07依赖。
        requireRuleSource(definition);
        long nextVersion = previousVersion == null ? 1 : increment(previousVersion);
        long revision = created ? 1 : increment(main.revision());
        var result = new Publication(main.id().toString(), Long.toString(nextVersion), Long.toString(revision));
        var content = JSON.createObjectNode();
        content.set("definition", JSON.valueToTree(definition));
        content.putObject("publication").put("actorId", actor.userId().toString())
            .put("requestKey", key).put("requestSha256", digest).set("result", JSON.valueToTree(result));
        if (mapper.append(main.id(), encodedCode, nextVersion, versionCode, revision, content.toString()) != 1) {
            throw unavailable();
        }
        if (!created && mapper.pointToVersion(main.id(), main.revision(), revision,
            JSON.createObjectNode().put("currentVersionNo", result.sourceVersionNo()).toString()) != 1) {
            throw unavailable();
        }
        boolean enabled = main.enabled() == 1;
        audit(mapper, actor, main, "发布平台结转模板",
            created ? "{}" : auditState(main, previousVersion, main.revision(), enabled),
            auditState(main, nextVersion, revision, enabled));
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Availability setAvailability(String code, byte[] body) {
        var mapper = mapper();
        var actor = identities.requireCurrentVoucherPresetActor();
        JsonNode request = readRequest(body, Set.of("expectedRevision", "enabled"));
        long expected = positiveId(request.get("expectedRevision").textValue(), "expectedRevision");
        if (!request.get("enabled").isBoolean()) throw new IllegalArgumentException("须提交结转模板启用状态");
        boolean enabled = request.get("enabled").booleanValue();
        Main main = requireExisting(mapper.lockByCode(codeBytes(code)));
        if (main.revision() != expected) throw stale();
        Long current = currentVersion(main.pointer());
        if (enabled == (main.enabled() == 1)) return new Availability(main.revision().toString(), enabled);
        if (enabled) {
            if (current == null) throw conflict("结转模板尚无正式发布版本");
            var definition = storedDefinition(main.id(), code, main.revision(), current, mapper.version(main.id(), main.code(), current));
            requireRuleSource(definition);
        }
        long revision = increment(expected);
        if (mapper.setEnabled(main.id(), expected, revision, enabled) != 1) throw unavailable();
        audit(mapper, actor, main, "修改平台结转模板启停", auditState(main, current, expected, !enabled),
            auditState(main, current, revision, enabled));
        return new Availability(Long.toString(revision), enabled);
    }

    /** 调用方已核查看权及企业或初始化上下文，本方法只读取可信平台正文。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<Preset> getAdoptable(AccountingStandard standard) {
        List<Preset> presets = new ArrayList<>();
        for (var row : mapper().selectable()) {
            Long number = currentVersion(row.pointer());
            if (number == null) continue;
            if (row.id() == null || row.id() <= 0 || row.revision() == null || row.revision() <= 0) throw unavailable();
            Version version = new Version(row.versionNo(), row.versionRevision(), row.versionCode(), row.content());
            var selected = preset(row.id(), row.code(), row.revision(), number, version);
            var definition = selected.definition();
            var reference = definition.accountingRuleSource();
            if (definition.accountingStandard() == standard && reference != null
                && ruleSources.canSelectCarryForward(positiveId(reference.presetId(), "presetId"),
                    positiveId(reference.versionNo(), "versionNo"), ruleBinding(definition))) presets.add(selected);
        }
        return List.copyOf(presets);
    }

    /** 01预留按方案编码取得可采用版及其实际07来源，供最终事务逐项复核。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public AdoptionSource currentForAdoption(String templateCode) {
        var mapper = mapper();
        byte[] code = codeBytes(templateCode);
        Main main = mapper.readByCode(code);
        if (main == null) throw invalidSelection();
        validateMain(main);
        if (!Arrays.equals(code, main.code())) throw unavailable();
        Long number = currentVersion(main.pointer());
        if (main.enabled() != 1 || number == null) throw invalidSelection();
        var selected = preset(main.id(), main.code(), main.revision(), number, mapper.version(main.id(), main.code(), number));
        return new AdoptionSource(selected, requireRuleSource(selected.definition()));
    }

    /** 同一企业主事务已核权限和企业锚点后，锁所选平台主档，再由调用方校验目标。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public Preset lockForAdoption(long presetId, long sourceVersionNo, long expectedSourceRevision) {
        return lockAdoptionSource(presetId, sourceVersionNo, expectedSourceRevision).preset();
    }

    /** 返回这一次锁定的具体07规则、映射与凭证模板来源，后续采用不得另读平台默认值。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public AdoptionSource lockAdoptionSource(long presetId, long sourceVersionNo, long expectedSourceRevision) {
        if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw unavailable();
        if (presetId <= 0 || sourceVersionNo <= 0 || expectedSourceRevision <= 0) {
            throw new IllegalArgumentException("采用须指定正整数模板、版本和来源修订");
        }
        var mapper = mapper();
        Main main = mapper.lockForAdoption(presetId);
        if (main == null) throw invalidSelection();
        validateMain(main);
        if (main.id() != presetId || main.enabled() != 1 || main.revision() != expectedSourceRevision
            || !Objects.equals(currentVersion(main.pointer()), sourceVersionNo)) throw invalidSelection();
        var selected = preset(main.id(), main.code(), main.revision(), sourceVersionNo,
            mapper.version(main.id(), main.code(), sourceVersionNo));
        return new AdoptionSource(selected, requireRuleSource(selected.definition()));
    }

    private CarryForwardSource requireRuleSource(Definition definition) {
        var source = definition.accountingRuleSource();
        if (source == null) throw conflict("结转模板缺少确切07平台会计规则版本，请重新发布");
        return ruleSources.lockCarryForward(positiveId(source.presetId(), "presetId"), positiveId(source.versionNo(), "versionNo"),
            ruleBinding(definition));
    }

    private static CarryForwardBinding ruleBinding(Definition definition) {
        return new CarryForwardBinding(definition.accountingStandard(), definition.ruleType(), definition.sourceAccount(),
            definition.targetAccount(), definition.direction());
    }

    private static Preset preset(long id, byte[] code, long revision, long number, Version version) {
        String templateCode = decodeCode(code);
        Definition definition = storedDefinition(id, templateCode, revision, number, version);
        return new Preset(Long.toString(id), templateCode, Long.toString(number), Long.toString(revision),
            version.versionCode(), definition);
    }

    private static Publication replay(CarryForwardPresetMapper mapper, Main main, PlatformManagementActor actor,
                                      String key, String digest) {
        var matches = mapper.published(main.id(), main.code(), actor.userId().toString(), key);
        if (matches.isEmpty()) return null;
        if (matches.size() != 1) throw unavailable();
        Version original = matches.getFirst();
        if (original.versionNo() == null) throw unavailable();
        storedDefinition(main.id(), decodeCode(main.code()), main.revision(), original.versionNo(), original);
        JsonNode receipt = storedObject(original.content()).get("publication");
        if (!actor.userId().toString().equals(receipt.get("actorId").textValue())
            || !key.equals(receipt.get("requestKey").textValue())) throw unavailable();
        if (!digest.equals(receipt.get("requestSha256").textValue())) throw conflict("该发布请求标识已用于不同输入");
        return new Publication(main.id().toString(), original.versionNo().toString(), original.revision().toString());
    }

    private static String publishDigest(String code, Long expected, String versionCode, Definition definition) {
        var canonical = JSON.createObjectNode().put("recordType", RECORD_TYPE).put("action", "PUBLISH").put("templateCode", code);
        if (expected == null) canonical.putNull("expectedRevision");
        else canonical.put("expectedRevision", expected.toString());
        canonical.put("versionCode", versionCode).set("definition", JSON.valueToTree(definition));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(canonical)));
        } catch (NoSuchAlgorithmException | JsonProcessingException failure) {
            throw new IllegalStateException("无法核对平台结转模板发布输入", failure);
        }
    }

    private static Definition storedDefinition(long id, String code, long mainRevision, long number, Version version) {
        if (number <= 0 || version == null || version.versionNo() == null || version.versionNo() != number
            || version.revision() == null || version.revision() < number || version.revision() > mainRevision
            || !validVersionCode(version.versionCode())) throw unavailable();
        JsonNode content = storedObject(version.content());
        JsonNode receipt = content.path("publication");
        var result = new Publication(Long.toString(id), Long.toString(number), version.revision().toString());
        try {
            positiveId(receipt.path("actorId").textValue(), "actorId");
            String digest = receipt.path("requestSha256").textValue();
            Definition definition = readDefinition(content.get("definition"));
            if (number == 1) requireInitialMapping(definition);
            Long previousRevision = version.revision() == 1 ? null : version.revision() - 1;
            if (!validRequestKey(receipt.path("requestKey").textValue())
                || !publishDigest(code, previousRevision, version.versionCode(), definition).equals(digest)
                || !JSON.valueToTree(result).equals(receipt.get("result"))) throw unavailable();
            return definition;
        } catch (IllegalArgumentException invalid) {
            throw unavailable();
        }
    }

    private static Definition readDefinition(JsonNode value) {
        requireFields(value, value != null && value.has("accountingRuleSource") ? LINKED_DEFINITION_FIELDS : DEFINITION_FIELDS);
        String ruleType = textField(value, "ruleType");
        AccountingStandard standard = switch (textField(value, "accountingStandard")) {
            case "enterprise" -> AccountingStandard.enterprise;
            case "small" -> AccountingStandard.small;
            default -> throw new IllegalArgumentException("结转模板会计准则无效");
        };
        String source = textField(value, "sourceAccount");
        String target = textField(value, "targetAccount");
        String direction = textField(value, "direction");
        String frequency = textField(value, "frequency");
        boolean supportedSource = switch (ruleType) {
            case "income", "expense" -> "6".equals(source);
            case "profit" -> subjectCode(source) && !source.equals(target);
            default -> false;
        };
        if (!supportedSource || !subjectCode(target) || !Set.of("借转贷", "贷转借").contains(direction)
            || !Set.of("每月", "仅12月").contains(frequency)) {
            throw new IllegalArgumentException("结转模板的规则类型、科目、方向或频次无效");
        }
        AccountingRuleSource reference = null;
        if (value.has("accountingRuleSource")) {
            JsonNode linked = value.path("accountingRuleSource");
            requireFields(linked, Set.of("presetId", "versionNo"));
            reference = new AccountingRuleSource(
                Long.toString(positiveId(linked.path("presetId").textValue(), "presetId")),
                Long.toString(positiveId(linked.path("versionNo").textValue(), "versionNo")));
        }
        return new Definition(ruleType, standard, source, target, direction, frequency, reference);
    }

    private static void requireInitialMapping(Definition definition) {
        String profit = definition.accountingStandard() == AccountingStandard.small ? "3103" : "4103";
        boolean distribute = "profit".equals(definition.ruleType());
        String initialDirection = "expense".equals(definition.ruleType()) ? "贷转借" : "借转贷";
        if ((distribute && !profit.equals(definition.sourceAccount()))
            || (!distribute && !profit.equals(definition.targetAccount()))
            || !initialDirection.equals(definition.direction())
            || !(distribute ? "仅12月" : "每月").equals(definition.frequency())) {
            throw new IllegalArgumentException("首版结转模板须符合所选准则的正式结转映射");
        }
    }

    private static boolean subjectCode(String code) {
        return code.matches("[0-9]{4}(?:[0-9]{2}){0,3}");
    }

    private static Main requireExisting(Main main) {
        if (main == null) throw missing();
        validateMain(main);
        return main;
    }

    private static void validateMain(Main main) {
        if (main.id() == null || main.id() <= 0 || main.revision() == null || main.revision() <= 0
            || main.enabled() == null || main.enabled() != 0 && main.enabled() != 1) throw unavailable();
        decodeCode(main.code());
    }

    private static Long currentVersion(String content) {
        JsonNode pointer = storedObject(content).get("currentVersionNo");
        if (pointer != null && pointer.isNull()) return null;
        try {
            return positiveId(pointer == null ? null : pointer.textValue(), "currentVersionNo");
        } catch (IllegalArgumentException invalid) {
            throw unavailable();
        }
    }

    private static JsonNode storedObject(String content) {
        if (content == null) throw unavailable();
        try {
            JsonNode value = JSON.readTree(content);
            if (value == null || !value.isObject()) throw unavailable();
            return value;
        } catch (JsonProcessingException malformed) {
            throw unavailable();
        }
    }

    static JsonNode readRequest(byte[] bytes, Set<String> fields) {
        try {
            JsonNode value = JSON.readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(bytes);
            requireFields(value, fields);
            return value;
        } catch (IOException malformed) {
            throw new IllegalArgumentException("结转模板请求须为有效 JSON");
        }
    }

    private static void requireFields(JsonNode value, Set<String> fields) {
        if (value == null || !value.isObject() || value.size() != fields.size() || !fields.stream().allMatch(value::has)) {
            throw new IllegalArgumentException("结转模板字段不完整或包含额外字段");
        }
    }

    private static String textField(JsonNode node, String name) {
        String value = node.path(name).textValue();
        if (value == null || value.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
            throw new IllegalArgumentException(name + "须为非空文本");
        }
        return value;
    }

    static long positiveId(String text, String field) {
        if (text != null && text.matches("[1-9][0-9]{0,18}")) {
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException ignored) {
                // 超出数据库正整数标识范围。
            }
        }
        throw new IllegalArgumentException(field + "须为有效的正整数十进制字符串");
    }

    private static byte[] codeBytes(String code) {
        if (code == null || code.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(code)) {
            throw new IllegalArgumentException("平台结转模板编码无效");
        }
        byte[] bytes = code.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 256) throw new IllegalArgumentException("平台结转模板编码过长");
        return bytes;
    }

    private static String decodeCode(byte[] bytes) {
        if (bytes == null) throw unavailable();
        String code = new String(bytes, StandardCharsets.UTF_8);
        if (code.isBlank() || bytes.length > 256 || !Arrays.equals(bytes, code.getBytes(StandardCharsets.UTF_8))) throw unavailable();
        return code;
    }

    private static boolean validVersionCode(String value) {
        return value != null && !value.isBlank() && value.codePointCount(0, value.length()) <= 64
            && StandardCharsets.UTF_8.newEncoder().canEncode(value);
    }

    private static boolean validRequestKey(String key) {
        return key != null && key.matches("[A-Za-z0-9._:-]{1,128}");
    }

    private static long increment(long number) {
        if (number == Long.MAX_VALUE) throw unavailable();
        return number + 1;
    }

    private static long allocateId(CarryForwardPresetMapper mapper) {
        var id = mapper.allocateId();
        if (id == null || id.signum() <= 0 || id.bitLength() > 63) throw unavailable();
        return id.longValueExact();
    }

    private static String auditState(Main main, Long version, long revision, boolean enabled) {
        var state = JSON.createObjectNode().put("owner", "PLATFORM").put("recordType", RECORD_TYPE)
            .put("presetId", main.id().toString()).put("templateCode", decodeCode(main.code()))
            .put("revision", Long.toString(revision)).put("enabled", enabled);
        if (version == null) state.putNull("sourceVersionNo");
        else state.put("sourceVersionNo", version.toString());
        return state.toString();
    }

    private static void audit(CarryForwardPresetMapper mapper, PlatformManagementActor actor, Main main,
                              String action, String before, String after) {
        if (!List.of(1).equals(mapper.lockAuditGuard())) throw unavailable();
        var event = new CarryForwardPresetMapper.Audit(allocateId(mapper), actor.userId(),
            actor.username().getBytes(StandardCharsets.UTF_8), actor.realName(), actor.clientIp(), action,
            main.code(), before, after);
        if (mapper.audit(event) != 1) throw unavailable();
    }

    private CarryForwardPresetMapper mapper() {
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !(TransactionSynchronizationManager.getResource(primary) instanceof ConnectionHolder holder)
            || environment == null || environment.getDataSource() != primary
            || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)
            || sessions.getExecutorType() != ExecutorType.SIMPLE || sessions.getConnection() != holder.getConnection()) throw unavailable();
        return sessions.getMapper(CarryForwardPresetMapper.class);
    }

    private static BusinessException missing() {
        return new BusinessException(HttpStatus.NOT_FOUND.value(), "未找到平台结转模板或所选版本", HttpStatus.NOT_FOUND);
    }

    private static BusinessException stale() {
        return conflict("平台结转模板的修订已变化，请重新读取");
    }

    private static BusinessException invalidSelection() {
        return conflict("所选平台结转模板的版本或采用资格已变化，请重新选择");
    }

    private static BusinessException conflict(String message) {
        return new BusinessException(HttpStatus.CONFLICT.value(), message, HttpStatus.CONFLICT);
    }

    private static BusinessException unavailable() {
        return new BusinessException(9001, "平台结转模板版本或审计不可用", HttpStatus.INTERNAL_SERVER_ERROR);
    }
}
